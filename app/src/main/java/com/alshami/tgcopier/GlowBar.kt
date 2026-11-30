package com.alshami.tgcopier

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs

/**
 * شريط تقدّم بتدرّج لوني ولمعة متحركة.
 * - progress: من 0 إلى 1 مع انتقال ناعم.
 * - active: لمعة تتحرك فوق الجزء المكتمل أثناء العمل.
 * - indeterminate: شريحة تنزلق عندما يكون الإجمالي غير معروف.
 */
class GlowBar(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    private var target = 0f
    private var shown = 0f
    private var phase = 0f

    var active = false
        set(v) { if (field != v) { field = v; syncAnimator() } }
    var indeterminate = false
        set(v) { if (field != v) { field = v; syncAnimator() } }

    fun setProgress(p: Float) {
        target = p.coerceIn(0f, 1f)
        syncAnimator()
        invalidate()
    }

    private val cStart = Color.parseColor("#1D6FE0")
    private val cMid = Color.parseColor("#2AABEE")
    private val cEnd = Color.parseColor("#5EE7FF")

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1A2536") }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clip = Path()

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1700
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    private fun needsAnim() = active || indeterminate || abs(target - shown) > 0.002f

    private fun syncAnimator() {
        if (!isAttachedToWindow) return
        if (needsAnim() && !animator.isStarted) animator.start()
        else if (!needsAnim() && animator.isStarted) animator.cancel()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); syncAnimator() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f

        // المسار
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, trackPaint)

        clip.reset()
        clip.addRoundRect(rect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)

        if (indeterminate) {
            val seg = w * 0.38f
            val x = -seg + (w + seg) * phase
            fillPaint.shader = LinearGradient(x, 0f, x + seg, 0f,
                intArrayOf(Color.TRANSPARENT, cMid, cEnd, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            rect.set(x, 0f, x + seg, h)
            canvas.drawRoundRect(rect, r, r, fillPaint)
        } else {
            shown += (target - shown) * 0.12f
            if (abs(target - shown) < 0.002f) shown = target
            val fw = if (shown <= 0f) 0f else maxOf(w * shown, h)
            if (fw > 0f) {
                fillPaint.shader = LinearGradient(0f, 0f, fw, 0f,
                    intArrayOf(cStart, cMid, cEnd), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
                rect.set(0f, 0f, fw, h)
                canvas.drawRoundRect(rect, r, r, fillPaint)

                // توهج عند رأس الشريط
                glowPaint.shader = LinearGradient(fw - h * 3, 0f, fw, 0f,
                    Color.TRANSPARENT, Color.argb(110, 255, 255, 255), Shader.TileMode.CLAMP)
                rect.set(maxOf(0f, fw - h * 3), 0f, fw, h)
                canvas.drawRoundRect(rect, r, r, glowPaint)

                // لمعة متحركة أثناء العمل
                if (active) {
                    val band = maxOf(h * 6, fw * 0.25f)
                    val x = -band + (fw + band) * phase
                    shinePaint.shader = LinearGradient(x, 0f, x + band, 0f,
                        intArrayOf(Color.TRANSPARENT, Color.argb(90, 255, 255, 255), Color.TRANSPARENT),
                        null, Shader.TileMode.CLAMP)
                    canvas.save()
                    rect.set(0f, 0f, fw, h)
                    val fc = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }
                    canvas.clipPath(fc)
                    canvas.drawRect(x, 0f, x + band, h, shinePaint)
                    canvas.restore()
                }
            }
            if (!needsAnim()) post { syncAnimator() }
        }
        canvas.restore()
    }
}
