package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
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
 * The draining ring behind the SOS countdown number.
 *
 * Starts as a full circle and empties anticlockwise as the deadline approaches.
 * One tick per second sits around the rim, and the ambient glow pulses faster
 * and brighter as time runs out, so urgency is legible from across a room
 * without reading the digits.
 *
 * Purely decorative: the countdown digits stay a `TextView` in the layout so
 * their type styling lives in XML, and the view is marked as not important for
 * accessibility because the digits already announce the state.
 */
class CountdownRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        /** Twelve o'clock. */
        const val START_ANGLE = -90f
        const val FULL_SWEEP = 360f
        const val DRAIN_MS = 420L
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var glowShader: RadialGradient? = null
    private val shaderMatrix = Matrix()
    private var glowFilter: PorterDuffColorFilter? = null
    private var cachedGlowTone = 0

    private val arcBounds = RectF()
    private val density = resources.displayMetrics.density
    private var thickness: Float = 10f * density

    private var centreX = 0f
    private var centreY = 0f
    private var radius = 0f

    /** 1 = full time left, 0 = expired. */
    private var fraction = 1f
    private var totalSeconds = 15
    private var pulse = 0f

    private var drainAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    init {
        context.obtainStyledAttributes(attrs, R.styleable.CountdownRingView).use { array ->
            thickness = array.getDimension(
                R.styleable.CountdownRingView_countdownRingThickness, 10f * density
            )
        }
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Number of ticks to draw around the rim. */
    fun setTotalSeconds(seconds: Int) {
        val safe = seconds.coerceIn(1, 120)
        if (totalSeconds == safe) return
        totalSeconds = safe
        invalidate()
    }

    /**
     * @param value 1 = full, 0 = expired. Animated so the ring glides between
     *   the once-per-second updates the SOS session emits.
     */
    fun setFraction(value: Float, animate: Boolean = true) {
        val target = value.coerceIn(0f, 1f)
        drainAnimator?.cancel()
        if (!animate || !Motion.animationsEnabled()) {
            fraction = target
            invalidate()
            return
        }
        drainAnimator = ValueAnimator.ofFloat(fraction, target).apply {
            duration = DRAIN_MS
            interpolator = Motion.standard
            addUpdateListener {
                fraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = min(w, h).toFloat()
        centreX = w / 2f
        centreY = h / 2f
        // Leave room for the ticks that sit outside the ring.
        val inset = thickness / 2f + 10f * density
        radius = size / 2f - inset
        arcBounds.set(centreX - radius, centreY - radius, centreX + radius, centreY + radius)
        glowShader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(Color.WHITE, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (radius <= 0f) return

        // Shifts from amber towards red as the remaining time shrinks.
        val tone = ColorUtils.blendARGB(
            ContextCompat.getColor(context, R.color.sos),
            ContextCompat.getColor(context, R.color.warn),
            fraction.coerceIn(0f, 1f)
        )
        if (tone != cachedGlowTone || glowFilter == null) {
            cachedGlowTone = tone
            glowFilter = PorterDuffColorFilter(tone, PorterDuff.Mode.SRC_IN)
        }

        drawGlow(canvas)

        trackPaint.strokeWidth = thickness
        trackPaint.color = ColorUtils.setAlphaComponent(
            ContextCompat.getColor(context, R.color.sos_text_secondary), 48
        )
        canvas.drawCircle(centreX, centreY, radius, trackPaint)

        drawTicks(canvas, tone)

        if (fraction > 0.002f) {
            arcPaint.strokeWidth = thickness
            arcPaint.color = tone
            // Negative sweep so the ring unwinds anticlockwise from the top.
            canvas.drawArc(arcBounds, START_ANGLE, -FULL_SWEEP * fraction, false, arcPaint)
        }
    }

    private fun drawGlow(canvas: Canvas) {
        val shader = glowShader ?: return
        // Urgency: brighter and more pronounced as the remaining fraction drops.
        val urgency = 1f - fraction
        val strength = 0.12f + 0.3f * urgency + 0.12f * pulse * (0.3f + urgency)
        val glowRadius = radius * 1.5f
        shaderMatrix.setScale(glowRadius, glowRadius)
        shaderMatrix.postTranslate(centreX, centreY)
        shader.setLocalMatrix(shaderMatrix)
        glowPaint.shader = shader
        glowPaint.colorFilter = glowFilter
        glowPaint.alpha = (255 * strength).toInt().coerceIn(0, 255)
        canvas.drawCircle(centreX, centreY, glowRadius, glowPaint)
    }

    /** One tick per second; ticks already elapsed are dimmed. */
    private fun drawTicks(canvas: Canvas, tone: Int) {
        tickPaint.strokeWidth = 2f * density
        val tickRadius = radius + thickness / 2f + 5f * density
        val tickLength = 4f * density
        val remaining = fraction * totalSeconds
        for (index in 0 until totalSeconds) {
            val angle = Math.toRadians(START_ANGLE.toDouble() - index * (360.0 / totalSeconds))
            val spent = index >= remaining
            tickPaint.color = ColorUtils.setAlphaComponent(tone, if (spent) 40 else 190)
            val inner = tickRadius
            val outer = tickRadius + tickLength
            canvas.drawLine(
                centreX + (cos(angle) * inner).toFloat(),
                centreY + (sin(angle) * inner).toFloat(),
                centreX + (cos(angle) * outer).toFloat(),
                centreY + (sin(angle) * outer).toFloat(),
                tickPaint
            )
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pulseAnimator == null && Motion.animationsEnabled()) {
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 900L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = Motion.ambient
                addUpdateListener {
                    pulse = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        drainAnimator?.cancel(); drainAnimator = null
        pulseAnimator?.cancel(); pulseAnimator = null
        super.onDetachedFromWindow()
    }
}
