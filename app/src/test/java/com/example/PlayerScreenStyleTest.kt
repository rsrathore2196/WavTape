package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.PlayerScreenStyle
import com.example.ui.components.PosterRingGeometry
import com.example.ui.components.TurntableGeometry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerScreenStyleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun resetBefore() {
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.DEFAULT)
    }

    @After
    fun resetAfter() {
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.DEFAULT)
    }

    @Test
    fun playerScreenStyleHasExactlyThreeChoicesInExpectedOrder() {
        assertEquals(
            listOf(PlayerScreenStyle.DEFAULT, PlayerScreenStyle.TURNTABLE, PlayerScreenStyle.POSTER),
            PlayerScreenStyle.entries
        )
        assertEquals("WavTape (Default)", PlayerScreenStyle.DEFAULT.label)
        assertEquals("Turntable", PlayerScreenStyle.TURNTABLE.label)
        assertEquals("Poster", PlayerScreenStyle.POSTER.label)
    }

    @Test
    fun fromStoredFallsBackSafelyToDefault() {
        assertEquals(PlayerScreenStyle.DEFAULT, PlayerScreenStyle.fromStored(null))
        assertEquals(PlayerScreenStyle.DEFAULT, PlayerScreenStyle.fromStored(""))
        assertEquals(PlayerScreenStyle.DEFAULT, PlayerScreenStyle.fromStored("unknown_style"))
        assertEquals(PlayerScreenStyle.DEFAULT, PlayerScreenStyle.fromStored("default"))
        assertEquals(PlayerScreenStyle.TURNTABLE, PlayerScreenStyle.fromStored("turntable"))
        assertEquals(PlayerScreenStyle.POSTER, PlayerScreenStyle.fromStored("poster"))
    }

    @Test
    fun preferencePersistsAndRestoresEveryStyle() {
        PlayerScreenStyle.entries.forEach { style ->
            OtherSettingsPreferences.setPlayerScreenStyle(context, style)
            assertEquals(style, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        }
    }

    @Test
    fun turntableGeometryRoundTripsAngleAndPositionSafely() {
        val durationMs = 240_000L
        assertEquals(TurntableGeometry.startDegrees, TurntableGeometry.angleFor(0L, durationMs), 0.01f)
        assertEquals(TurntableGeometry.endDegrees, TurntableGeometry.angleFor(durationMs, durationMs), 0.01f)
        assertEquals(TurntableGeometry.startDegrees, TurntableGeometry.angleFor(50_000L, 0L), 0.01f)
        assertEquals(0L, TurntableGeometry.positionMsFor(TurntableGeometry.startDegrees, 0L))

        val midPos = 120_000L
        val midAngle = TurntableGeometry.angleFor(midPos, durationMs)
        val roundTripped = TurntableGeometry.positionMsFor(midAngle, durationMs)
        assertTrue("Expected ~120s round trip, got $roundTripped", abs(roundTripped - midPos) < 2_500L)

        // Clamping beyond endpoints never produces negative or >duration positions.
        assertEquals(0L, TurntableGeometry.positionMsFor(TurntableGeometry.startDegrees - 40f, durationMs))
        assertEquals(durationMs, TurntableGeometry.positionMsFor(TurntableGeometry.endDegrees + 40f, durationMs))
    }

    @Test
    fun turntableHitTestingDistinguishesArmAndDisc() {
        val stageW = 400f
        val pivot = Offset(TurntableGeometry.PIVOT_X * stageW, TurntableGeometry.PIVOT_Y * stageW)
        val angle = TurntableGeometry.angleFor(60_000L, 180_000L)
        val stylus = TurntableGeometry.stylusOffset(pivot, angle, stageW)

        assertTrue(TurntableGeometry.hitTestArm(stylus, pivot, angle, stageW, grabPx = 24f))
        assertFalse(TurntableGeometry.hitTestArm(Offset(10f, 380f), pivot, angle, stageW, grabPx = 24f))

        val discCenter = Offset(TurntableGeometry.RECORD_CENTER_X * stageW, TurntableGeometry.RECORD_CENTER_Y * stageW)
        assertTrue(TurntableGeometry.isOnDisc(discCenter, stageW))
        assertFalse(TurntableGeometry.isOnDisc(Offset(stageW, stageW), stageW))
    }

    @Test
    fun posterRingGeometryDetectsBandAndComputesMonotonicFraction() {
        val center = Offset(50f, 50f)
        val radius = 300f
        val (startDeg, sweepDeg) = PosterRingGeometry.arcSpanDegrees(landscape = false)
        val endDeg = startDeg + sweepDeg
        assertTrue(sweepDeg < 0f)

        fun pointAt(deg: Float, r: Float): Offset {
            val rad = deg * PI.toFloat() / 180f
            return Offset(center.x + cos(rad) * r, center.y + sin(rad) * r)
        }

        val midDeg = startDeg + sweepDeg / 2f
        val onRim = pointAt(midDeg, radius)
        assertEquals(0f, PosterRingGeometry.distanceToRim(onRim, center, radius), 0.5f)
        assertTrue(PosterRingGeometry.isOnSeekBand(onRim, center, radius, bandPx = 24f, landscape = false))
        assertFalse(PosterRingGeometry.isOnSeekBand(center, center, radius, bandPx = 24f, landscape = false))

        val fStart = PosterRingGeometry.fractionAt(pointAt(startDeg, radius), center, landscape = false)
        val fMid = PosterRingGeometry.fractionAt(onRim, center, landscape = false)
        val fEnd = PosterRingGeometry.fractionAt(pointAt(endDeg, radius), center, landscape = false)
        assertTrue("Expected monotonic fractions: $fStart < $fMid < $fEnd", fStart < fMid && fMid < fEnd)
        assertEquals(0f, fStart, 0.05f)
        assertEquals(1f, fEnd, 0.05f)
    }

    @Test
    fun playerHoldGuardTracksOverlappingClaimsAndPreventsUnderflow() {
        val guard = com.example.ui.components.PlayerHoldGuard()
        assertFalse(guard.isBlocked)

        guard.release()
        assertFalse(guard.isBlocked)

        guard.acquire()
        assertTrue(guard.isBlocked)
        guard.acquire()
        assertTrue(guard.isBlocked)

        guard.release()
        assertTrue(guard.isBlocked)
        guard.release()
        assertFalse(guard.isBlocked)

        guard.release()
        assertFalse(guard.isBlocked)
    }

    @Test
    fun selectorStateCommitCompletesDespiteImmediateSyncExternalStyleAndPageInterruption() {
        kotlinx.coroutines.runBlocking {
            val clock = TestMonotonicFrameClock()
            val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
            val scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + dispatcher + clock
            )
            try {
                val state = com.example.ui.components.PlayerStyleSelectorState(
                    initialStyle = PlayerScreenStyle.DEFAULT,
                    scope = scope
                )
                var committed: PlayerScreenStyle? = null

                fun stepFrames(count: Int, frameNanos: Long = 16_000_000L) {
                    repeat(count) {
                        dispatcher.scheduler.runCurrent()
                        clock.advance(frameNanos)
                        dispatcher.scheduler.runCurrent()
                    }
                }

                // Open selector and let progress reach 1f.
                state.open(PlayerScreenStyle.DEFAULT)
                stepFrames(80)
                assertTrue(state.isOpen)
                assertTrue(state.isVisible)
                assertFalse(state.isIdle)
                assertEquals(1f, state.progress.value, 0.02f)

                // Move focus partway toward Turntable, then commit while immediately invoking
                // syncExternalStyle (reproducing ExpandedPlayerScreen's preference observer race).
                state.snapPage(0.6f)
                stepFrames(1)
                state.commit(PlayerScreenStyle.TURNTABLE) { chosen ->
                    committed = chosen
                    state.syncExternalStyle(chosen)
                }
                assertEquals(PlayerScreenStyle.TURNTABLE, committed)
                assertFalse(state.isOpen)
                assertTrue(state.isTransitioning)
                assertTrue(state.isVisible)

                // Invoke syncExternalStyle again mid-animation AND interrupt page directly.
                stepFrames(2)
                state.syncExternalStyle(PlayerScreenStyle.TURNTABLE)
                val interrupt = scope.launch { state.page.snapTo(0.2f) }
                stepFrames(1)
                assertTrue(interrupt.isCompleted)
                state.syncExternalStyle(PlayerScreenStyle.POSTER)

                // Closing transition MUST still finish with progress = 0f and isVisible = false.
                stepFrames(120)
                assertFalse(state.isOpen)
                assertFalse(state.isTransitioning)
                assertFalse(state.isVisible)
                assertTrue(state.isIdle)
                assertEquals(0f, state.progress.value, 0.001f)
                assertEquals(PlayerScreenStyle.TURNTABLE.ordinal, state.activeIndex)

                // External sync while idle now succeeds cleanly.
                state.syncExternalStyle(PlayerScreenStyle.POSTER)
                stepFrames(2)
                assertEquals(PlayerScreenStyle.POSTER.ordinal, state.activeIndex)
                assertEquals(PlayerScreenStyle.POSTER.ordinal.toFloat(), state.page.value, 0.001f)

                // Rapid open -> cancel -> syncExternalStyle -> open -> commit settles cleanly.
                state.open(PlayerScreenStyle.POSTER)
                stepFrames(5)
                state.cancel()
                state.syncExternalStyle(PlayerScreenStyle.DEFAULT)
                stepFrames(2)
                state.open(PlayerScreenStyle.POSTER)
                stepFrames(3)
                state.focus(PlayerScreenStyle.TURNTABLE.ordinal)
                stepFrames(1)
                state.commit(PlayerScreenStyle.TURNTABLE) { state.syncExternalStyle(it) }
                stepFrames(120)
                assertFalse(state.isOpen)
                assertFalse(state.isTransitioning)
                assertFalse(state.isVisible)
                assertTrue(state.isIdle)
                assertEquals(0f, state.progress.value, 0.001f)
                assertEquals(PlayerScreenStyle.TURNTABLE.ordinal, state.activeIndex)

                // 1. Open -> immediately interrupt page alignment via snapPage -> progress still reaches 1f.
                state.open(PlayerScreenStyle.TURNTABLE)
                stepFrames(1)
                state.snapPage(0.25f)
                state.syncExternalStyle(PlayerScreenStyle.DEFAULT)
                stepFrames(80)
                assertTrue(state.isOpen)
                assertTrue(state.isVisible)
                assertFalse(state.isTransitioning)
                assertEquals(1f, state.progress.value, 0.02f)
                assertEquals(0.25f, state.page.value, 0.001f)
                assertEquals(PlayerScreenStyle.TURNTABLE.ordinal, state.activeIndex)

                // 2. Commit after interrupted page alignment -> closes cleanly to progress = 0f.
                state.commit(PlayerScreenStyle.DEFAULT) { state.syncExternalStyle(it) }
                stepFrames(120)
                assertFalse(state.isOpen)
                assertFalse(state.isTransitioning)
                assertFalse(state.isVisible)
                assertTrue(state.isIdle)
                assertEquals(0f, state.progress.value, 0.001f)
                assertEquals(PlayerScreenStyle.DEFAULT.ordinal, state.activeIndex)
                assertEquals(PlayerScreenStyle.DEFAULT.ordinal.toFloat(), state.page.value, 0.001f)

                // 3. Open -> immediately focus another style during opening -> stays open and finishes opening.
                state.open(PlayerScreenStyle.DEFAULT)
                stepFrames(2)
                state.focus(PlayerScreenStyle.POSTER.ordinal)
                state.syncExternalStyle(PlayerScreenStyle.TURNTABLE)
                stepFrames(80)
                assertTrue(state.isOpen)
                assertTrue(state.isVisible)
                assertFalse(state.isTransitioning)
                assertEquals(1f, state.progress.value, 0.02f)
                assertEquals(PlayerScreenStyle.POSTER.ordinal, state.focusedIndex)
                assertEquals(PlayerScreenStyle.POSTER.ordinal.toFloat(), state.page.value, 0.02f)
                assertEquals(PlayerScreenStyle.DEFAULT.ordinal, state.activeIndex)

                // 4. Cancel during opening -> reopen immediately -> commit wins without stale overwrite.
                state.cancel()
                stepFrames(2)
                state.open(PlayerScreenStyle.DEFAULT)
                stepFrames(1)
                state.cancel()
                stepFrames(1)
                state.open(PlayerScreenStyle.DEFAULT)
                state.syncExternalStyle(PlayerScreenStyle.POSTER)
                stepFrames(80)
                assertTrue(state.isOpen)
                assertTrue(state.isVisible)
                assertFalse(state.isTransitioning)
                assertEquals(1f, state.progress.value, 0.02f)
                assertEquals(PlayerScreenStyle.DEFAULT.ordinal, state.activeIndex)

                // 5. Commit -> immediately reopen while closing is still running -> newest open wins.
                state.commit(PlayerScreenStyle.TURNTABLE) { state.syncExternalStyle(it) }
                stepFrames(3)
                assertFalse(state.isOpen)
                assertTrue(state.isTransitioning)
                state.open(PlayerScreenStyle.TURNTABLE)
                state.syncExternalStyle(PlayerScreenStyle.POSTER)
                stepFrames(80)
                assertTrue(state.isOpen)
                assertTrue(state.isVisible)
                assertFalse(state.isTransitioning)
                assertEquals(1f, state.progress.value, 0.02f)
                assertEquals(PlayerScreenStyle.TURNTABLE.ordinal, state.activeIndex)

                // Final cancel settles completely back to idle.
                state.cancel()
                stepFrames(120)
                assertFalse(state.isOpen)
                assertFalse(state.isTransitioning)
                assertFalse(state.isVisible)
                assertTrue(state.isIdle)
                assertEquals(0f, state.progress.value, 0.001f)
                assertEquals(PlayerScreenStyle.TURNTABLE.ordinal, state.activeIndex)
                assertEquals(PlayerScreenStyle.TURNTABLE.ordinal.toFloat(), state.page.value, 0.001f)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun selectorDragConsumerSurvivesInterruptedSnapAndCleansUpOnDisposal() {
        kotlinx.coroutines.runBlocking {
            val clock = TestMonotonicFrameClock()
            val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
            val scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + dispatcher + clock
            )
            try {
                val state = com.example.ui.components.PlayerStyleSelectorState(
                    initialStyle = PlayerScreenStyle.DEFAULT,
                    scope = scope
                )
                fun stepFrames(count: Int, frameNanos: Long = 16_000_000L) {
                    repeat(count) {
                        dispatcher.scheduler.runCurrent()
                        clock.advance(frameNanos)
                        dispatcher.scheduler.runCurrent()
                    }
                }

                state.open(PlayerScreenStyle.DEFAULT)
                stepFrames(60)
                assertTrue(state.isOpen)

                // Track the exact snap calls and allow simulating an Animatable interruption on demand.
                val appliedPages = mutableListOf<Float>()
                var suspendNextSnap: kotlinx.coroutines.CompletableDeferred<Unit>? = null
                var childSnapJob: kotlinx.coroutines.Job? = null
                val consumer = com.example.ui.components.SelectorDragConsumer(
                    state = state,
                    onSnapPage = { target ->
                        childSnapJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                        val gate = suspendNextSnap
                        if (gate != null) {
                            suspendNextSnap = null
                            gate.await()
                        }
                        appliedPages.add(target)
                        state.snapPage(target)
                    }
                )
                val workerJob = scope.launch { consumer.run() }

                try {
                    // 1. Rapid conflated drag updates keep only the latest position (no backlog).
                    consumer.beginDrag()
                    consumer.send(0.2f)
                    consumer.send(0.4f)
                    consumer.send(0.6f)
                    stepFrames(2)
                    assertEquals(listOf(0.6f), appliedPages)
                    assertEquals(0.6f, state.page.value, 0.001f)
                    assertTrue(workerJob.isActive)

                    // 2. Interrupt an in-progress snap with an Animatable focus() mutation (CancellationException).
                    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
                    suspendNextSnap = gate
                    consumer.send(0.8f)
                    dispatcher.scheduler.runCurrent()
                    assertTrue(childSnapJob?.isActive == true)
                    // Interrupt the suspended snap with a genuine cancellation just like MutatorMutex.
                    childSnapJob?.cancel(kotlinx.coroutines.CancellationException("Animatable mutation interrupted"))
                    state.focus(PlayerScreenStyle.TURNTABLE.ordinal)
                    stepFrames(10)
                    assertTrue("Drag consumer worker must stay alive after interrupted snap", workerJob.isActive)

                    // 3. Perform another drag in the same selector session; updates must still flow.
                    consumer.endDrag()
                    consumer.beginDrag()
                    consumer.send(1.35f)
                    stepFrames(2)
                    assertTrue(workerJob.isActive)
                    assertEquals(1.35f, state.page.value, 0.001f)

                    // 4. Send a stale drag update, release via endDrag(), then focus POSTER; stale update must not win.
                    consumer.send(0.1f)
                    consumer.endDrag()
                    state.focus(PlayerScreenStyle.POSTER.ordinal)
                    stepFrames(80)
                    assertEquals(PlayerScreenStyle.POSTER.ordinal.toFloat(), state.page.value, 0.02f)
                    assertEquals(PlayerScreenStyle.POSTER.ordinal, state.focusedIndex)
                    assertTrue(workerJob.isActive)

                    // 5. Rapidly alternate drag updates, focus interruptions, endDrag(), and release.
                    repeat(4) { i ->
                        consumer.beginDrag()
                        consumer.send(0.25f + i * 0.25f)
                        dispatcher.scheduler.runCurrent()
                        state.focus(PlayerScreenStyle.TURNTABLE.ordinal)
                        dispatcher.scheduler.runCurrent()
                        consumer.endDrag()
                        assertTrue(workerJob.isActive)
                    }
                    state.focus(PlayerScreenStyle.TURNTABLE.ordinal)
                    stepFrames(80)
                    assertEquals(PlayerScreenStyle.TURNTABLE.ordinal.toFloat(), state.page.value, 0.02f)
                    assertTrue(workerJob.isActive)

                    // 6. Disposal closes channel and cancels both worker and any active child snap.
                    val cleanupGate = kotlinx.coroutines.CompletableDeferred<Unit>()
                    suspendNextSnap = cleanupGate
                    consumer.beginDrag()
                    consumer.send(0.5f)
                    dispatcher.scheduler.runCurrent()
                    val pendingChild = childSnapJob
                    assertTrue(pendingChild?.isActive == true)

                    consumer.close()
                    workerJob.cancel()
                    dispatcher.scheduler.runCurrent()
                    assertTrue(consumer.updates.isClosedForSend)
                    assertTrue(pendingChild?.isCancelled == true)
                    assertTrue(workerJob.isCompleted)
                } finally {
                    consumer.close()
                    workerJob.cancel()
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun selectorDragConsumerPropagatesNonCancellationException() {
        kotlinx.coroutines.runBlocking {
            val clock = TestMonotonicFrameClock()
            val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
            val scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + dispatcher + clock
            )
            try {
                val state = com.example.ui.components.PlayerStyleSelectorState(
                    initialStyle = PlayerScreenStyle.DEFAULT,
                    scope = scope
                )
                state.open(PlayerScreenStyle.DEFAULT)
                dispatcher.scheduler.runCurrent()
                clock.advance(16_000_000L)
                dispatcher.scheduler.runCurrent()

                var captured: Throwable? = null
                val consumer = com.example.ui.components.SelectorDragConsumer(
                    state = state,
                    onSnapPage = { throw IllegalStateException("boom") }
                )
                val workerJob = scope.launch {
                    try {
                        consumer.run()
                    } catch (e: IllegalStateException) {
                        captured = e
                    }
                }
                consumer.beginDrag()
                consumer.send(0.5f)
                dispatcher.scheduler.runCurrent()
                dispatcher.scheduler.runCurrent()
                assertTrue("Expected IllegalStateException to propagate, got $captured", captured is IllegalStateException)
                consumer.close()
                workerJob.cancel()
            } finally {
                scope.cancel()
            }
        }
    }
}

private class TestMonotonicFrameClock : androidx.compose.runtime.MonotonicFrameClock {
    private var timeNanos = 0L
    private val waiters = mutableListOf<Pair<(Long) -> Unit, kotlinx.coroutines.CancellableContinuation<Unit>>>()

    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
        var result: R? = null
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
            val entry = Pair<(Long) -> Unit, kotlinx.coroutines.CancellableContinuation<Unit>>(
                { frameTime -> result = onFrame(frameTime) },
                cont
            )
            waiters.add(entry)
            cont.invokeOnCancellation { waiters.remove(entry) }
        }
        @Suppress("UNCHECKED_CAST")
        return result as R
    }

    fun advance(deltaNanos: Long) {
        timeNanos += deltaNanos
        val pending = waiters.toList()
        waiters.clear()
        pending.forEach { (cb, cont) ->
            if (cont.isActive) {
                cb(timeNanos)
                cont.resume(Unit) {}
            }
        }
    }
}
