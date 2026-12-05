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
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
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
 * The protection hero on the dashboard: a radar dish watching for impacts.
 *
 * Replaces the three stacked `View`s and three `ObjectAnimator`s that
 * `DashboardFragment` used to drive by hand, and adds the parts that make it
 * feel alive — a rotating scan arc, concentric pulses that expand and fade,
 * perimeter ticks, and a centre shield that breathes.
 *
 * Idle and active are not two separate drawings but one drawing interpolated by
 * [activeAmount], so toggling protection cross-fades instead of snapping.
 *
 * Performance: this view animates continuously, so every gradient is built once
 * in [onSizeChanged] against a unit circle in white, then positioned with a
 * local [Matrix] and recoloured with a cached [PorterDuffColorFilter]. Nothing
 * is allocated per frame.
 */
class RadarShieldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        const val SWEEP_MS = 3_400L
        const val PULSE_MS = 2_600L
        const val BREATHE_MS = 2_200L
        const val STATE_MS = 620L
        const val PULSE_RING_COUNT = 3
        const val TICK_COUNT = 60
        /** Head of the scan arc, in turns past the matrix rotation. */
        const val SWEEP_HEAD_DEGREES = 36f
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** Unit-circle gradients, reused every frame via a local matrix. */
    private var radialShader: RadialGradient? = null
    private var sweepShader: SweepGradient? = null
    private val shaderMatrix = Matrix()

    private var toneFilter: PorterDuffColorFilter? = null
    private var cachedTone = 0

    private val shieldGlyph: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_shield)?.mutate()

    private var centreX = 0f
    private var centreY = 0f
    private var outerRadius = 0f

    private var sweepAngle = 0f
    private var pulsePhase = 0f
    private var breathe = 0f

    /** 0 = idle, 1 = actively monitoring. Animated, not toggled. */
    private var activeAmount = 0f
    private var active = false

    private var sweepAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null
    private var breatheAnimator: ValueAnimator? = null
    private var stateAnimator: ValueAnimator? = null

    private val density = resources.displayMetrics.density

    init {
        context.obtainStyledAttributes(attrs, R.styleable.RadarShieldView).use {
            active = it.getBoolean(R.styleable.RadarShieldView_radarActive, false)
        }
        activeAmount = if (active) 1f else 0f
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Drives the idle/active cross-fade. Safe to call repeatedly with the same value. */
    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        stateAnimator?.cancel()
        val target = if (value) 1f else 0f
        if (!Motion.animationsEnabled()) {
            activeAmount = target
            invalidate()
            return
        }
        stateAnimator = ValueAnimator.ofFloat(activeAmount, target).apply {
            duration = STATE_MS
            interpolator = Motion.standard
            addUpdateListener {
                activeAmount = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centreX = w / 2f
        centreY = h / 2f
        outerRadius = min(w, h) / 2f - 2f * density
        if (outerRadius <= 0f) {
            radialShader = null
            sweepShader = null
            return
        }
        // Unit circle at the origin: white core fading to nothing.
        radialShader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(Color.WHITE, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        // A short bright arc; everything past 0.26 of a turn stays transparent.
        sweepShader = SweepGradient(
            0f, 0f,
            intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.TRANSPARENT),
            floatArrayOf(0f, 0.1f, 0.26f)
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (outerRadius <= 0f) return

        val accent = ContextCompat.getColor(context, R.color.accent)
        val live = ContextCompat.getColor(context, R.color.safe)
        // Cyan when idle, mint when armed.
        val tone = ColorUtils.blendARGB(accent, live, activeAmount)
        if (tone != cachedTone || toneFilter == null) {
            cachedTone = tone
            toneFilter = PorterDuffColorFilter(tone, PorterDuff.Mode.SRC_IN)
        }

        drawAmbientGlow(canvas)
        drawPerimeter(canvas, tone)
        drawTicks(canvas, tone)
        if (activeAmount > 0.01f) {
            drawPulses(canvas, tone)
            drawSweep(canvas, tone)
        }
        drawCore(canvas, tone)
    }

    /** Positions the cached unit-circle radial gradient. */
    private fun applyRadial(paint: Paint, radius: Float, alphaFraction: Float) {
        val shader = radialShader ?: return
        shaderMatrix.setScale(radius, radius)
        shaderMatrix.postTranslate(centreX, centreY)
        shader.setLocalMatrix(shaderMatrix)
        paint.shader = shader
        paint.colorFilter = toneFilter
        paint.alpha = (255 * alphaFraction).toInt().coerceIn(0, 255)
    }

    private fun drawAmbientGlow(canvas: Canvas) {
        val strength = 0.18f + 0.26f * activeAmount + 0.05f * breathe
        applyRadial(glowPaint, outerRadius, strength)
        canvas.drawCircle(centreX, centreY, outerRadius, glowPaint)
    }

    private fun drawPerimeter(canvas: Canvas, tone: Int) {
        ringPaint.strokeWidth = 1.2f * density
        ringPaint.color = ColorUtils.setAlphaComponent(
            tone, (255 * (0.22f + 0.3f * activeAmount)).toInt().coerceIn(0, 255)
        )
        canvas.drawCircle(centreX, centreY, outerRadius, ringPaint)
        ringPaint.color = ColorUtils.setAlphaComponent(
            tone, (255 * (0.12f + 0.2f * activeAmount)).toInt().coerceIn(0, 255)
        )
        canvas.drawCircle(centreX, centreY, outerRadius * 0.72f, ringPaint)
        canvas.drawCircle(centreX, centreY, outerRadius * 0.46f, ringPaint)
    }

    /** Fine graduations around the rim; every fifth one is longer. */
    private fun drawTicks(canvas: Canvas, tone: Int) {
        tickPaint.strokeWidth = 1f * density
        val baseAlpha = 0.14f + 0.26f * activeAmount
        for (index in 0 until TICK_COUNT) {
            val angle = index * (2f * Math.PI.toFloat() / TICK_COUNT)
            val major = index % 5 == 0
            val length = if (major) outerRadius * 0.07f else outerRadius * 0.035f
            val alpha = if (major) baseAlpha * 1.6f else baseAlpha
            tickPaint.color =
                ColorUtils.setAlphaComponent(tone, (255 * alpha).toInt().coerceIn(0, 255))
            val inner = outerRadius - length
            canvas.drawLine(
                centreX + cos(angle) * inner, centreY + sin(angle) * inner,
                centreX + cos(angle) * outerRadius, centreY + sin(angle) * outerRadius,
                tickPaint
            )
        }
    }

    /** Rings that expand from the core to the rim and fade as they travel. */
    private fun drawPulses(canvas: Canvas, tone: Int) {
        pulsePaint.strokeWidth = 1.8f * density
        val innerRadius = outerRadius * 0.2f
        for (index in 0 until PULSE_RING_COUNT) {
            val phase = (pulsePhase + index.toFloat() / PULSE_RING_COUNT) % 1f
            val radius = innerRadius + (outerRadius - innerRadius) * phase
            // Fade in over the first 15% of travel, then out across the rest.
            val fade = if (phase < 0.15f) phase / 0.15f else 1f - (phase - 0.15f) / 0.85f
            val alpha = (255 * 0.45f * fade * activeAmount).toInt().coerceIn(0, 255)
            if (alpha == 0) continue
            pulsePaint.color = ColorUtils.setAlphaComponent(tone, alpha)
            canvas.drawCircle(centreX, centreY, radius, pulsePaint)
        }
    }

    /** The rotating scan arc, plus a bright dot riding its leading edge. */
    private fun drawSweep(canvas: Canvas, tone: Int) {
        val shader = sweepShader ?: return
        shaderMatrix.setRotate(sweepAngle)
        shaderMatrix.postTranslate(centreX, centreY)
        shader.setLocalMatrix(shaderMatrix)
        sweepPaint.shader = shader
        sweepPaint.colorFilter = toneFilter
        sweepPaint.alpha = (255 * 0.5f * activeAmount).toInt().coerceIn(0, 255)
        canvas.drawCircle(centreX, centreY, outerRadius, sweepPaint)

        val leadAngle = Math.toRadians((sweepAngle + SWEEP_HEAD_DEGREES).toDouble())
        val leadRadius = outerRadius * 0.93f
        dotPaint.color = ColorUtils.setAlphaComponent(
            tone, (255 * activeAmount).toInt().coerceIn(0, 255)
        )
        canvas.drawCircle(
            centreX + (cos(leadAngle) * leadRadius).toFloat(),
            centreY + (sin(leadAngle) * leadRadius).toFloat(),
            2.5f * density,
            dotPaint
        )
    }

    /** Centre disc plus the shield glyph, breathing gently. */
    private fun drawCore(canvas: Canvas, tone: Int) {
        val coreRadius = outerRadius * 0.3f * (1f + 0.035f * breathe)
        applyRadial(corePaint, coreRadius * 1.6f, 0.3f + 0.25f * activeAmount)
        canvas.drawCircle(centreX, centreY, coreRadius * 1.6f, corePaint)

        val glyph = shieldGlyph ?: return
        val half = (coreRadius * 0.88f).toInt()
        glyph.setBounds(
            (centreX - half).toInt(), (centreY - half).toInt(),
            (centreX + half).toInt(), (centreY + half).toInt()
        )
        glyph.setTint(tone)
        glyph.alpha = (255 * (0.75f + 0.25f * activeAmount)).toInt().coerceIn(0, 255)
        glyph.draw(canvas)
    }

    // ---- Lifecycle: never animate while off-screen -------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimations()
    }

    override fun onDetachedFromWindow() {
        stopAnimations()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) startAnimations() else stopAnimations()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startAnimations() else stopAnimations()
    }

    private fun startAnimations() {
        if (!isAttachedToWindow || visibility != VISIBLE) return
        if (!Motion.animationsEnabled()) {
            // One representative static frame.
            sweepAngle = -70f
            pulsePhase = 0.4f
            breathe = 0f
            invalidate()
            return
        }
        if (sweepAnimator == null) sweepAnimator = loop(SWEEP_MS, 0f, 360f) { sweepAngle = it }
        if (pulseAnimator == null) pulseAnimator = loop(PULSE_MS, 0f, 1f) { pulsePhase = it }
        if (breatheAnimator == null) {
            breatheAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = BREATHE_MS
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = Motion.ambient
                addUpdateListener {
                    breathe = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    private fun loop(durationMs: Long, from: Float, to: Float, apply: (Float) -> Unit) =
        ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = null // constant angular speed
            addUpdateListener {
                apply(it.animatedValue as Float)
                invalidate()
            }
            start()
        }

    private fun stopAnimations() {
        sweepAnimator?.cancel(); sweepAnimator = null
        pulseAnimator?.cancel(); pulseAnimator = null
        breatheAnimator?.cancel(); breatheAnimator = null
        stateAnimator?.cancel(); stateAnimator = null
    }
}
