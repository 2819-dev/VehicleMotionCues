package com.vmc.motioncues

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Full-screen, transparent, non-touchable view that draws the motion cue dots.
 *
 *  - Side dots: a column of 4 dots near each edge, always visible. They shift opposite to the
 *    vehicle's acceleration (brake → dots slide up, accelerate → down, turn left → slide right),
 *    the way loose objects in the car would.
 *  - Flow dots: a lattice spread across the screen that fades in when motion gets stronger and
 *    drifts with it, so the eyes see the same motion the body feels.
 */
class DotsView(
    context: Context,
    private val motion: MotionSource,
) : View(context) {

    /** Returns screen luminance 0..1 at a point given as fractions of the screen, or null. */
    @Volatile var luminanceAt: ((Float, Float) -> Float?)? = null
    @Volatile var dotScale = 1f
    @Volatile var sensitivity = 1f
    var onSizeChangedListener: ((Int, Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    internal var offX = 0f; private set
    internal var offY = 0f; private set
    private var flowX = 0f
    private var flowY = 0f
    internal var flowAlpha = 0f; private set
    private var lastFrame = 0L
    private var running = false

    private val frame = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.nanoTime()
            val dt = if (lastFrame == 0L) 1 / 60f else ((now - lastFrame) / 1e9f).coerceIn(0f, 0.1f)
            lastFrame = now
            step(dt)
            invalidate()
            postOnAnimation(this)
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

    /** Advances the animation by [dt] seconds. Called every frame; also used by tests. */
    internal fun step(dt: Float) {
        val lat = motion.lateral * sensitivity
        val fwd = motion.forward * sensitivity
        val minDim = min(width, height).toFloat().coerceAtLeast(1f)

        // Side dots: spring toward a displacement proportional to acceleration.
        val gain = 0.045f * minDim            // px per m/s² (≈36 px per m/s² on a P11)
        val maxOff = 0.16f * minDim
        val tx = (-lat * gain).coerceIn(-maxOff, maxOff)
        val ty = (fwd * gain).coerceIn(-maxOff, maxOff)
        val k = 1f - exp(-dt / 0.08f)
        offX += (tx - offX) * k
        offY += (ty - offY) * k

        // Flow dots: drift while accelerating, fade in with stronger motion.
        val mag = sqrt(lat * lat + fwd * fwd)
        val flowSpeed = 0.06f * minDim       // px/s per m/s²
        flowX += -lat * flowSpeed * dt
        flowY += fwd * flowSpeed * dt
        val spacing = minDim / 4.2f
        flowX -= floor(flowX / spacing) * spacing   // keep bounded over long drives
        flowY -= floor(flowY / spacing) * spacing
        val target = ((mag - 0.6f) / 1.6f).coerceIn(0f, 1f)
        val fadeTau = if (target > flowAlpha) 0.25f else 1.2f
        flowAlpha += (target - flowAlpha) * (1f - exp(-dt / fadeTau))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val minDim = min(w, h)
        val r = 7f * density * dotScale
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val lum = luminanceAt

        // Side columns: 4 dots each.
        val margin = 0.055f * w.coerceAtMost(h * 1.8f)
        for (side in 0..1) {
            val baseX = if (side == 0) margin else w - margin
            for (i in 1..4) {
                val baseY = h * i / 5f
                drawDot(canvas, baseX + offX, baseY + offY, r, 1f, lum, night)
            }
        }

        // Flow lattice across the middle of the screen.
        if (flowAlpha > 0.01f) {
            val spacing = minDim / 4.2f
            val left = margin * 2.4f
            val right = w - margin * 2.4f
            val fx = flowX - floor(flowX / spacing) * spacing
            val fy = flowY - floor(flowY / spacing) * spacing
            var row = 0
            var y = fy - spacing
            while (y < h + spacing) {
                // Stagger alternate rows for a natural, non-grid look.
                val stagger = if (row % 2 == 0) 0f else spacing / 2f
                var x = fx + stagger - spacing
                while (x < w + spacing) {
                    if (x in left..right && y in 0f..h) {
                        // Fade dots out near the side columns so the two layers stay distinct.
                        val edge = min(x - left, right - x) / spacing
                        val a = flowAlpha * edge.coerceIn(0f, 1f)
                        if (a > 0.01f) drawDot(canvas, x, y, r * 0.8f, a, lum, night)
                    }
                    x += spacing
                }
                y += spacing
                row++
            }
        }
    }

    private fun drawDot(
        c: Canvas, x: Float, y: Float, r: Float, alpha: Float,
        lum: ((Float, Float) -> Float?)?, night: Boolean,
    ) {
        val l = lum?.invoke(x / width, y / height)
        // t = 1 → dark dot (bright content behind), t = 0 → light dot.
        val t = if (l != null) smooth((l - 0.35f) / 0.3f) else if (night) 0f else 1f
        val fillV = lerp(238f, 28f, t).toInt()
        val ringV = lerp(40f, 245f, t).toInt()
        val a = (alpha * 255).toInt()
        fill.color = Color.argb(a, fillV, fillV, fillV)
        // When colors come from screen sampling the ring is only a faint edge; otherwise it's
        // what keeps the dot visible on any background.
        ring.color = Color.argb((a * if (l != null) 0.35f else 0.85f).toInt(), ringV, ringV, ringV)
        c.drawCircle(x, y, r, fill)
        c.drawCircle(x, y, r, ring)
    }

    private fun smooth(v: Float): Float {
        val x = v.coerceIn(0f, 1f); return x * x * (3 - 2 * x)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
