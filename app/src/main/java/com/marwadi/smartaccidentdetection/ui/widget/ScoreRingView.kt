package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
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
 * Circular gauge for the Drive Score: a 270-degree arc that sweeps up to the
 * value with a slight overshoot, a glowing cap on the arc head, and the score
 * and grade set in the middle.
 *
 * A null score means "not enough data to judge" — the gauge shows a dash rather
 * than inventing a zero, which would read as a terrible drive.
 */
class ScoreRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        const val START_ANGLE = 135f
        const val SWEEP_RANGE = 270f
        const val GROW_MS = 1_100L
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
    private val gradePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val arcBounds = RectF()
    private val density = resources.displayMetrics.density

    private var thickness: Float = 12f * density
    private var caption: String = ""

    private var score: Int? = null
    /** Animated 0..100, which may differ from [score] mid-animation. */
    private var shownScore = 0f
    private var grower: ValueAnimator? = null

    init {
        context.obtainStyledAttributes(attrs, R.styleable.ScoreRingView).use { array ->
            thickness = array.getDimension(
                R.styleable.ScoreRingView_ringThickness, 12f * density
            )
            caption = array.getString(R.styleable.ScoreRingView_ringCaption) ?: ""
        }
        setWillNotDraw(false)
    }

    /**
     * @param value 0..100, or null when the trip was too short to score.
     */
    fun setScore(value: Int?, animate: Boolean = true) {
        val clamped = value?.coerceIn(0, 100)
        if (score == clamped) return
        score = clamped
        contentDescription = when (clamped) {
            null -> context.getString(R.string.score_ring_unavailable_a11y)
            else -> context.getString(R.string.score_ring_a11y, clamped, gradeFor(clamped))
        }
        val target = (clamped ?: 0).toFloat()
        grower?.cancel()
        if (!animate || !Motion.animationsEnabled()) {
            shownScore = target
            invalidate()
            return
        }
        grower = ValueAnimator.ofFloat(shownScore, target).apply {
            duration = GROW_MS
            interpolator = Motion.spring
            addUpdateListener {
                shownScore = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun setCaption(text: String) {
        if (caption == text) return
        caption = text
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = min(w, h).toFloat()
        val inset = thickness / 2f + 2f * density
        val left = (w - size) / 2f + inset
        val top = (h - size) / 2f + inset
        arcBounds.set(left, top, left + size - inset * 2f, top + size - inset * 2f)

        // Red through amber to mint across the arc's travel, so the colour at
        // the head of the arc already tells you roughly how the score reads.
        arcPaint.shader = SweepGradient(
            arcBounds.centerX(), arcBounds.centerY(),
            intArrayOf(
                ContextCompat.getColor(context, R.color.sos),
                ContextCompat.getColor(context, R.color.warn),
                ContextCompat.getColor(context, R.color.safe),
                ContextCompat.getColor(context, R.color.sos)
            ),
            floatArrayOf(0.375f, 0.6f, 0.95f, 1f)
        )

        scorePaint.textSize = size * 0.30f
        gradePaint.textSize = size * 0.085f
        captionPaint.textSize = size * 0.068f
    }

    override fun onDraw(canvas: Canvas) {
        if (arcBounds.isEmpty) return

        trackPaint.strokeWidth = thickness
        trackPaint.color = ContextCompat.getColor(context, R.color.glass_border)
        canvas.drawArc(arcBounds, START_ANGLE, SWEEP_RANGE, false, trackPaint)

        val hasScore = score != null
        val fraction = (shownScore / 100f).coerceIn(0f, 1f)
        val sweep = SWEEP_RANGE * fraction

        if (hasScore && sweep > 0.5f) {
            arcPaint.strokeWidth = thickness
            canvas.drawArc(arcBounds, START_ANGLE, sweep, false, arcPaint)

            // Glowing cap sitting on the head of the arc.
            val headAngle = Math.toRadians((START_ANGLE + sweep).toDouble())
            val radius = arcBounds.width() / 2f
            val hx = arcBounds.centerX() + (cos(headAngle) * radius).toFloat()
            val hy = arcBounds.centerY() + (sin(headAngle) * radius).toFloat()
            val tone = toneFor(shownScore)
            capPaint.color = ColorUtils.setAlphaComponent(tone, 70)
            canvas.drawCircle(hx, hy, thickness * 1.15f, capPaint)
            capPaint.color = tone
            canvas.drawCircle(hx, hy, thickness * 0.42f, capPaint)
        }

        val centreX = arcBounds.centerX()
        val centreY = arcBounds.centerY()

        scorePaint.color = ContextCompat.getColor(context, R.color.text_primary)
        val scoreText = if (hasScore) shownScore.toInt().toString() else "–"
        // Offset so the numeral sits optically centred rather than baseline centred.
        canvas.drawText(scoreText, centreX, centreY + scorePaint.textSize * 0.34f, scorePaint)

        if (hasScore) {
            gradePaint.color = toneFor(shownScore)
            canvas.drawText(
                gradeFor(shownScore.toInt()),
                centreX,
                centreY + scorePaint.textSize * 0.34f + gradePaint.textSize * 1.5f,
                gradePaint
            )
        }

        if (caption.isNotEmpty()) {
            captionPaint.color = ContextCompat.getColor(context, R.color.text_tertiary)
            canvas.drawText(
                caption,
                centreX,
                centreY - scorePaint.textSize * 0.55f,
                captionPaint
            )
        }
    }

    private fun toneFor(value: Float): Int = ContextCompat.getColor(
        context,
        when {
            value >= 75f -> R.color.safe
            value >= 60f -> R.color.warn
            else -> R.color.sos
        }
    )

    private fun gradeFor(value: Int): String = context.getString(
        when {
            value >= 90 -> R.string.score_grade_excellent
            value >= 75 -> R.string.score_grade_good
            value >= 60 -> R.string.score_grade_fair
            else -> R.string.score_grade_poor
        }
    )

    override fun onDetachedFromWindow() {
        grower?.cancel()
        grower = null
        super.onDetachedFromWindow()
    }
}
