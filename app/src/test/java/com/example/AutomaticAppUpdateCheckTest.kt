package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.example.performance.BackgroundWorkCoordinator
import com.example.ui.components.UpdateNotificationBar
import com.example.updater.AppUpdateManager
import com.example.updater.UpdateInfo
import com.example.updater.UpdateStatus
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutomaticAppUpdateCheckTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val update = UpdateStatus.UpdateAvailable(
        UpdateInfo("99.0", "WavTape 99.0", "", "https://github.com/rsrathore2196/WavTape/releases/download/v99.0/WavTape.apk", "WavTape.apk")
    )

    @After fun background() { AppUpdateManager.onBackground() }

    @Test fun foregroundCheckShowsThePopupEvenWhenTheFirstDrawSignalIsMissing() {
        BackgroundWorkCoordinator.resetForTesting()
        val checks = AtomicInteger()
        val lookup = { checks.incrementAndGet(); update }
        compose.setContent { MaterialTheme { UpdateNotificationBar() } }

        compose.runOnUiThread { AppUpdateManager.onForeground(context, "foreground-test", lookup) }
        waitFor { AppUpdateManager.updateStatus.value == update }
        compose.onNodeWithTag("auto_update_popup_dialog").assertIsDisplayed()

        compose.runOnUiThread {
            AppUpdateManager.onBackground()
            AppUpdateManager.onForeground(context, "foreground-test", lookup)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(750))
        assertEquals("A successful check is reused on resume", 1, checks.get())

        compose.runOnUiThread { AppUpdateManager.dismissForSession() }
        compose.onNodeWithTag("auto_update_popup_dialog").assertDoesNotExist()

        compose.runOnUiThread {
            AppUpdateManager.onBackground()
            AppUpdateManager.onForeground(context, "reopened-test", lookup)
        }
        waitFor { checks.get() == 2 && AppUpdateManager.updateStatus.value == update }
        compose.onNodeWithTag("auto_update_popup_dialog").assertIsDisplayed()
    }

    @Test fun failedAutomaticCheckCanRetryWhenTheAppReturnsToForeground() {
        BackgroundWorkCoordinator.resetForTesting()
        val checks = AtomicInteger()
        val lookup = {
            if (checks.incrementAndGet() == 1) throw IOException("No network")
            update
        }
        compose.runOnUiThread { AppUpdateManager.onForeground(context, "network-retry-test", lookup) }
        waitFor { AppUpdateManager.updateStatus.value is UpdateStatus.Error }
        assertEquals(false, (AppUpdateManager.updateStatus.value as UpdateStatus.Error).showNotice)

        compose.runOnUiThread {
            AppUpdateManager.onBackground()
            AppUpdateManager.onForeground(context, "network-retry-test", lookup)
        }
        waitFor { AppUpdateManager.updateStatus.value == update }
        assertEquals(2, checks.get())
    }

    @Test fun aNewLaunchShowsAnUpdateWhenItJoinsAnInFlightPeriodicCheck() {
        BackgroundWorkCoordinator.firstFrameRendered()
        val calls = AtomicInteger()
        val periodicStarted = CountDownLatch(1)
        val finishPeriodic = CountDownLatch(1)
        val lookup = {
            if (calls.incrementAndGet() == 2) {
                periodicStarted.countDown()
                check(finishPeriodic.await(10, TimeUnit.SECONDS))
            }
            update
        }
        try {
            compose.runOnUiThread { AppUpdateManager.onForeground(context, "first-launch", lookup) }
            waitFor { AppUpdateManager.updateStatus.value == update }
            compose.runOnUiThread { AppUpdateManager.dismissForSession() }

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(31))
            compose.runOnUiThread { AppUpdateManager.onForeground(context, "first-launch", lookup) }
            waitFor { periodicStarted.count == 0L }
            compose.runOnUiThread {
                AppUpdateManager.onBackground()
                AppUpdateManager.onForeground(context, "second-launch", lookup)
            }
            finishPeriodic.countDown()
            waitFor { AppUpdateManager.updateStatus.value == update }
            assertEquals(2, calls.get())
            assertEquals(false, AppUpdateManager.isDismissedForSession.value)
        } finally {
            finishPeriodic.countDown()
        }
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!predicate() && System.nanoTime() < deadline) {
            // Restoring the download state runs on IO before scheduling the timeout.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for the update check, current status: ${AppUpdateManager.updateStatus.value}", predicate())
    }
}
