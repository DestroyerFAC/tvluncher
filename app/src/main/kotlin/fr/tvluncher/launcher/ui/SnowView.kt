package fr.tvluncher.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/**
 * Light snowfall drawn over the background during the holidays.
 *
 * Seventy circles at 30 frames per second on one hardware-accelerated view: no
 * bitmaps, no allocation per frame, and it stops entirely when the home screen
 * is not visible, so it costs nothing while an app is running.
 */
class SnowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    // Per flake: x, y, radius, fall speed (px/s), sway phase, alpha.
    private val flakes = FloatArray(COUNT * FIELDS)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val random = Random(2026)
    private var running = false
    private var lastFrameNanos = 0L
    private var elapsed = 0f

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrameNanos == 0L) 0f else (frameTimeNanos - lastFrameNanos) / 1e9f
            lastFrameNanos = frameTimeNanos
            step(dt.coerceAtMost(0.1f))
            invalidate()
            Choreographer.getInstance().postFrameCallbackDelayed(this, FRAME_DELAY_MS)
        }
    }

    init {
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun start() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frame)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val density = resources.displayMetrics.density
        for (i in 0 until COUNT) seed(i, w, h, density, anywhere = true)
    }

    private fun seed(i: Int, w: Int, h: Int, density: Float, anywhere: Boolean) {
        val o = i * FIELDS
        val depth = random.nextFloat()
        flakes[o] = random.nextFloat() * w
        flakes[o + 1] = if (anywhere) random.nextFloat() * h else -10f * density
        flakes[o + 2] = (1.2f + depth * 2.6f) * density
        flakes[o + 3] = (18f + depth * 42f) * density
        flakes[o + 4] = random.nextFloat() * 6.28f
        flakes[o + 5] = 0.35f + depth * 0.5f
    }

    private fun step(dt: Float) {
        if (width == 0 || height == 0) return
        elapsed += dt
        val density = resources.displayMetrics.density
        for (i in 0 until COUNT) {
            val o = i * FIELDS
            flakes[o + 1] += flakes[o + 3] * dt
            flakes[o] += sin(elapsed * 0.8f + flakes[o + 4]) * 12f * density * dt
            if (flakes[o + 1] > height + 10f * density) seed(i, width, height, density, anywhere = false)
        }
    }

    override fun onDraw(canvas: Canvas) {
        for (i in 0 until COUNT) {
            val o = i * FIELDS
            paint.alpha = (flakes[o + 5] * 255).toInt()
            canvas.drawCircle(flakes[o], flakes[o + 1], flakes[o + 2], paint)
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val COUNT = 70
        const val FIELDS = 6
        const val FRAME_DELAY_MS = 33L
    }
}
