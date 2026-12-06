package com.vmc.motioncues

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

class FakeMotion : MotionSource {
    override var lateral = 0f
    override var forward = 0f
}

/** Renders the dots to bitmaps and checks what's actually drawn. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w1333dp-h800dp-land-hdpi") // Lenovo Tab P11: 2000×1200 px
class DotsViewTest {

    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val W = 2000
    private val H = 1200

    private fun view(m: MotionSource) = DotsView(ctx, m).apply {
        measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        layout(0, 0, W, H)
    }

    private fun render(v: View, bg: Bitmap? = null): Bitmap {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        if (bg != null) c.drawBitmap(bg, 0f, 0f, null)
        v.draw(c)
        return b
    }

    /** Centroids of connected non-transparent blobs. */
    private fun blobs(b: Bitmap): List<Pair<Float, Float>> {
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val seen = BooleanArray(w * h)
        val out = mutableListOf<Pair<Float, Float>>()
        val stack = ArrayDeque<Int>()
        for (i in px.indices) {
            if (seen[i] || Color.alpha(px[i]) < 40) continue
            var sx = 0L; var sy = 0L; var n = 0
            stack.addLast(i); seen[i] = true
            while (stack.isNotEmpty()) {
                val j = stack.removeLast(); val x = j % w; val y = j / w
                sx += x; sy += y; n++
                for ((dx, dy) in arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val k = ny * w + nx
                    if (!seen[k] && Color.alpha(px[k]) >= 40) { seen[k] = true; stack.addLast(k) }
                }
            }
            if (n > 20) out += (sx.toFloat() / n) to (sy.toFloat() / n)
        }
        return out
    }

    private fun save(b: Bitmap, name: String) {
        val dir = File(System.getProperty("screenshots.dir") ?: "build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun settle(v: DotsView, seconds: Float) = repeat((seconds * 60).toInt()) { v.step(1 / 60f) }

    @Test fun atRest_showsFourDotsOnEachSide() {
        val v = view(FakeMotion()); settle(v, 1f)
        val dots = blobs(render(v))
        assertEquals(8, dots.size)
        assertEquals(4, dots.count { it.first < W * 0.15f })
        assertEquals(4, dots.count { it.first > W * 0.85f })
        // Evenly spread vertically at 1/5 … 4/5 of the height.
        val ys = dots.filter { it.first < W / 2 }.map { it.second }.sorted()
        ys.forEachIndexed { i, y -> assertEquals(H * (i + 1) / 5f, y, 3f) }
    }

    @Test fun atRest_noRedrawNeeded_motionWakesItUp() {
        val m = FakeMotion(); val v = view(m)
        settle(v, 1f)
        assertTrue("idle frame should not need a redraw", !v.step(1 / 60f))
        m.forward = 1f
        assertTrue(v.step(1 / 60f))
    }

    @Test fun nanMotion_neverMakesDotsDisappear() {
        val m = FakeMotion(); val v = view(m)
        m.lateral = Float.NaN; m.forward = Float.POSITIVE_INFINITY; settle(v, 0.5f)
        assertEquals(8, blobs(render(v)).size)
        m.lateral = 0f; m.forward = 0f; settle(v, 0.5f)
        assertEquals(8, blobs(render(v)).size)
    }

    @Test fun speedingUp_dotsSlideDown_braking_dotsSlideUp() {
        val m = FakeMotion(); val v = view(m)
        m.forward = 2f; settle(v, 0.5f)
        assertTrue("offY=${v.offY}", v.offY > 80f)
        m.forward = -2f; settle(v, 0.5f)
        assertTrue("offY=${v.offY}", v.offY < -80f)
        assertEquals(0f, v.offX, 0.01f)
    }

    @Test fun leftTurn_dotsSlideRight() {
        val m = FakeMotion(); val v = view(m)
        m.lateral = -2f; settle(v, 0.5f)
        assertTrue("offX=${v.offX}", v.offX > 80f)
        val dots = blobs(render(v))
        assertTrue(dots.filter { it.first < W / 2 }.all { it.first > v.sideMargin() + 80 })
    }

    @Test fun hardestTurns_neverPushSideDotsOffScreen() {
        val m = FakeMotion(); val v = view(m).apply { dotScale = 2f; sensitivity = 3f }
        for (lat in listOf(-20f, 20f)) {
            m.lateral = lat; m.forward = 20f * Math.signum(lat); settle(v, 1f)
            val r = 7f * ctx.resources.displayMetrics.density * 2f
            val xs = listOf(v.sideMargin() + v.offX, W - v.sideMargin() + v.offX)
            xs.forEach { x -> assertTrue("x=$x", x - r >= 0 && x + r <= W) }
            val ys = (1..4).map { H * it / 5f + v.offY }
            ys.forEach { y -> assertTrue("y=$y", y - r >= 0 && y + r <= H) }
        }
    }

    @Test fun displacementIsCapped() {
        val m = FakeMotion(); val v = view(m)
        m.forward = 50f; settle(v, 1f)
        assertTrue(v.offY <= v.maxOffY() + 0.5f)
    }

    @Test fun sensitivityScalesMotion() {
        val m = FakeMotion(); m.forward = 1f
        val v1 = view(m).apply { sensitivity = 0.5f }; settle(v1, 1f)
        val v2 = view(m).apply { sensitivity = 2f }; settle(v2, 1f)
        assertEquals(4f, v2.offY / v1.offY, 0.1f)
    }

    @Test fun dotSizeSlider_changesRadius() {
        fun area(scale: Float): Int {
            val v = view(FakeMotion()).apply { dotScale = scale }
            val b = render(v)
            val px = IntArray(W * H); b.getPixels(px, 0, W, 0, 0, W, H)
            return px.count { Color.alpha(it) > 40 }
        }
        // Fill area quadruples; the fixed-width ring makes the total a bit less than 4×.
        val ratio = area(2f).toFloat() / area(1f)
        assertTrue("ratio=$ratio", ratio in 3.2f..4.2f)
    }

    @Test fun strongMotion_extraDotsAppearAcrossScreen_andFadeAway() {
        val m = FakeMotion(); val v = view(m)
        m.lateral = 0.3f; settle(v, 1f)
        assertEquals("gentle motion: only side dots", 8, blobs(render(v)).size)
        m.lateral = -3f; m.forward = 1.5f; settle(v, 1f)
        val strong = render(v)
        save(strong, "dots_strong_motion")
        val middle = blobs(strong).filter { it.first in W * 0.2f..W * 0.8f }
        assertTrue("middle dots=${middle.size}", middle.size >= 10)
        m.lateral = 0f; m.forward = 0f; settle(v, 6f)
        assertEquals(8, blobs(render(v)).size)
    }

    @Test fun matchColors_darkDotsOnBright_lightDotsOnDark() {
        // Background: bright on the left half, dark on the right half.
        val bg = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bg).apply { drawColor(Color.WHITE); drawRect(W / 2f, 0f, W.toFloat(), H.toFloat(), Paint().apply { color = Color.rgb(15, 15, 20) }) }
        val v = view(FakeMotion())
        v.luminanceAt = { fx, _ -> if (fx < 0.5f) 1f else 0.05f }
        val b = render(v)
        val left = b.getPixel(v.sideMargin().toInt(), H / 5)
        val right = b.getPixel((W - v.sideMargin()).toInt(), H / 5)
        assertTrue("left=${Integer.toHexString(left)}", Color.red(left) < 90)
        assertTrue("right=${Integer.toHexString(right)}", Color.red(right) > 170)
    }

    @Test fun matchColors_dotsStayVisibleOnMidGray() {
        val v = view(FakeMotion())
        for (lum in listOf(0.40f, 0.48f, 0.5f, 0.52f, 0.6f)) {
            val g = (lum * 255).toInt()
            val bg = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(g, g, g)) }
            v.luminanceAt = { _, _ -> lum }
            val b = render(v, bg)
            val c = b.getPixel(v.sideMargin().toInt(), H / 5)
            assertTrue("lum=$lum dot=${Color.red(c)} bg=$g", Math.abs(Color.red(c) - g) > 60)
        }
    }

    @Test fun noMatching_dotsHaveContrastRing_visibleOnBlackAndWhite() {
        val v = view(FakeMotion())
        for (bgColor in listOf(Color.WHITE, Color.BLACK)) {
            val bg = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).apply { eraseColor(bgColor) }
            val b = render(v, bg)
            val cx = v.sideMargin().toInt(); val cy = H / 5
            val r = (7f * ctx.resources.displayMetrics.density).toInt()
            // Some pixel within the dot must contrast strongly with the background.
            val contrast = (cx - r..cx + r).maxOf { x -> Math.abs(Color.red(b.getPixel(x, cy)) - Color.red(bgColor)) }
            assertTrue("contrast $contrast on ${Integer.toHexString(bgColor)}", contrast > 120)
        }
    }

    @Test fun previewScreenshots() {
        // A stand-in "video" frame: sky-to-road gradient, so both dot colors show up.
        val bg = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(bg).drawRect(0f, 0f, W.toFloat(), H.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, H.toFloat(), Color.rgb(200, 225, 250), Color.rgb(25, 30, 40), Shader.TileMode.CLAMP)
        })
        val m = FakeMotion(); val v = view(m)
        save(render(v, bg), "preview_rest_ringed")
        v.luminanceAt = { _, fy -> 0.85f - fy * 0.8f }
        save(render(v, bg), "preview_rest_matched")
        m.lateral = -2.5f; m.forward = 1f; settle(v, 1f)
        save(render(v, bg), "preview_left_turn_matched")
    }
}
