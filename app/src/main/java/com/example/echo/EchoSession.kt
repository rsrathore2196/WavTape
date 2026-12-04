package com.example.echo

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.net.ConnectivityManager
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.example.R
import com.example.assistant.AiFailure
import com.example.assistant.AssistantApiException
import com.example.assistant.GeminiAssistant
import com.example.assistant.aiToolAvailability
import com.example.assistant.noteAssistantFailure
import com.example.connections.ConnectionStore
import com.example.data.model.MusicTrack
import com.example.playback.PlaybackManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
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
    data object Google : EchoPhase
}
internal data class EchoState(
    val open: Boolean = false,
    val phase: EchoPhase = EchoPhase.Idle,
    @StringRes val notice: Int = R.string.echo_tap_to_listen,
    val historyOpen: Boolean = false,
    val history: List<MusicTrack> = emptyList(),
    val matches: List<MusicTrack> = emptyList(),
    val googleAvailable: Boolean = false,
    val importAvailable: Boolean = false
)

/** Owned by MainActivity. Only the recorder thread touches PCM and the visual flow. */
internal class EchoSession(
    private val activity: Activity,
    private val lifecycle: Lifecycle,
    private val scope: CoroutineScope,
    private val playback: PlaybackManager
) {
    private val connections = ConnectionStore.get(activity)
    private val storage = EchoStorage(activity)
    private val cache = EchoMatchCache()
    private val mutable = MutableStateFlow(EchoState())
    val state = mutable.asStateFlow()
    val availability = connections.aiToolAvailability()
    val availableNow: Boolean get() = connections.state.value.assistant.available
    private val visual = MutableStateFlow(EchoVisual.Quiet)
    val visuals = visual.asStateFlow()
    private var work: Job? = null
    private var shareExpiry: Job? = null
    private var revision: String? = null
    private var fingerprint: String? = null
    private var stop = AtomicBoolean()
    private var focus: AudioFocusRequest? = null
    private val audio = activity.getSystemService(AudioManager::class.java)
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change < 0 && mutable.value.phase == EchoPhase.Listening) interrupt()
    }
    private var legacyFocus = false

    init {
        scope.launch {
            availability.collect { current ->
                if (current == null || (revision != null && current != revision)) {
                    if (mutable.value.open || revision != null) dismiss()
                    cache.clear()
                }
            }
        }
        restoreShare(null)
    }

    fun open() {
        val current = connections.state.value.assistant
        if (!current.available || mutable.value.open) return
        revision = current.revision
        mutable.value = EchoState(open = true, googleAvailable = activity.canLaunchGoogleEcho())
    }

    fun dismiss() {
        resetWork()
        revision = null
        mutable.value = EchoState()
        endHandoff()
    }

    private fun endHandoff() {
        shareExpiry?.cancel()
        shareExpiry = null
        activity.setEchoShareTarget(false)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { storage.endHandoff() }
    }

    private fun resetWork() {
        stop.set(true)
        work?.cancel()
        work = null
        fingerprint = null
        visual.value = EchoVisual.Quiet
        abandonFocus()
    }

    fun interrupt() {
        val phase = mutable.value.phase
        if (phase == EchoPhase.Listening || phase == EchoPhase.Identifying) {
            resetWork()
            if (isCurrent()) retry(R.string.echo_interrupted)
        }
    }

    suspend fun hasConsent() = storage.hasConsent()
    suspend fun saveConsent() = storage.saveConsent()

    fun showHistory(open: Boolean) {
        if (!isCurrent()) return
        if (open && phaseIsBusy()) interrupt()
        mutable.update { it.copy(historyOpen = open) }
        if (open) scope.launch {
            val tracks = storage.history()
            if (isCurrent()) mutable.update { it.copy(history = tracks) }
        }
    }

    fun listeningPermissionDenied(permanent: Boolean) {
        if (isCurrent()) retry(if (permanent) R.string.echo_mic_settings else R.string.echo_mic_denied, allowImport = false)
    }

    fun canBeginListening(): Boolean {
        if (!isCurrent() || phaseIsBusy() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        if (GeminiAssistant.isCoolingDown(connections.state.value.assistant)) {
            retry(R.string.echo_quota)
            return false
        }
        if (activity.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null) {
            retry(R.string.echo_network)
            return false
        }
        return true
    }

    fun startListening() {
        if (!canBeginListening()) return
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listeningPermissionDenied(false)
            return
        }
        if (!playback.pauseForEcho()) {
            retry(R.string.echo_playback_busy, allowImport = false)
            return
        }
        if (!requestFocus()) {
            retry(R.string.echo_mic_unavailable, allowImport = false)
            return
        }
        val connection = connections.state.value.assistant
        stop = AtomicBoolean(false)
        val finish = stop
        fingerprint = null
        mutable.update { it.copy(phase = EchoPhase.Listening, notice = R.string.echo_listening, matches = emptyList(), importAvailable = false) }
        work = scope.launch {
            val clip = try {
                val paused = withTimeoutOrNull(1_200L) { playback.uiState.first { !it.isPlaying } }
                if (paused == null) {
                    if (isCurrent()) retry(R.string.echo_playback_busy, allowImport = false)
                    return@launch
                }
                coroutineScope {
                    val playbackWatch = launch {
                        playback.uiState.first { it.isPlaying }
                        interrupt()
                    }
                    try {
                        EchoRecorder.record(finish::get) { if (!finish.get()) visual.value = it }
                    } finally {
                        playbackWatch.cancel()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) retry(R.string.echo_mic_unavailable, allowImport = false)
                return@launch
            } finally {
                if (stop === finish) {
                    abandonFocus()
                    visual.value = EchoVisual.Quiet
                }
            }
            if (!isCurrent()) return@launch
            if (clip == null) {
                retry(R.string.echo_audio_short)
                return@launch
            }
            fingerprint = clip.fingerprint
            cache.get(connection.revision, clip.fingerprint)?.let { track ->
                clip.wav.fill(0)
                showResults(listOf(track), recommendGoogle = false)
                return@launch
            }
            mutable.update { it.copy(phase = EchoPhase.Identifying, notice = R.string.echo_identifying) }
            try {
                val candidates = try {
                    withTimeoutOrNull(30_000L) { EchoRecognition.candidates(connection, clip) }
                } finally {
                    clip.wav.fill(0)
                }
                if (!isCurrent()) return@launch
                if (candidates == null) {
                    retry(R.string.echo_network)
                    return@launch
                }
                val matches = withTimeoutOrNull(18_000L) { EchoRecognition.resolve(candidates) }.orEmpty()
                if (!isCurrent()) return@launch
                if (matches.isEmpty()) retry(if (clip.noisy) R.string.echo_noise else R.string.echo_no_match)
                else showResults(matches, recommendGoogle = clip.likelyMelody || matches.size > 1 ||
                    candidates.any { it.uncertain })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AssistantApiException) {
                if (failure.reason == AiFailure.KEY) {
                    connections.noteAssistantFailure(connection, failure)
                    if (isCurrent()) dismiss()
                } else if (isCurrent()) {
                    retry(when (failure.reason) {
                        AiFailure.QUOTA -> R.string.echo_quota
                        AiFailure.MODEL, AiFailure.REGION -> R.string.echo_model
                        AiFailure.RESPONSE -> R.string.echo_no_match
                        else -> R.string.echo_network
                    })
                }
            } catch (_: IOException) {
                if (isCurrent()) retry(R.string.echo_network)
            }
        }
    }

    fun finishListening() {
        if (isCurrent() && mutable.value.phase == EchoPhase.Listening) stop.set(true)
    }

    fun launchGoogle() {
        if (!isCurrent() || phaseIsBusy() || !mutable.value.importAvailable || work?.isActive == true) return
        if (!activity.canLaunchGoogleEcho()) {
            retry(R.string.echo_google_unavailable)
            return
        }
        if (!playback.pauseForEcho()) {
            retry(R.string.echo_playback_busy)
            return
        }
        work = scope.launch {
            try {
                storage.beginHandoff(requireNotNull(revision))
                if (!isCurrent() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    storage.endHandoff()
                    return@launch
                }
                activity.setEchoShareTarget(true)
                shareExpiry?.cancel()
                shareExpiry = scope.launch {
                    delay(600_000)
                    activity.setEchoShareTarget(false)
                    storage.endHandoff()
                }
                mutable.update { it.copy(phase = EchoPhase.Google, notice = R.string.echo_google_return, importAvailable = true) }
                activity.startActivity(googleEchoIntent())
            } catch (_: ActivityNotFoundException) {
                endHandoff()
                retry(R.string.echo_google_unavailable)
            } catch (_: SecurityException) {
                endHandoff()
                retry(R.string.echo_google_unavailable)
            } catch (_: IOException) {
                retry(R.string.echo_google_unavailable)
            }
        }
    }

    fun restoreShare(text: String?) {
        scope.launch {
            try {
                if (!storage.hasHandoff()) {
                    activity.setEchoShareTarget(false)
                    return@launch
                }
                if (text != null && parseEchoImport(text) == null) return@launch
                connections.load()
                lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                val current = connections.state.value.assistant
                if (!current.available) {
                    endHandoff()
                    return@launch
                }
                if (!storage.waitingForShare(current.revision, consume = text != null)) return@launch
                if (text != null) activity.setEchoShareTarget(false)
                if (!mutable.value.open) {
                    open()
                    mutable.update { it.copy(phase = EchoPhase.Google, notice = R.string.echo_google_return, importAvailable = true) }
                }
                if (text != null && !phaseIsBusy()) importResult(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The account store can be locked during activity restoration.
            }
        }
    }

    fun importResult(text: String) {
        if (!isCurrent() || phaseIsBusy() || !mutable.value.importAvailable) return
        val query = parseEchoImport(text)
        if (query == null) {
            retry(R.string.echo_paste_hint)
            return
        }
        resetWork()
        mutable.update { it.copy(phase = EchoPhase.Identifying, notice = R.string.echo_identifying, matches = emptyList()) }
        work = scope.launch {
            try {
                val matches = withTimeoutOrNull(15_000L) { EchoRecognition.import(query) }.orEmpty()
                if (!isCurrent()) return@launch
                if (matches.isEmpty()) retry(R.string.echo_no_match)
                else {
                    endHandoff()
                    showResults(matches, recommendGoogle = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) retry(R.string.echo_network)
            }
        }
    }

    fun confirm(track: MusicTrack, action: (MusicTrack) -> Unit) {
        if (!isCurrent() || track !in (if (mutable.value.historyOpen) mutable.value.history else mutable.value.matches)) return
        fingerprint?.takeUnless { mutable.value.historyOpen }?.let { cache.put(requireNotNull(revision), it, track) }
        scope.launch {
            try {
                val history = storage.confirm(track)
                if (isCurrent()) mutable.update { it.copy(history = history) }
            } catch (_: IOException) {
                if (isCurrent()) mutable.update { it.copy(notice = R.string.echo_history_save_failed) }
            }
        }
        action(track)
    }

    private fun showResults(matches: List<MusicTrack>, recommendGoogle: Boolean) {
        mutable.update { it.copy(phase = EchoPhase.Results, matches = matches, notice = if (recommendGoogle)
            R.string.echo_uncertain else R.string.echo_possible_matches, importAvailable = recommendGoogle) }
    }

    private fun retry(@StringRes notice: Int, allowImport: Boolean = true) {
        mutable.update { it.copy(phase = EchoPhase.TryAgain, notice = notice, matches = emptyList(), importAvailable = allowImport) }
    }

    private fun phaseIsBusy() = when (mutable.value.phase) {
        EchoPhase.Listening, EchoPhase.Identifying -> true
        else -> false
    }
    private fun isCurrent() = mutable.value.open && connections.state.value.assistant.let {
        it.available && it.revision == revision
    }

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
