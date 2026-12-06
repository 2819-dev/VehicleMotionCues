package com.vmc.motioncues

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Full-screen, transparent, non-touchable view that draws the motion cue dots.
 *
 *  - Side dots: a column of 4 dots near each edge, always visible and fixed in place. They're
 *    steady landmarks, like the edge of a window.
 *  - Motion dots: appear between the columns as the car moves. Gentle motion brings out a few;
 *    stronger motion brings out more. They flow the way your body is pushed (speeding up → they
 *    flow down, braking → up, turning left → right), so your eyes see what your body feels.
 */
class DotsView(
    context: Context,
    private val motion: MotionSource,
) : View(context) {

    /** Returns screen luminance 0..1 at a point given as fractions of the screen, or null. */
    @Volatile var luminanceAt: ((Float, Float) -> Float?)? = null
    @Volatile var dotScale = 1f
        set(v) { field = v; postInvalidate() }
    @Volatile var sensitivity = 1f
    var onSizeChangedListener: ((Int, Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    /** Sub-cell offset of the moving lattice, in px, kept within one lattice spacing. */
    internal var flowX = 0f; private set
    internal var flowY = 0f; private set
    /** Whole lattice cells the flow has moved, so each motion dot keeps its identity. */
    private var cellX = 0
    private var cellY = 0
    /** How much motion is showing, 0 (none) … 1 (every motion dot visible). */
    internal var level = 0f; private set
    private var lastFrame = 0L
    private var lastColorRefresh = 0L
    private var running = false

    private val frame = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.nanoTime()
            val dt = if (lastFrame == 0L) 1 / 60f else ((now - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
            lastFrame = now
            if (step(dt) || luminanceAt != null && now - lastColorRefresh > 200_000_000L) {
                // Something moved (or screen colors may have changed): draw at full frame rate.
                lastColorRefresh = now
                invalidate()
                postOnAnimation(this)
            } else {
                // At rest: don't redraw; check again shortly. Saves battery on long drives.
                postDelayed(this, 100)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        lastFrame = 0L
        postOnAnimation(frame)
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        onSizeChangedListener?.invoke(w, h)
    }

    /**
     * Advances the animation by [dt] seconds. Called every frame; also used by tests.
     * Returns true if anything visible changed.
     */
    internal fun step(dt: Float): Boolean {
        val prevLevel = level
        val lat = (motion.lateral * sensitivity).takeIf { it.isFinite() } ?: 0f
        val fwd = (motion.forward * sensitivity).takeIf { it.isFinite() } ?: 0f
        val spacing = spacing()

        // How many motion dots show: none below ~0.3 m/s², all of them by ~2.3 m/s².
        val mag = sqrt(lat * lat + fwd * fwd)
        val target = ((mag - 0.3f) / 2f).coerceIn(0f, 1f)
        val tau = if (target > level) 0.25f else 1.2f   // appear quickly, fade out gently
        level += (target - level) * (1f - exp(-dt / tau))
        if (level < 0.003f && target == 0f) level = 0f
        if (!level.isFinite()) level = 0f

        // Flow the way the body is pushed: opposite to the car's acceleration.
        val speed = 0.06f * minDim()          // px/s per m/s²
        flowX += -lat * speed * dt
        flowY += fwd * speed * dt
        if (!flowX.isFinite() || !flowY.isFinite()) { flowX = 0f; flowY = 0f }
        val kx = floor(flowX / spacing).toInt()
        val ky = floor(flowY / spacing).toInt()
        flowX -= kx * spacing; cellX += kx
        flowY -= ky * spacing; cellY += ky

        return level > 0f || level != prevLevel
    }

    private fun minDim() = min(width, height).toFloat().coerceAtLeast(1f)
    private fun radius() = 7f * density * dotScale
    private fun spacing() = minDim() / 4.2f
    /** Distance of the side columns from the screen edges. */
    internal fun sideMargin() = radius() * 2f + 20f * density
    /** Vertical position of side dot [i] (0–3): spread from 10% to 90% of the height. */
    internal fun sideY(i: Int) = height * (0.1f + 0.8f * i / 3f)

    /** Stable per-dot value in [0, 1): decides at which motion level a dot appears. */
    private fun threshold(ix: Int, iy: Int): Float {
        var h = ix * 0x27d4eb2d + iy * 0x165667b1
        h = (h xor (h ushr 15)) * 0x2c1b3c6d
        h = h xor (h ushr 12)
        return (h and 0xFFFF) / 65536f
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val r = radius()
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val lum = luminanceAt

        // Side columns: 4 fixed dots each.
        val margin = sideMargin()
        for (side in 0..1) {
            val x = if (side == 0) margin else w - margin
            for (i in 0..3) drawDot(canvas, x, sideY(i), r, 1f, lum, night, side * 4 + i)
        }

        // Motion dots between the columns.
        if (level <= 0f) return
        val spacing = spacing()
        val left = margin + spacing * 0.6f
        val right = w - margin - spacing * 0.6f
        var row = -1
        while (true) {
            val y = flowY + row * spacing
            if (y > h + spacing) break
            val idY = row - cellY
            // Stagger alternate rows for a natural, non-grid look (follows the dot, not the screen).
            val stagger = if (idY and 1 == 0) 0f else spacing / 2f
            var col = -1
            while (true) {
                val x = flowX + stagger + col * spacing
                if (x > w + spacing) break
                if (x in left..right && y in 0f..h) {
                    // Each dot fades in once the motion level passes its own threshold, so
                    // stronger motion shows more dots. Thresholds top out at 0.85 → all appear.
                    val thr = threshold(col - cellX, idY) * 0.85f
                    var a = ((level - thr) / 0.12f).coerceIn(0f, 1f)
                    // Soften dots right next to the side columns so the two layers stay distinct.
                    a *= (min(x - left, right - x) / (spacing * 0.5f)).coerceIn(0f, 1f)
                    if (a > 0.01f) drawDot(canvas, x, y, r * 0.8f, a, lum, night)
                }
                col++
            }
            row++
        }
    }

    /** Number of motion dots currently visible (for diagnostics and tests). */
    internal fun visibleMotionDots(): Int {
        if (level <= 0f || width == 0) return 0
        val spacing = spacing(); val margin = sideMargin()
        val left = margin + spacing * 0.6f; val right = width - margin - spacing * 0.6f
        var n = 0; var row = -1
        while (flowY + row * spacing <= height + spacing) {
            val y = flowY + row * spacing; val idY = row - cellY
            val stagger = if (idY and 1 == 0) 0f else spacing / 2f
            var col = -1
            while (flowX + stagger + col * spacing <= width + spacing) {
                val x = flowX + stagger + col * spacing
                if (x in left..right && y in 0f..height.toFloat() &&
                    level - threshold(col - cellX, idY) * 0.85f > 0.06f) n++
                col++
            }
            row++
        }
        return n
    }

    private val sideDark = arrayOfNulls<Boolean>(8)

    /** [key] identifies a side dot (0–7) for hysteresis; -1 for flow dots. */
    private fun drawDot(
        c: Canvas, x: Float, y: Float, r: Float, alpha: Float,
        lum: ((Float, Float) -> Float?)?, night: Boolean, key: Int = -1,
    ) {
        val l = lum?.invoke(x / width, y / height)
        // t = 1 → dark dot (bright content behind), t = 0 → light dot.
        // Always clearly dark or clearly light: mid-gray dots would vanish on mid-gray content.
        // Side dots keep their choice until the content clearly changes, so they don't flicker.
        val t = when {
            l == null -> if (night) 0f else 1f
            key < 0 -> if (l > 0.5f) 1f else 0f
            else -> {
                val dark = when {
                    l > 0.56f -> true
                    l < 0.44f -> false
                    else -> sideDark[key] ?: (l > 0.5f)
                }
                sideDark[key] = dark
                if (dark) 1f else 0f
            }
        }
        val fillV = lerp(238f, 28f, t).toInt()
        val ringV = lerp(40f, 245f, t).toInt()
        val a = (alpha * 255).toInt()
        fill.color = Color.argb(a, fillV, fillV, fillV)
        // When colors come from screen sampling the ring is only a faint edge; otherwise it's
        // what keeps the dot visible on any background.
        // Over mid-tones the ring carries more of the contrast.
        val ringA = if (l != null) 0.35f + 0.5f * (1f - (abs(l - 0.5f) / 0.25f).coerceAtMost(1f)) else 0.85f
        ring.color = Color.argb((a * ringA).toInt(), ringV, ringV, ringV)
        c.drawCircle(x, y, r, fill)
        c.drawCircle(x, y, r, ring)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
