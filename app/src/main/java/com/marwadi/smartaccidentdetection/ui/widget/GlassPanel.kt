package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.content.res.use
import androidx.core.graphics.ColorUtils
import com.marwadi.smartaccidentdetection.R

/**
 * The frosted panel that replaces every `MaterialCardView` in the app.
 *
 * What makes it read as glass rather than a flat card:
 *  - a translucent fill that is slightly brighter at the top than the bottom,
 *    as if lit from above;
 *  - a hairline inner stroke that fades from bright along the top edge to
 *    almost nothing along the bottom, which is what sells the thickness;
 *  - a soft specular highlight tucked under the top edge;
 *  - a one-shot diagonal sheen that sweeps across the first time it appears.
 *
 * Because the fill is translucent, whatever is behind it — normally
 * [AuroraView] — shows through and tints it, so panels pick up the drifting
 * colour for free.
 */
class GlassPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private companion object {
        const val SHEEN_MS = 1100L
        const val SHEEN_WIDTH_FRACTION = 0.35f
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val bounds = RectF()
    private val insetBounds = RectF()
    private val clipPath = Path()

    private var cornerRadius: Float = 28f * resources.displayMetrics.density
    private var strength: Float = 1f
    private var sheenEnabled: Boolean = true
    private var tintColor: Int = Color.TRANSPARENT
    private var emergency: Boolean = false

    private var strokeWidthPx: Float = 1f * resources.displayMetrics.density

    /** -1 means "not running"; otherwise 0..1 across the panel's width. */
    private var sheenProgress = -1f
    private var sheenAnimator: ValueAnimator? = null
    private var sheenPlayed = false

    init {
        context.obtainStyledAttributes(attrs, R.styleable.GlassPanel).use { array ->
            cornerRadius = array.getDimension(
                R.styleable.GlassPanel_glassCornerRadius,
                28f * resources.displayMetrics.density
            )
            strength = array.getFloat(R.styleable.GlassPanel_glassStrength, 1f).coerceIn(0f, 2f)
            sheenEnabled = array.getBoolean(R.styleable.GlassPanel_glassSheen, true)
            tintColor = array.getColor(R.styleable.GlassPanel_glassTint, Color.TRANSPARENT)
            emergency = array.getBoolean(R.styleable.GlassPanel_glassEmergency, false)
        }
        setWillNotDraw(false)
        // Children are clipped to the rounded rect, so images and ripples
        // cannot spill past the corners.
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
            }
        }
    }

    fun setCornerRadiusPx(radius: Float) {
        if (cornerRadius == radius) return
        cornerRadius = radius
        invalidateOutline()
        invalidate()
    }

    /** Replays the specular sweep, e.g. when a panel's content changes meaningfully. */
    fun playSheen() {
        if (!sheenEnabled || !Motion.animationsEnabled()) return
        sheenAnimator?.cancel()
        sheenAnimator = ValueAnimator.ofFloat(-SHEEN_WIDTH_FRACTION, 1f + SHEEN_WIDTH_FRACTION).apply {
            duration = SHEEN_MS
            interpolator = Motion.emphasized
            addUpdateListener {
                sheenProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    sheenProgress = -1f
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bounds.set(0f, 0f, w.toFloat(), h.toFloat())
        val inset = strokeWidthPx / 2f
        insetBounds.set(inset, inset, w - inset, h - inset)
        buildShaders(w.toFloat(), h.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(bounds, cornerRadius, cornerRadius, Path.Direction.CW)
    }

    private fun buildShaders(width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return

        val fillTop: Int
        val fillBottom: Int
        val strokeTop: Int
        val strokeBottom: Int
        if (emergency) {
            // Fixed red-tinted glass for the SOS screen, independent of day/night.
            fillTop = scaleAlpha(color(R.color.sos_glass_fill), strength * 1.25f)
            fillBottom = scaleAlpha(color(R.color.sos_glass_fill), strength * 0.7f)
            strokeTop = color(R.color.sos_glass_stroke)
            strokeBottom = scaleAlpha(color(R.color.sos_glass_stroke), 0.25f)
        } else {
            fillTop = scaleAlpha(color(R.color.glass_fill_strong), strength)
            fillBottom = scaleAlpha(color(R.color.glass_fill), strength * 0.8f)
            strokeTop = color(R.color.glass_stroke_top)
            strokeBottom = color(R.color.glass_stroke_bottom)
        }

        val blendedTop = if (tintColor == Color.TRANSPARENT) fillTop else blend(fillTop, tintColor)
        val blendedBottom = if (tintColor == Color.TRANSPARENT) fillBottom else blend(fillBottom, tintColor)

        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, height,
            intArrayOf(blendedTop, blendedBottom),
            null,
            Shader.TileMode.CLAMP
        )

        // Bright at the top, gone by a third of the way down, faintly back at
        // the very bottom so the panel reads as a solid slab rather than a cutout.
        strokePaint.shader = LinearGradient(
            0f, 0f, 0f, height,
            intArrayOf(strokeTop, strokeBottom, scaleAlpha(strokeTop, 0.35f)),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        strokePaint.strokeWidth = strokeWidthPx

        val sheenColor = color(R.color.glass_sheen)
        highlightPaint.shader = LinearGradient(
            0f, 0f, 0f, height * 0.4f,
            intArrayOf(scaleAlpha(sheenColor, 0.55f), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (bounds.isEmpty) {
            super.onDraw(canvas)
            return
        }
        // Fill and highlight go behind the children.
        canvas.drawRoundRect(bounds, cornerRadius, cornerRadius, fillPaint)
        canvas.drawRoundRect(bounds, cornerRadius, cornerRadius, highlightPaint)
        super.onDraw(canvas)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // Stroke and sheen go over the children so the edge stays crisp.
        if (sheenProgress >= 0f) drawSheen(canvas)
        canvas.drawRoundRect(insetBounds, cornerRadius, cornerRadius, strokePaint)
    }

    private fun drawSheen(canvas: Canvas) {
        val width = bounds.width()
        if (width <= 0f) return
        val centre = sheenProgress * width
        val half = SHEEN_WIDTH_FRACTION * width / 2f
        sheenPaint.shader = LinearGradient(
            centre - half, 0f, centre + half, bounds.height(),
            intArrayOf(Color.TRANSPARENT, color(R.color.glass_sheen), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        val saved = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(bounds, sheenPaint)
        canvas.restoreToCount(saved)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (sheenEnabled && !sheenPlayed) {
            sheenPlayed = true
            // Let the entrance stagger land first, then sweep.
            postDelayed({ if (isAttachedToWindow) playSheen() }, 420L)
        }
    }

    override fun onDetachedFromWindow() {
        sheenAnimator?.cancel()
        sheenAnimator = null
        sheenProgress = -1f
        super.onDetachedFromWindow()
    }

    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private fun scaleAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).toInt().coerceIn(0, 255)
        return ColorUtils.setAlphaComponent(color, alpha)
    }

    /** Lays [tint] over [base] at a low weight so the panel keeps its translucency. */
    private fun blend(base: Int, tint: Int): Int {
        val mixed = ColorUtils.blendARGB(base, ColorUtils.setAlphaComponent(tint, Color.alpha(base)), 0.55f)
        return ColorUtils.setAlphaComponent(mixed, Color.alpha(base))
    }
}
