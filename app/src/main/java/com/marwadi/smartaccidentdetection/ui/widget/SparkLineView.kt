package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.use
import androidx.core.graphics.ColorUtils
import com.marwadi.smartaccidentdetection.R

/**
 * Compact trace of a series of values — the trip's speed history, or recent
 * drive scores.
 *
 * Points are joined with a Catmull-Rom-style smoothing (implemented as cubic
 * segments with tangents derived from each point's neighbours) so a sparse GPS
 * trace reads as a curve rather than a polyline. The newest value carries a
 * glowing dot, and the whole path draws itself on when the data first arrives.
 */
class SparkLineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        const val REVEAL_MS = 900L
        /** Smoothing strength; 0 would give straight segments. */
        const val TENSION = 0.18f
        const val MAX_POINTS = 120
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val baselinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val linePath = Path()
    private val fillPath = Path()
    private val density = resources.displayMetrics.density

    private var values: FloatArray = FloatArray(0)
    private var drawFill: Boolean = true
    private var lineColor: Int = 0

    /** Position of the newest sample, cached by [rebuildPaths] for the head dot. */
    private var lastPointX = 0f
    private var lastPointY = 0f

    /** 0..1 horizontal reveal when new data arrives. */
    private var reveal = 1f
    private var revealAnimator: ValueAnimator? = null

    init {
        context.obtainStyledAttributes(attrs, R.styleable.SparkLineView).use { array ->
            lineColor = array.getColor(
                R.styleable.SparkLineView_sparkColor,
                ContextCompat.getColor(context, R.color.accent)
            )
            drawFill = array.getBoolean(R.styleable.SparkLineView_sparkFill, true)
        }
        linePaint.strokeWidth = 2.5f * density
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Replaces the series. Only the most recent [MAX_POINTS] are kept, so a long
     * trip does not grow the path without bound.
     */
    fun setValues(series: List<Float>) {
        val trimmed = if (series.size > MAX_POINTS) {
            series.subList(series.size - MAX_POINTS, series.size)
        } else {
            series
        }
        val wasEmpty = values.isEmpty()
        values = trimmed.toFloatArray()
        rebuildPaths()
        if (wasEmpty && values.size > 1 && Motion.animationsEnabled()) {
            startReveal()
        } else {
            reveal = 1f
        }
        invalidate()
    }

    fun setLineColor(color: Int) {
        if (lineColor == color) return
        lineColor = color
        rebuildShaders()
        invalidate()
    }

    private fun startReveal() {
        revealAnimator?.cancel()
        revealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = REVEAL_MS
            interpolator = Motion.standard
            addUpdateListener {
                reveal = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders()
        rebuildPaths()
    }

    private fun rebuildShaders() {
        if (height <= 0) return
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(
                ColorUtils.setAlphaComponent(lineColor, 90),
                Color.TRANSPARENT
            ),
            null,
            Shader.TileMode.CLAMP
        )
    }

    private fun rebuildPaths() {
        linePath.reset()
        fillPath.reset()
        if (values.size < 2 || width <= 0 || height <= 0) return

        val padding = linePaint.strokeWidth
        val usableWidth = width - padding * 2f
        val usableHeight = height - padding * 2f
        if (usableWidth <= 0f || usableHeight <= 0f) return

        var minValue = values[0]
        var maxValue = values[0]
        for (value in values) {
            if (value < minValue) minValue = value
            if (value > maxValue) maxValue = value
        }
        // A flat series would divide by zero; show it as a centred line instead.
        val span = (maxValue - minValue).takeIf { it > 0.001f } ?: 1f
        val flat = maxValue - minValue <= 0.001f

        val stepX = usableWidth / (values.size - 1)
        fun pointX(index: Int) = padding + stepX * index
        fun pointY(index: Int): Float {
            if (flat) return padding + usableHeight / 2f
            val normalised = (values[index] - minValue) / span
            return padding + usableHeight * (1f - normalised)
        }

        linePath.moveTo(pointX(0), pointY(0))
        for (index in 0 until values.size - 1) {
            val x0 = pointX(index)
            val y0 = pointY(index)
            val x1 = pointX(index + 1)
            val y1 = pointY(index + 1)
            // Tangents from the surrounding points give a smooth, non-overshooting curve.
            val prevY = pointY((index - 1).coerceAtLeast(0))
            val nextY = pointY((index + 2).coerceAtMost(values.size - 1))
            val control1X = x0 + stepX * TENSION
            val control1Y = y0 + (y1 - prevY) * TENSION
            val control2X = x1 - stepX * TENSION
            val control2Y = y1 - (nextY - y0) * TENSION
            linePath.cubicTo(control1X, control1Y, control2X, control2Y, x1, y1)
        }

        fillPath.set(linePath)
        fillPath.lineTo(pointX(values.size - 1), height.toFloat())
        fillPath.lineTo(pointX(0), height.toFloat())
        fillPath.close()

        lastPointX = pointX(values.size - 1)
        lastPointY = pointY(values.size - 1)
    }

    override fun onDraw(canvas: Canvas) {
        baselinePaint.strokeWidth = 1f * density
        baselinePaint.color = ContextCompat.getColor(context, R.color.glass_border)
        canvas.drawLine(0f, height - 0.5f, width.toFloat(), height - 0.5f, baselinePaint)

        if (values.size < 2) return

        val saved = canvas.save()
        canvas.clipRect(0f, 0f, width * reveal, height.toFloat())

        if (drawFill) canvas.drawPath(fillPath, fillPaint)
        linePaint.color = lineColor
        canvas.drawPath(linePath, linePaint)

        canvas.restoreToCount(saved)

        // Glowing dot on the newest sample, held back until the reveal reaches it.
        if (reveal > 0.98f) {
            dotPaint.color = ColorUtils.setAlphaComponent(lineColor, 80)
            canvas.drawCircle(lastPointX, lastPointY, 5f * density, dotPaint)
            dotPaint.color = lineColor
            canvas.drawCircle(lastPointX, lastPointY, 2.5f * density, dotPaint)
        }
    }

    override fun onDetachedFromWindow() {
        revealAnimator?.cancel()
        revealAnimator = null
        super.onDetachedFromWindow()
    }
}
