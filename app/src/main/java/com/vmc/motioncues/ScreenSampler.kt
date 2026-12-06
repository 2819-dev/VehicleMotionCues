package com.vmc.motioncues

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.roundToInt

/**
 * Watches the screen at very low resolution (about 64 px wide) a few times a second and keeps
 * a smoothed brightness map, so each dot can pick dark or light to stand out from what's
 * behind it. Frames are reduced to brightness numbers in memory and immediately discarded;
 * nothing is stored or sent anywhere.
 */
class ScreenSampler(
    private val projection: MediaProjection,
    private val densityDpi: Int,
    private val onStopped: () -> Unit,
) {
    private val thread = HandlerThread("screen-sampler").apply { start() }
    private val handler = Handler(thread.looper)
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var lastProcess = 0L

    @Volatile private var grid: FloatArray? = null
    @Volatile private var gridW = 0
    @Volatile private var gridH = 0

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            handler.post { release() }
            onStopped()
        }
    }

    fun start(screenW: Int, screenH: Int) {
        projection.registerCallback(callback, handler)  // required before capture on Android 14+
        handler.post { setup(screenW, screenH) }
    }

    fun resize(screenW: Int, screenH: Int) {
        handler.post { setup(screenW, screenH) }
    }

    /** Brightness 0..1 at (fx, fy) given as fractions of the screen, or null if not ready. */
    fun luminanceAt(fx: Float, fy: Float): Float? {
        val g = grid ?: return null
        val w = gridW; val h = gridH
        if (w == 0 || h == 0 || g.size != w * h) return null
        val cx = (fx * w).toInt().coerceIn(0, w - 1)
        val cy = (fy * h).toInt().coerceIn(0, h - 1)
        // Average a small neighbourhood so the dot itself barely affects the reading.
        var sum = 0f; var n = 0
        for (y in (cy - 2).coerceAtLeast(0)..(cy + 2).coerceAtMost(h - 1)) {
            for (x in (cx - 2).coerceAtLeast(0)..(cx + 2).coerceAtMost(w - 1)) {
                sum += g[y * w + x]; n++
            }
        }
        return if (n == 0) null else sum / n
    }

    private fun setup(screenW: Int, screenH: Int) {
        if (screenW <= 0 || screenH <= 0) return
        val w = 64
        val h = (64f * screenH / screenW).roundToInt().coerceIn(16, 160)
        if (w == gridW && h == gridH && display != null) return

        val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        newReader.setOnImageAvailableListener({ r -> process(r) }, handler)
        val vd = display
        try {
            if (vd == null) {
                display = projection.createVirtualDisplay(
                    "motion-cues-sampler", w, h, densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    newReader.surface, null, handler,
                )
            } else {
                vd.resize(w, h, densityDpi)
                vd.surface = newReader.surface
            }
        } catch (e: SecurityException) {
            newReader.close(); onStopped(); return
        }
        reader?.close()
        reader = newReader
        grid = null
        gridW = w; gridH = h
    }

    private fun process(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (e: IllegalStateException) { null } ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (now - lastProcess < 200) return       // ~5 updates per second is plenty
            lastProcess = now
            val w = image.width; val h = image.height
            if (w != gridW || h != gridH) return
            val plane = image.planes[0]
            val buf = plane.buffer
            val ps = plane.pixelStride
            val rs = plane.rowStride
            val prev = grid
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                val row = y * rs
                for (x in 0 until w) {
                    val i = row + x * ps
                    val rr = buf.get(i).toInt() and 0xFF
                    val gg = buf.get(i + 1).toInt() and 0xFF
                    val bb = buf.get(i + 2).toInt() and 0xFF
                    val l = (0.2126f * rr + 0.7152f * gg + 0.0722f * bb) / 255f
                    val idx = y * w + x
                    out[idx] = if (prev != null && prev.size == out.size) prev[idx] * 0.5f + l * 0.5f else l
                }
            }
            grid = out
        } finally {
            image.close()
        }
    }

    @Volatile private var released = false

    fun release() {
        if (released) return
        released = true
        try { projection.unregisterCallback(callback) } catch (_: Exception) {}
        display?.release(); display = null
        reader?.close(); reader = null
        grid = null
        try { projection.stop() } catch (_: Exception) {}
        thread.quitSafely()
    }
}
