package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.use
import androidx.core.graphics.ColorUtils
import com.marwadi.smartaccidentdetection.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Speedometer arc for the trip screen.
 *
 * A 240-degree gauge with a glowing head on the live value and a redline band
 * marking the user's own speed-alert threshold. The threshold band is drawn
 * from the user's setting, not from road speed-limit data, matching how the
 * rest of the app describes it.
 *
 * The numeric readout stays a `TextView` overlaid in the layout, so the large
 * tabular numerals keep their XML type styling.
 */
class SpeedDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        const val START_ANGLE = 150f
        const val SWEEP_RANGE = 240f
        const val EASE_MS = 520L
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val redlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val arcBounds = RectF()
    private val redlineBounds = RectF()
    private val density = resources.displayMetrics.density
    private val thickness = 14f * density

    private var maxValue: Int = 160
    private var threshold: Int = 60

    /** Null means GPS has not given a usable speed; it never means stationary. */
    private var speed: Float? = null
    private var shownSpeed = 0f
    private var easer: ValueAnimator? = null

    init {
        context.obtainStyledAttributes(attrs, R.styleable.SpeedDialView).use { array ->
            maxValue = array.getInteger(R.styleable.SpeedDialView_dialMaxValue, 160)
                .coerceAtLeast(10)
        }
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** @param value km/h, or null when there is no reliable GPS speed. */
    fun setSpeed(value: Float?) {
        speed = value
        val target = (value ?: 0f).coerceIn(0f, maxValue.toFloat())
        easer?.cancel()
        if (!Motion.animationsEnabled()) {
            shownSpeed = target
            invalidate()
            return
        }
        easer = ValueAnimator.ofFloat(shownSpeed, target).apply {
            duration = EASE_MS
            interpolator = Motion.standard
            addUpdateListener {
                shownSpeed = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** The user's personal speed-alert setting, in km/h. */
    fun setThreshold(kmh: Int) {
        if (threshold == kmh) return
        threshold = kmh
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = min(w, h).toFloat()
        val inset = thickness / 2f + 8f * density
        val radius = size / 2f - inset
        val cx = w / 2f
        val cy = h / 2f
        arcBounds.set(cx - radius, cy - radius, cx + radius, cy + radius)

        valuePaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(
                ContextCompat.getColor(context, R.color.accent),
                ContextCompat.getColor(context, R.color.accent_alt),
                ContextCompat.getColor(context, R.color.sos),
                ContextCompat.getColor(context, R.color.accent)
            ),
            // The gradient is laid out so the arc's own 150°..30° travel runs
            // accent -> violet -> red.
            floatArrayOf(0.417f, 0.7f, 0.97f, 1f)
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (arcBounds.isEmpty) return

        trackPaint.strokeWidth = thickness
        trackPaint.color = ContextCompat.getColor(context, R.color.glass_border)
        canvas.drawArc(arcBounds, START_ANGLE, SWEEP_RANGE, false, trackPaint)

        drawTicks(canvas)
        drawRedline(canvas)

        val fraction = (shownSpeed / maxValue).coerceIn(0f, 1f)
        val sweep = SWEEP_RANGE * fraction
        if (speed != null && sweep > 0.5f) {
            valuePaint.strokeWidth = thickness
            canvas.drawArc(arcBounds, START_ANGLE, sweep, false, valuePaint)

            val over = shownSpeed > threshold
            val tone = ContextCompat.getColor(context, if (over) R.color.sos else R.color.accent)
            val angle = Math.toRadians((START_ANGLE + sweep).toDouble())
            val radius = arcBounds.width() / 2f
            val hx = arcBounds.centerX() + (cos(angle) * radius).toFloat()
            val hy = arcBounds.centerY() + (sin(angle) * radius).toFloat()
            headPaint.color = ColorUtils.setAlphaComponent(tone, 70)
            canvas.drawCircle(hx, hy, thickness * 1.2f, headPaint)
            headPaint.color = tone
            canvas.drawCircle(hx, hy, thickness * 0.4f, headPaint)
        }
    }

    /** Graduations every 20 km/h. */
    private fun drawTicks(canvas: Canvas) {
        tickPaint.strokeWidth = 2f * density
        tickPaint.color = ContextCompat.getColor(context, R.color.text_tertiary)
        val radius = arcBounds.width() / 2f
        val inner = radius + thickness / 2f + 3f * density
        val outer = inner + 5f * density
        val steps = maxValue / 20
        if (steps <= 0) return
        for (index in 0..steps) {
            val angle = Math.toRadians(
                (START_ANGLE + SWEEP_RANGE * (index.toFloat() / steps)).toDouble()
            )
            canvas.drawLine(
                arcBounds.centerX() + (cos(angle) * inner).toFloat(),
                arcBounds.centerY() + (sin(angle) * inner).toFloat(),
                arcBounds.centerX() + (cos(angle) * outer).toFloat(),
                arcBounds.centerY() + (sin(angle) * outer).toFloat(),
                tickPaint
            )
        }
    }

    /** Band from the user's threshold to the top of the dial. */
    private fun drawRedline(canvas: Canvas) {
        val startFraction = (threshold.toFloat() / maxValue).coerceIn(0f, 1f)
        if (startFraction >= 1f) return
        redlinePaint.strokeWidth = thickness * 0.3f
        redlinePaint.color = ColorUtils.setAlphaComponent(
            ContextCompat.getColor(context, R.color.sos), 110
        )
        val offset = thickness * 0.5f + redlinePaint.strokeWidth
        redlineBounds.set(
            arcBounds.left - offset, arcBounds.top - offset,
            arcBounds.right + offset, arcBounds.bottom + offset
        )
        canvas.drawArc(
            redlineBounds,
            START_ANGLE + SWEEP_RANGE * startFraction,
            SWEEP_RANGE * (1f - startFraction),
            false,
            redlinePaint
        )
    }

    override fun onDetachedFromWindow() {
        easer?.cancel()
        easer = null
        super.onDetachedFromWindow()
    }
}
