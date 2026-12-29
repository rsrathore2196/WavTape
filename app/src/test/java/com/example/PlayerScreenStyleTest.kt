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
}
