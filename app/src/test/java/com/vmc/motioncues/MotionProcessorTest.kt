package com.vmc.motioncues

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import kotlin.math.cos
import kotlin.math.sin

/**
 * Checks the direction conventions: braking/accelerating maps to "forward",
 * turning maps to "lateral", vertical bumps are ignored, in every way the tablet can be held.
 */
@RunWith(RobolectricTestRunner::class)
class MotionProcessorTest {

    private val sm = ApplicationProvider.getApplicationContext<Context>()
        .getSystemService(SensorManager::class.java)
    private var rotation = Surface.ROTATION_0
    private var ts = 1_000_000_000L

    private fun ev(type: Int, v: FloatArray) = SensorEventBuilder.newBuilder()
        .setSensor(ShadowSensor.newInstance(type))
        .setTimestamp(ts)
        .setValues(v)
        .build()

    /** Feeds fused gravity + linear-acceleration readings at 50 Hz. */
    private fun feedFused(p: MotionProcessor, g: FloatArray, a: FloatArray, seconds: Float) {
        repeat((seconds * 50).toInt()) {
            ts += 20_000_000L
            p.onSensorChanged(ev(Sensor.TYPE_GRAVITY, g))
            p.onSensorChanged(ev(Sensor.TYPE_LINEAR_ACCELERATION, a))
        }
    }

    /** Feeds raw accelerometer readings (tablets without a gyroscope). */
    private fun feedRaw(p: MotionProcessor, g: FloatArray, a: FloatArray, seconds: Float) {
        repeat((seconds * 50).toInt()) {
            ts += 20_000_000L
            p.onSensorChanged(ev(Sensor.TYPE_ACCELEROMETER, floatArrayOf(g[0] + a[0], g[1] + a[1], g[2] + a[2])))
        }
    }

    private fun processor() = MotionProcessor(sm) { rotation }
    private val zero = floatArrayOf(0f, 0f, 0f)
    private val G = 9.81f

    @Test fun uprightPortrait_speedingUp_isForward() {
        val p = processor()
        val g = floatArrayOf(0f, G, 0f)              // held upright, screen facing the passenger
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(0f, 0f, -2f), 1f) // car speeds up: device pushed away from viewer (-Z)
        assertEquals(2f, p.forward, 0.3f)
        assertEquals(0f, p.lateral, 0.1f)
    }

    @Test fun uprightPortrait_braking_isBackward() {
        val p = processor()
        val g = floatArrayOf(0f, G, 0f)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(0f, 0f, 3f), 1f)
        assertEquals(-3f, p.forward, 0.4f)
    }

    @Test fun uprightPortrait_leftTurn_isNegativeLateral() {
        val p = processor()
        val g = floatArrayOf(0f, G, 0f)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(-2f, 0f, 0f), 1f)
        assertEquals(-2f, p.lateral, 0.3f)
        assertEquals(0f, p.forward, 0.1f)
    }

    @Test fun tilted_verticalBumpsIgnored() {
        val p = processor()
        val t = Math.toRadians(35.0)
        val up = floatArrayOf(0f, cos(t).toFloat(), sin(t).toFloat())
        val g = floatArrayOf(0f, up[1] * G, up[2] * G)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(0f, up[1] * 4f, up[2] * 4f), 1f) // pothole: pure vertical jolt
        assertEquals(0f, p.forward, 0.1f)
        assertEquals(0f, p.lateral, 0.1f)
    }

    @Test fun tilted_speedingUp_isForward() {
        val p = processor()
        val t = Math.toRadians(35.0)
        val g = floatArrayOf(0f, (cos(t) * G).toFloat(), (sin(t) * G).toFloat())
        // Horizontal forward direction for this tilt: device -Z projected flat = (0, sin t, -cos t)
        val a = floatArrayOf(0f, sin(t).toFloat() * 2f, -cos(t).toFloat() * 2f)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, a, 1f)
        assertEquals(2f, p.forward, 0.3f)
    }

    @Test fun flatOnLap_topOfScreenIsForward() {
        val p = processor()
        val g = floatArrayOf(0f, 0f, G)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(0f, 2f, 0f), 1f)
        assertEquals(2f, p.forward, 0.3f)
        assertEquals(0f, p.lateral, 0.1f)
    }

    @Test fun landscapeRotation90_leftTurn() {
        rotation = Surface.ROTATION_90   // device turned clockwise: its top (+Y) points to screen-right
        val p = processor()
        val g = floatArrayOf(-G, 0f, 0f)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(0f, -2f, 0f), 1f)
        assertEquals(-2f, p.lateral, 0.3f)
        feedFused(p, g, zero, 2f)
        feedFused(p, g, floatArrayOf(0f, 0f, -2f), 1f)
        assertEquals(2f, p.forward, 0.3f)
    }

    @Test fun landscapeRotation270_rightTurn() {
        rotation = Surface.ROTATION_270  // device turned counter-clockwise: its top points to screen-left
        val p = processor()
        val g = floatArrayOf(G, 0f, 0f)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(0f, -2f, 0f), 1f) // toward device bottom = screen right
        assertEquals(2f, p.lateral, 0.3f)
    }

    @Test fun accelerometerOnly_fallbackStillWorks() {
        val p = processor()
        val g = floatArrayOf(0f, G, 0f)
        feedRaw(p, g, zero, 2f)
        assertEquals(0f, p.forward, 0.1f)
        feedRaw(p, g, floatArrayOf(-2.5f, 0f, -2.5f), 1f)
        assertTrue("lateral=${p.lateral}", p.lateral < -1.2f)
        assertTrue("forward=${p.forward}", p.forward > 1.2f)
    }

    @Test fun badSensorSamples_areIgnored() {
        val p = processor()
        val g = floatArrayOf(0f, G, 0f)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(Float.NaN, 0f, Float.POSITIVE_INFINITY), 0.2f)
        feedFused(p, floatArrayOf(Float.NaN, Float.NaN, Float.NaN), zero, 0.2f)
        assertTrue(p.lateral.isFinite() && p.forward.isFinite())
        feedFused(p, g, floatArrayOf(0f, 0f, -2f), 1f)
        assertEquals(2f, p.forward, 0.3f)
    }

    @Test fun steadyCruise_recentres() {
        val p = processor()
        val g = floatArrayOf(0f, G, 0f)
        feedFused(p, g, zero, 1f)
        feedFused(p, g, floatArrayOf(0f, 0f, -0.4f), 60f) // small constant sensor bias
        assertEquals(0f, p.forward, 0.05f)
    }
}
