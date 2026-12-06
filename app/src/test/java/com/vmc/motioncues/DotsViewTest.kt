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
        ys.forEachIndexed { i, y -> assertEquals(H * (0.1f + 0.8f * i / 3f), y, 3f) }
        // Spread out: from 10% to 90% of the height.
        assertTrue(ys.last() - ys.first() >= H * 0.79f)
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

    /** Side-column dot centres: within a few px of the column positions. */
    private fun sideDots(v: DotsView) = blobs(render(v)).filter {
        Math.abs(it.first - v.sideMargin()) < 6f || Math.abs(it.first - (W - v.sideMargin())) < 6f
    }

    @Test fun sideDots_neverMove_evenInHardestMotion() {
        val m = FakeMotion(); val v = view(m).apply { sensitivity = 3f }
        val rest = sideDots(v).sortedWith(compareBy({ it.first }, { it.second }))
        for ((lat, fwd) in listOf(-20f to 0f, 20f to 0f, 0f to 20f, 0f to -20f, 8f to -8f)) {
            m.lateral = lat; m.forward = fwd; settle(v, 1f)
            val now = sideDots(v).sortedWith(compareBy({ it.first }, { it.second }))
            assertEquals(8, now.size)
            now.zip(rest).forEach { (a, b) ->
                assertEquals(b.first, a.first, 1f); assertEquals(b.second, a.second, 1f)
            }
        }
    }

    @Test fun moreMotion_moreDots() {
        val m = FakeMotion(); val v = view(m)
        val counts = listOf(0f, 0.6f, 1.2f, 1.8f, 3f).map { a ->
            m.forward = a; settle(v, 2f); v.visibleMotionDots()
        }
        assertEquals("no motion → only the side dots", 0, counts[0])
        assertTrue("gentle motion shows a few: $counts", counts[1] in 1..8)
        for (i in 1 until counts.size) assertTrue("should grow: $counts", counts[i] >= counts[i - 1])
        assertTrue("strong motion fills the screen: $counts", counts.last() >= 20)
    }

    @Test fun motionDots_flowTheWayYouArePushed() {
        val m = FakeMotion(); val v = view(m)
        fun travel(lat: Float, fwd: Float): Pair<Float, Float> {
            val x0 = v.flowX; val y0 = v.flowY
            m.lateral = lat; m.forward = fwd; v.step(1 / 60f)
            return (v.flowX - x0) to (v.flowY - y0)
        }
        assertTrue("speeding up → down", travel(0f, 2f).second > 0f)
        assertTrue("braking → up", travel(0f, -2f).second < 0f)
        assertTrue("left turn → right", travel(-2f, 0f).first > 0f)
        assertTrue("right turn → left", travel(2f, 0f).first < 0f)
    }

    @Test fun motionDots_keepTheirIdentityWhileFlowing() {
        // A dot that's visible must not blink out just because the lattice wrapped a cell.
        val m = FakeMotion(); val v = view(m)
        m.forward = 1.0f; settle(v, 2f)
        val counts = (0 until 240).map { v.step(1 / 60f); v.visibleMotionDots() }
        assertTrue("count jumped around: ${counts.distinct()}", counts.max() - counts.min() <= 6)
    }

    @Test fun sensitivity_showsMoreDotsForSameMotion() {
        val m = FakeMotion(); m.forward = 0.8f
        val low = view(m).apply { sensitivity = 0.5f }; settle(low, 2f)
        val high = view(m).apply { sensitivity = 2f }; settle(high, 2f)
        assertTrue("${low.visibleMotionDots()} vs ${high.visibleMotionDots()}", high.visibleMotionDots() > low.visibleMotionDots())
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
        val left = b.getPixel(v.sideMargin().toInt(), v.sideY(0).toInt())
        val right = b.getPixel((W - v.sideMargin()).toInt(), v.sideY(0).toInt())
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
            val c = b.getPixel(v.sideMargin().toInt(), v.sideY(0).toInt())
            assertTrue("lum=$lum dot=${Color.red(c)} bg=$g", Math.abs(Color.red(c) - g) > 60)
        }
    }

    @Test fun noMatching_dotsHaveContrastRing_visibleOnBlackAndWhite() {
        val v = view(FakeMotion())
        for (bgColor in listOf(Color.WHITE, Color.BLACK)) {
            val bg = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).apply { eraseColor(bgColor) }
            val b = render(v, bg)
            val cx = v.sideMargin().toInt(); val cy = v.sideY(0).toInt()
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
