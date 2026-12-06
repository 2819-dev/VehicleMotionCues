package com.vmc.motioncues

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sin

/**
 * Renders demo images of the dots over a stand-in video frame, plus the frames of a scripted
 * drive (speed up → left turn → brake → right turn) that are assembled into a GIF.
 * Output: screenshots/demo/…
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w1333dp-h800dp-land-hdpi")
class DemoShotsTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val W = 2000
    private val H = 1200
    private val out = File(System.getProperty("screenshots.dir") ?: "build/screenshots", "demo").apply { mkdirs() }

    /** A simple "movie frame": dusk sky, sun, layered hills, a road. */
    private fun scene(): Bitmap {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, H * 0.65f, Color.rgb(36, 59, 110), Color.rgb(250, 176, 120), Shader.TileMode.CLAMP)
        })
        c.drawCircle(W * 0.68f, H * 0.52f, 260f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(W * 0.68f, H * 0.52f, 260f, Color.argb(255, 255, 236, 190), Color.argb(0, 255, 200, 150), Shader.TileMode.CLAMP)
        })
        fun hill(base: Float, amp: Float, freq: Float, phase: Float, color: Int) {
            val p = Path().apply {
                moveTo(0f, H.toFloat())
                var x = 0f
                while (x <= W) { lineTo(x, base + amp * sin(x / W * freq + phase)); x += 20f }
                lineTo(W.toFloat(), H.toFloat()); close()
            }
            c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        }
        hill(H * 0.62f, 40f, 5f, 0.3f, Color.rgb(112, 86, 120))
        hill(H * 0.70f, 55f, 3.4f, 1.8f, Color.rgb(70, 58, 92))
        hill(H * 0.80f, 35f, 2.2f, 4.0f, Color.rgb(38, 34, 56))
        // Road
        c.drawPath(Path().apply {
            moveTo(W * 0.47f, H * 0.78f); lineTo(W * 0.53f, H * 0.78f); lineTo(W * 0.85f, H.toFloat()); lineTo(W * 0.15f, H.toFloat()); close()
        }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(28, 28, 34) })
        val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(235, 210, 120) }
        for (i in 0..5) {
            val t0 = i / 6f; val t1 = t0 + 0.07f
            fun y(t: Float) = H * 0.78f + (H * 0.22f) * t * t
            fun w(t: Float) = 3f + 14f * t
            c.drawPath(Path().apply {
                moveTo(W / 2f - w(t0), y(t0)); lineTo(W / 2f + w(t0), y(t0))
                lineTo(W / 2f + w(t1), y(t1)); lineTo(W / 2f - w(t1), y(t1)); close()
            }, dash)
        }
        return b
    }

    private fun luminanceOf(bg: Bitmap): (Float, Float) -> Float = { fx, fy ->
        val p = bg.getPixel((fx * (W - 1)).toInt().coerceIn(0, W - 1), (fy * (H - 1)).toInt().coerceIn(0, H - 1))
        (0.2126f * Color.red(p) + 0.7152f * Color.green(p) + 0.0722f * Color.blue(p)) / 255f
    }

    private fun view(m: MotionSource) = DotsView(ctx, m).apply {
        measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        layout(0, 0, W, H)
    }

    private fun composite(bg: Bitmap, v: View, caption: String?): Bitmap {
        val b = bg.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(b)
        // The real overlay window is drawn at 80% opacity.
        c.saveLayerAlpha(0f, 0f, W.toFloat(), H.toFloat(), (0.8f * 255).toInt())
        v.draw(c)
        c.restore()
        if (caption != null) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 46f; setShadowLayer(8f, 0f, 2f, Color.BLACK) }
            c.drawText(caption, 60f, H - 50f, p)
        }
        return b
    }

    private fun save(b: Bitmap, name: String) =
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    @Test fun stills() {
        val bg = scene()
        val m = FakeMotion()
        val v = view(m)
        repeat(30) { v.step(1 / 60f) }
        save(composite(bg, v, null), "1_at_rest_ringed")
        v.luminanceAt = luminanceOf(bg)
        save(composite(bg, v, null), "2_at_rest_matched_colors")
        m.forward = 0.7f
        repeat(120) { v.step(1 / 60f) }
        save(composite(bg, v, null), "2b_gentle_motion_few_dots")
        m.lateral = -2.6f; m.forward = 0.8f
        repeat(60) { v.step(1 / 60f) }
        save(composite(bg, v, null), "3_left_turn_matched_colors")
        v.luminanceAt = null
        m.lateral = 0f; m.forward = -3f
        repeat(60) { v.step(1 / 60f) }
        save(composite(bg, v, null), "4_hard_braking_ringed")
    }

    /** Scripted drive, 15 fps for 8 s. Frames are assembled into a GIF afterwards. */
    @Test fun driveFrames() {
        val bg = scene()
        val m = FakeMotion()
        val v = view(m).apply { luminanceAt = luminanceOf(bg) }
        val dir = File(out, "drive").apply { deleteRecursively(); mkdirs() }
        data class Seg(val until: Float, val lat: Float, val fwd: Float, val label: String)
        val script = listOf(
            Seg(1.0f, 0f, 0f, "Cruising  → only the fixed side dots"),
            Seg(2.6f, 0f, 2.2f, "Speeding up  → dots appear, flow down"),
            Seg(3.4f, 0f, 0f, "Cruising"),
            Seg(5.0f, -2.8f, 0.3f, "Left turn  → dots flow right"),
            Seg(5.8f, 0f, 0f, "Cruising"),
            Seg(7.0f, 0f, -3.2f, "Braking  → dots flow up"),
            Seg(8.0f, 0f, 0f, "Stopped"),
        )
        val fps = 15
        var t = 0f
        var frame = 0
        while (t < 8f) {
            val seg = script.first { t < it.until }
            // Ease motion in/out so it looks like a real car rather than a step.
            m.lateral += (seg.lat - m.lateral) * 0.35f
            m.forward += (seg.fwd - m.forward) * 0.35f
            repeat(60 / fps) { v.step(1 / 60f) }
            val b = composite(bg, v, seg.label)
            val small = Bitmap.createScaledBitmap(b, 1000, 600, true)
            File(dir, "f%03d.png".format(frame++)).outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
            t += 1f / fps
        }
    }
}
