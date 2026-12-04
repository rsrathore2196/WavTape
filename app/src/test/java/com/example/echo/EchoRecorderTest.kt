package com.example.echo

import android.app.Application
import android.media.AudioRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EchoRecorderTest {
    @After fun clearAudioSource() = ShadowAudioRecord.clearSource()

    @Test fun captureAcceptsRealPcmFramesAndReleasesTheRecorderBeforeSubmitting() = runBlocking {
        lateinit var recorder: AudioRecord
        var seen = 0
        ShadowAudioRecord.setSourceProvider {
            recorder = it
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(samples: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                    for (i in offset until offset + size) {
                        samples[i] = (9_500.0 * sin(2 * PI * 330 * (seen++) / ECHO_RATE)).toInt().toShort()
                    }
                    return size
                }
            }
        }
        var voicedFrames = 0
        val audio = withTimeout(4_000) {
            EchoRecorder.record({ voicedFrames >= 52 }) {
                if (it.pitch > 0) voicedFrames++
            }
        }
        assertNotNull(audio)
        assertFalse(audio!!.speechCandidate)
        assertTrue(audio.pcm.size >= ECHO_RATE * 3)
        assertEquals(AudioRecord.STATE_UNINITIALIZED, recorder.state)
    }

    @Test fun cancellingANonDeliveringInputReleasesTheMicrophoneAndAllowsAnotherSession() = runBlocking {
        val first = CompletableDeferred<AudioRecord>()
        val finishing = AtomicBoolean(false)
        ShadowAudioRecord.setSourceProvider { record ->
            first.complete(record)
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(samples: ShortArray, offset: Int, size: Int, blocking: Boolean) = 0
            }
        }
        withTimeout(4_000) {
            val capture = launch { EchoRecorder.record(finishing::get) { fail("A stalled input emitted frames") } }
            val active = first.await()
            capture.cancelAndJoin()
            assertEquals(AudioRecord.STATE_UNINITIALIZED, active.state)
            finishing.set(true)
            assertNull(EchoRecorder.record(finishing::get) {})
        }
    }
}
