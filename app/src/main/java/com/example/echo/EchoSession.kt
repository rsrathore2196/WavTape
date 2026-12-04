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
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.data.repository.RecordingIdentity
import com.example.playback.PlaybackManager
import com.example.performance.AppDispatchers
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
import kotlinx.coroutines.withContext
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
    private val deviceSpeech = EchoDeviceSpeech(activity)
    private val melodyLibrary = EchoMelodyLibrary(activity)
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
        val indexing = launch {
            try {
                index.schedule()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A scheduler failure does not prevent searches against the current index.
            }
        }
        val checkpoints = Channel<ShortArray>(Channel.CONFLATED, onUndeliveredElement = { it.fill(0) })
        var early = emptyList<MusicTrack>()
        val matching = launch {
            for (pcm in checkpoints) {
                try {
                    val result = localMatch(pcm)
                    if (result.matches.reliable && result.matches.tracks.isNotEmpty() && current(token)) {
                        early = result.matches.tracks
                        finish.set(true)
                        break
                    }
                } finally {
                    pcm.fill(0)
                }
            }
        }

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
                EchoIndexWorker.listening.incrementAndGet()
                try {
                    EchoRecorder.record(finish::get, onCheckpoint = { pcm ->
                        if (checkpoints.trySend(pcm).isFailure) pcm.fill(0)
                    }) {
                        if (!finish.get()) visual.value = it
                    }
                } finally {
                    EchoIndexWorker.listening.decrementAndGet()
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
            checkpoints.cancel()
            matching.cancel()
            indexing.cancel()
        }

        if (clip == null) {
            if (current(token)) retry(R.string.echo_audio_short)
            return@coroutineScope
        }
        try {
            if (!current(token)) return@coroutineScope
            if (early.isNotEmpty()) {
                showResults(early, reliable = true)
                return@coroutineScope
            }
            notice(R.string.echo_identifying)
            val acoustic = localMatch(clip.pcm)
            if (!current(token)) return@coroutineScope
            if (acoustic.matches.reliable) {
                showResults(acoustic.matches.tracks, reliable = true)
                return@coroutineScope
            }
            val melody = if (EchoNative.available && acoustic.matches.tracks.isEmpty()) {
                withContext(AppDispatchers.CpuBounded) { EchoNative.melody(clip.pcm) }
            } else null
            val localTracks = acoustic.matches.tracks.ifEmpty {
                melody?.takeIf { it.isNotEmpty() }?.let { localMatch(clip.pcm, it, searchAcoustic = false).matches.tracks }.orEmpty()
            }
            val imported = if (melody != null && melody.isNotEmpty() && localTracks.isEmpty()) {
                withTimeoutOrNull(8_000L) { melodyLibrary.recognize(melody) } ?: EchoCatalogueResult.Failed
            } else EchoCatalogueResult.Empty
            if (!current(token)) return@coroutineScope
            if (imported is EchoCatalogueResult.Found) {
                showResults(imported.tracks, reliable = false)
                return@coroutineScope
            }

            val device = if (clip.speechCandidate && acoustic.matches.tracks.isEmpty())
                deviceSpeech.transcribe(clip.pcm) else emptyList()
            val transcribing = AtomicBoolean(true)
            val transcript = if (clip.speechCandidate && device.isEmpty() && localTracks.isEmpty()) {
                withTimeoutOrNull(18_000L) {
                    speech.transcribeAutomatically(clip.pcm) { percent ->
                        scope.launch {
                            if (transcribing.get() && current(token)) notice(R.string.echo_model_progress, percent)
                        }
                    }
                } ?: EchoTranscript.Unavailable
            } else EchoTranscript.Empty
            transcribing.set(false)
            if (!current(token)) return@coroutineScope
            notice(R.string.echo_identifying)
            val phrases = device + listOfNotNull((transcript as? EchoTranscript.Ready)?.words)
            val catalogue = if (phrases.isNotEmpty())
                withTimeoutOrNull(15_000L) {
                    var outcome: EchoCatalogueResult = EchoCatalogueResult.Empty
                    for (phrase in phrases.distinct().take(2)) {
                        when (val candidate = EchoRecognition.fromLyrics(phrase)) {
                            is EchoCatalogueResult.Found -> return@withTimeoutOrNull candidate
                            EchoCatalogueResult.Failed -> outcome = candidate
                            else -> Unit
                        }
                    }
                    outcome
                } ?: EchoCatalogueResult.Failed else EchoCatalogueResult.Empty
            if (!current(token)) return@coroutineScope
            when {
                catalogue is EchoCatalogueResult.Found ->
                    showResults(mergeEvidence(localTracks, catalogue.tracks), reliable = false)
                localTracks.isNotEmpty() -> showResults(localTracks, reliable = false)
                catalogue == EchoCatalogueResult.Failed || imported == EchoCatalogueResult.Failed -> retry(R.string.echo_catalogue)
                transcript == EchoTranscript.Network -> retry(R.string.echo_network)
                transcript == EchoTranscript.NeedsUnmetered -> retry(R.string.echo_model_wifi)
                clip.noisy -> retry(R.string.echo_noise)
                !acoustic.complete -> retry(R.string.echo_index_pending)
                !acoustic.covered -> retry(R.string.echo_index_empty)
                clip.speechCandidate && transcript == EchoTranscript.Unavailable -> retry(R.string.echo_speech_unavailable)
                else -> retry(R.string.echo_no_match)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (current(token)) retry(R.string.echo_catalogue)
        } finally {
            clip.pcm.fill(0)
        }
    }

    private suspend fun localMatch(pcm: ShortArray, melody: FloatArray? = null,
        searchAcoustic: Boolean = true): EchoIndexResult = try {
        index.find(pcm, melody, searchAcoustic)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        EchoIndexResult(EchoMatches(emptyList(), false), covered = false, complete = false)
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
