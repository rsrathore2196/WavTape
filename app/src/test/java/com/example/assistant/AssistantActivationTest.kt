package com.example.assistant

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.test.core.app.ApplicationProvider
import com.example.connections.AssistantConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantActivationTest {
    @Test fun triggersAreIndependentlyOptInAndRequireAnActiveConnection() {
        val connected = AssistantConnection("key", "revision", enabled = true, verified = true)
        assertNull(connected.wakeWordRevision)
        assertFalse(connected.volumeShortcutAvailable)
        val voice = connected.copy(wakeWordEnabled = true)
        assertEquals("revision", voice.wakeWordRevision)
        assertFalse(voice.volumeShortcutAvailable)
        val key = connected.copy(volumeShortcutEnabled = true)
        assertTrue(key.volumeShortcutAvailable)
        assertNull(key.wakeWordRevision)
        val unavailable = voice.copy(enabled = false, volumeShortcutEnabled = true)
        assertNull(unavailable.wakeWordRevision)
        assertFalse(unavailable.volumeShortcutAvailable)
    }

    @Test fun shortVolumePressPassesThroughAndHoldingOpensOnlyOnce() {
        var opens = 0
        val shortcut = AssistantVolumeShortcut({ true }) { opens++ }
        val down = SystemClock.uptimeMillis()
        assertFalse(shortcut.handle(volume(KeyEvent.ACTION_DOWN, down)))
        assertFalse(shortcut.handle(volume(KeyEvent.ACTION_UP, down)))
        elapseHold()
        assertEquals(0, opens)

        val held = SystemClock.uptimeMillis()
        assertFalse(shortcut.handle(volume(KeyEvent.ACTION_DOWN, held)))
        elapseHold()
        assertEquals(1, opens)
        assertTrue(shortcut.handle(volume(KeyEvent.ACTION_DOWN, held, repeats = 1)))
        elapseHold()
        assertEquals(1, opens)
        assertFalse(shortcut.handle(volume(KeyEvent.ACTION_UP, held)))
    }

    @Test fun disabledShortcutCancelledHoldAndVolumeChordDoNotOpenAssistant() {
        var enabled = false
        var opens = 0
        val shortcut = AssistantVolumeShortcut({ enabled }) { opens++ }
        var down = SystemClock.uptimeMillis()
        assertFalse(shortcut.handle(volume(KeyEvent.ACTION_DOWN, down)))
        elapseHold()
        assertFalse(shortcut.handle(volume(KeyEvent.ACTION_DOWN, down, repeats = 1)))
        assertEquals(0, opens)

        enabled = true
        down = SystemClock.uptimeMillis()
        shortcut.handle(volume(KeyEvent.ACTION_DOWN, down))
        shortcut.cancel()
        elapseHold()
        assertEquals(0, opens)

        down = SystemClock.uptimeMillis()
        shortcut.handle(volume(KeyEvent.ACTION_DOWN, down))
        shortcut.handle(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        elapseHold()
        assertEquals(0, opens)
    }

    @Test fun packagedWakeModelContainsOnlyTheIntendedKeywordAndItsVocabulary() {
        val assets = ApplicationProvider.getApplicationContext<Application>().assets
        val directory = AssistantWakeWord.ASSET_DIRECTORY
        val keyword = assets.open("$directory/keywords.txt").bufferedReader().use { it.readLines().single() }
        assertEquals("@${AssistantWakeWord.KEYWORD}", keyword.substringAfterLast(' '))
        val tokens = assets.open("$directory/tokens.txt").bufferedReader().useLines { lines ->
            lines.map { it.substringBefore(' ') }.toSet()
        }
        assertTrue(keyword.substringBefore(" @").split(' ').all(tokens::contains))
        for (name in listOf("encoder", "decoder", "joiner")) {
            assets.open("$directory/$name.int8.onnx").use { input -> assertTrue(input.read() >= 0) }
        }
    }

    private fun volume(action: Int, down: Long, repeats: Int = 0) =
        KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_VOLUME_DOWN, repeats)

    private fun elapseHold() = shadowOf(Looper.getMainLooper()).idleFor(
        Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 1L))
}
