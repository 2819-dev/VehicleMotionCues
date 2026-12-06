package com.vmc.motioncues

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Turns raw sensor data into the vehicle's horizontal acceleration, expressed in screen terms:
 *  - [lateral]: m/s², positive = vehicle accelerating toward the screen's right edge
 *  - [forward]: m/s², positive = vehicle accelerating in the direction the viewer faces
 *
 * Works whether the tablet is held upright, tilted, or lying flat, in any screen rotation:
 * gravity tells us which way is up, the screen's x-axis gives "sideways", and
 * up × sideways gives "forward".
 *
 * Uses the fused linear-acceleration + gravity sensors when the tablet has them (needs a
 * gyroscope); otherwise falls back to the plain accelerometer with a slow gravity filter.
 */
/** Vehicle acceleration in screen terms, in m/s². */
interface MotionSource {
    /** Positive = vehicle accelerating toward the screen's right edge. */
    val lateral: Float
    /** Positive = vehicle accelerating in the direction the viewer faces. */
    val forward: Float
}

class MotionProcessor(
    private val sensorManager: SensorManager,
    private val rotationProvider: () -> Int,
) : SensorEventListener, MotionSource {

    @Volatile override var lateral = 0f; private set
    @Volatile override var forward = 0f; private set

    private val linearSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val fused = linearSensor != null && gravitySensor != null

    private val gravity = floatArrayOf(0f, 0f, SensorManager.GRAVITY_EARTH)
    private val linear = FloatArray(3)
    private val bias = FloatArray(3)
    private var haveGravity = false
    private var lastTs = 0L
    private var startTs = 0L
    private var smLat = 0f
    private var smFwd = 0f

    fun start() {
        val rate = SensorManager.SENSOR_DELAY_GAME
        if (fused) {
            sensorManager.registerListener(this, linearSensor, rate)
            sensorManager.registerListener(this, gravitySensor, rate)
        } else if (accelSensor != null) {
            sensorManager.registerListener(this, accelSensor, rate)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        lateral = 0f; forward = 0f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Which sensor path is in use, for diagnostics. */
    val mode get() = if (fused) "fused linear+gravity" else if (accelSensor != null) "accelerometer only" else "no sensors"

    override fun onSensorChanged(e: SensorEvent) {
        // Some sensor stacks occasionally emit NaN/∞ (e.g. while fusion re-initialises).
        // One bad sample must never poison the smoothed state.
        if (e.values.size < 3 || !e.values[0].isFinite() || !e.values[1].isFinite() || !e.values[2].isFinite()) return
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                System.arraycopy(e.values, 0, gravity, 0, 3); haveGravity = true
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                System.arraycopy(e.values, 0, linear, 0, 3)
                if (haveGravity) update(e.timestamp)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val dt = dtSeconds(e.timestamp, peek = true)
                if (startTs == 0L) startTs = e.timestamp
                // Converge fast for the first second, then slowly so that sustained
                // turns/braking don't leak into the gravity estimate.
                val tau = if (e.timestamp - startTs < 1_000_000_000L) 0.15f else 4f
                val a = if (!haveGravity) 1f else dt / (tau + dt)
                for (i in 0..2) {
                    gravity[i] += (e.values[i] - gravity[i]) * a
                    linear[i] = e.values[i] - gravity[i]
                }
                haveGravity = true
                update(e.timestamp)
            }
        }
    }

    private fun dtSeconds(ts: Long, peek: Boolean = false): Float {
        val dt = if (lastTs == 0L) 0.02f else ((ts - lastTs) / 1e9f).coerceIn(0.001f, 0.2f)
        if (!peek) lastTs = ts
        return dt
    }

    private fun update(ts: Long) {
        val dt = dtSeconds(ts)

        // Slowly track and remove sensor bias so dots re-centre when cruising steadily.
        val biasA = dt / (15f + dt)
        for (i in 0..2) bias[i] += (linear[i] - bias[i]) * biasA

        // Up direction (accelerometer reads +g on the axis pointing up).
        val gn = norm(gravity[0], gravity[1], gravity[2])
        if (gn < 1f) return
        val ux = gravity[0] / gn; val uy = gravity[1] / gn; val uz = gravity[2] / gn

        // Screen's right edge, in device coordinates, for the current display rotation.
        var rx = 0f; var ry = 0f
        when (rotationProvider()) {
            Surface.ROTATION_0 -> rx = 1f
            Surface.ROTATION_90 -> ry = 1f
            Surface.ROTATION_180 -> rx = -1f
            Surface.ROTATION_270 -> ry = -1f
        }
        // Project "right" onto the horizontal plane.
        val d = rx * ux + ry * uy
        var lx = rx - d * ux; var ly = ry - d * uy; var lz = -d * uz
        val ln = norm(lx, ly, lz)
        if (ln < 0.2f) return // screen edge pointing straight up/down — no stable sideways axis
        lx /= ln; ly /= ln; lz /= ln
        // forward = up × right
        val fx = uy * lz - uz * ly
        val fy = uz * lx - ux * lz
        val fz = ux * ly - uy * lx

        val ax = linear[0] - bias[0]; val ay = linear[1] - bias[1]; val az = linear[2] - bias[2]
        val lat = ax * lx + ay * ly + az * lz
        val fwd = ax * fx + ay * fy + az * fz

        // Smooth out road vibration.
        val k = 1f - exp(-dt / 0.12f)
        smLat += (lat - smLat) * k
        smFwd += (fwd - smFwd) * k
        if (!smLat.isFinite() || !smFwd.isFinite()) {
            smLat = 0f; smFwd = 0f
            bias.fill(0f)
        }
        lateral = smLat
        forward = smFwd
    }

    private fun norm(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)
}
