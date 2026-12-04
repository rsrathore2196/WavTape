package com.example.echo

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.example.R
import com.example.data.local.AppLanguage
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.data.repository.RecordingIdentity
import com.example.playback.PlaybackManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface EchoPhase {
    data object Idle : EchoPhase
    data object Listening : EchoPhase
    data object Identifying : EchoPhase
    data object Results : EchoPhase
    data object TryAgain : EchoPhase
}

internal data class EchoState(
    val open: Boolean = false,
    val phase: EchoPhase = EchoPhase.Idle,
    @StringRes val notice: Int = R.string.echo_tap_to_listen,
    val progress: Int? = null,
    val matches: List<MusicTrack> = emptyList(),
    val historyOpen: Boolean = false,
    val history: List<MusicTrack> = emptyList()
)

internal class EchoSession(
    private val activity: Activity,
    private val lifecycle: Lifecycle,
    private val scope: CoroutineScope,
    private val playback: PlaybackManager
) {
    private val storage = EchoStorage(activity)
    private val index = EchoReferenceIndex(activity)
    private val speech = EchoSpeech(activity)
    private val mutable = MutableStateFlow(EchoState())
    val state = mutable.asStateFlow()
    private val visual = MutableStateFlow(EchoVisual.Quiet)
    val visuals = visual.asStateFlow()
    private var work: Job? = null
    private var generation = 0L
    private var stop = AtomicBoolean()
    private var focus: AudioFocusRequest? = null
    private var legacyFocus = false
    private val audio = activity.getSystemService(AudioManager::class.java)
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change < 0 && mutable.value.phase == EchoPhase.Listening) interrupt()
    }

    fun open() {
        if (!mutable.value.open) mutable.value = EchoState(open = true)
    }

    fun dismiss() {
        resetWork()
        mutable.value = EchoState()
    }

    private fun resetWork() {
        generation++
        stop.set(true)
        work?.cancel()
        work = null
        visual.value = EchoVisual.Quiet
        abandonFocus()
    }

    fun interrupt() {
        if (phaseIsBusy()) {
            resetWork()
            retry(R.string.echo_interrupted)
        }
    }

    suspend fun hasConsent() = storage.hasConsent()
    suspend fun saveConsent() = storage.saveConsent()

    fun showHistory(open: Boolean) {
        if (!mutable.value.open) return
        if (open) interrupt()
        mutable.update { it.copy(historyOpen = open) }
        if (open) scope.launch {
            val token = generation
            val tracks = storage.history()
            if (current(token)) mutable.update { it.copy(history = tracks) }
            for (track in tracks) {
                if (!current(token) || !mutable.value.historyOpen) return@launch
                if (isLocalRecording(track.id) || track.isCached) {
                    val playable = available(listOf(track)).singleOrNull() ?: continue
                    if (current(token)) mutable.update { state ->
                        state.copy(history = state.history.map { if (it.id == track.id) playable else it })
                    }
                }
            }
        }
    }

    fun listeningPermissionDenied(permanent: Boolean) {
        if (mutable.value.open) retry(if (permanent) R.string.echo_mic_settings else R.string.echo_mic_denied)
    }

    fun canBeginListening(): Boolean =
        mutable.value.open && !mutable.value.historyOpen && !phaseIsBusy() &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun startListening() {
        if (!canBeginListening()) return
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listeningPermissionDenied(false)
            return
        }
        if (!playback.pauseForEcho()) {
            retry(R.string.echo_playback_busy)
            return
        }
        if (!requestFocus()) {
            retry(R.string.echo_mic_unavailable)
            return
        }
        val token = ++generation
        val finish = AtomicBoolean(false)
        stop = finish
        mutable.update { it.copy(phase = EchoPhase.Listening, notice = R.string.echo_listening, matches = emptyList(), progress = null) }
        work = scope.launch { recognize(token, finish) }
    }

    private suspend fun recognize(token: Long, finish: AtomicBoolean) = coroutineScope {
        val references = MutableStateFlow<List<EchoReference>>(emptyList())
        val indexing = launch {
            try {
                index.prepare { references.value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unavailable storage provider does not disable the sung-lyrics route.
            }
        }
        val checkpoints = Channel<EchoFeatures>(Channel.CONFLATED)
        var early = emptyList<MusicTrack>()
        val matching = launch {
            for (features in checkpoints) {
                val result = findEchoMatches(features, references.value)
                if (result.reliable) {
                    val playable = available(result.tracks)
                    if (playable.isNotEmpty() && current(token)) {
                        early = playable
                        finish.set(true)
                        break
                    }
                }
            }
        }
        try {
            val clip = try {
                val paused = withTimeoutOrNull(1_200L) { playback.uiState.first { !it.isPlaying } }
                if (paused == null) {
                    if (current(token)) retry(R.string.echo_playback_busy)
                    return@coroutineScope
                }
                coroutineScope {
                    val playbackWatch = launch {
                        playback.uiState.first { it.isPlaying }
                        if (current(token)) interrupt()
                    }
                    try {
                        EchoRecorder.record(finish::get, onCheckpoint = { checkpoints.trySend(it) }) {
                            if (!finish.get()) visual.value = it
                        }
                    } finally {
                        playbackWatch.cancel()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current(token)) retry(R.string.echo_mic_unavailable)
                return@coroutineScope
            } finally {
                if (current(token)) {
                    abandonFocus()
                    visual.value = EchoVisual.Quiet
                }
                checkpoints.close()
                matching.cancel()
            }

            if (!current(token) || clip == null) {
                clip?.pcm?.fill(0)
                if (current(token)) retry(R.string.echo_audio_short)
                return@coroutineScope
            }
            try {
                if (early.isNotEmpty()) {
                    showResults(early, reliable = true)
                    return@coroutineScope
                }
                if (references.value.isEmpty() && indexing.isActive) {
                    notice(R.string.echo_indexing)
                    withTimeoutOrNull(3_500L) { references.first { it.isNotEmpty() } }
                }
                notice(R.string.echo_identifying)
                val snapshot = references.value
                val local = findEchoMatches(clip.features, snapshot)
                val localTracks = available(local.tracks)
                if (!current(token)) return@coroutineScope
                if (local.reliable && localTracks.isNotEmpty()) {
                    showResults(localTracks, reliable = true)
                    return@coroutineScope
                }

                val transcribing = AtomicBoolean(true)
                val transcript = if (clip.speechCandidate) {
                    withTimeoutOrNull(112_000L) {
                        speech.transcribe(clip.pcm, AppLanguage.catalogTag) { percent ->
                            scope.launch {
                                if (transcribing.get() && current(token)) notice(R.string.echo_model_progress, percent)
                            }
                        }
                    } ?: EchoTranscript.Network
                } else EchoTranscript.Empty
                transcribing.set(false)
                if (!current(token)) return@coroutineScope
                notice(R.string.echo_identifying)
                val catalogue = if (transcript is EchoTranscript.Ready)
                    withTimeoutOrNull(24_000L) { EchoRecognition.fromLyrics(transcript.words) } ?: EchoCatalogueResult.Failed
                    else EchoCatalogueResult.Empty
                if (!current(token)) return@coroutineScope
                when {
                    catalogue is EchoCatalogueResult.Found ->
                        showResults(mergeEvidence(localTracks, catalogue.tracks), reliable = false)
                    localTracks.isNotEmpty() -> showResults(localTracks, reliable = false)
                    catalogue == EchoCatalogueResult.Failed -> retry(R.string.echo_catalogue)
                    transcript == EchoTranscript.Network -> retry(R.string.echo_network)
                    transcript == EchoTranscript.NeedsUnmetered -> retry(R.string.echo_model_wifi)
                    clip.noisy -> retry(R.string.echo_noise)
                    snapshot.isEmpty() -> retry(R.string.echo_index_empty)
                    else -> retry(R.string.echo_no_match)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current(token)) retry(R.string.echo_catalogue)
            } finally {
                clip.pcm.fill(0)
            }
        } finally {
            indexing.cancel()
        }
    }

    private suspend fun available(tracks: List<MusicTrack>): List<MusicTrack> = tracks.mapNotNull {
        try {
            index.playable(it, requireOffline = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun mergeEvidence(local: List<MusicTrack>, lyrics: List<MusicTrack>): List<MusicTrack> {
        val agreed = local.filter { file ->
            lyrics.any { RecordingIdentity.same(file, it, requireAlbum = true) }
        }
        return uniqueEchoTracks(agreed + lyrics + local).take(4)
    }

    fun finishListening() {
        if (mutable.value.phase == EchoPhase.Listening) stop.set(true)
    }

    fun confirm(track: MusicTrack, action: (MusicTrack) -> Unit) {
        val current = mutable.value
        if (!current.open || track !in (if (current.historyOpen) current.history else current.matches)) return
        val token = generation
        scope.launch {
            val playable = try {
                index.playable(track, requireOffline = track.isCached)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                null
            }
            if (!current(token)) return@launch
            if (playable == null) {
                retry(R.string.echo_track_unavailable)
                return@launch
            }
            try {
                val history = storage.confirm(playable)
                if (current(token)) mutable.update { it.copy(history = history) }
            } catch (_: IOException) {
                if (current(token)) mutable.update { it.copy(notice = R.string.echo_history_save_failed) }
            }
            if (current(token)) action(playable)
        }
    }

    private fun notice(@StringRes message: Int, progress: Int? = null) {
        mutable.update { it.copy(phase = EchoPhase.Identifying, notice = message, progress = progress) }
    }

    private fun showResults(matches: List<MusicTrack>, reliable: Boolean) {
        mutable.update { it.copy(phase = EchoPhase.Results, matches = matches, progress = null,
            notice = if (reliable) R.string.echo_match else R.string.echo_possible_matches) }
    }

    private fun retry(@StringRes notice: Int) {
        mutable.update { it.copy(phase = EchoPhase.TryAgain, notice = notice, matches = emptyList(), progress = null) }
    }

    private fun phaseIsBusy() = mutable.value.phase.let { it == EchoPhase.Listening || it == EchoPhase.Identifying }
    private fun current(token: Long) = mutable.value.open && generation == token

    private fun requestFocus(): Boolean {
        if (audio == null) return false
        return try { acquireAudioFocus(audio) } catch (_: SecurityException) { false }
    }

    private fun acquireAudioFocus(audio: AudioManager): Boolean {
        if (Build.VERSION.SDK_INT < 26) {
            @Suppress("DEPRECATION")
            val granted = audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            legacyFocus = granted
            return granted
        }
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener(focusListener).build()
        val granted = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) focus = request
        return granted
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            focus?.let { audio?.abandonAudioFocusRequest(it) }
            focus = null
        } else if (legacyFocus) {
            @Suppress("DEPRECATION")
            audio?.abandonAudioFocus(focusListener)
            legacyFocus = false
        }
    }
}
