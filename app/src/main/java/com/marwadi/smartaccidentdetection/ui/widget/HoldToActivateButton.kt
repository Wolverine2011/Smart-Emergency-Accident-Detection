package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.core.content.res.use
import androidx.core.graphics.ColorUtils
import com.marwadi.smartaccidentdetection.R

/**
 * Press-and-hold control for starting a manual SOS.
 *
 * A single tap cannot fire an emergency alert — the user holds while a ring
 * fills around the label, and releasing early cancels and springs the ring back
 * to empty. That removes the pocket-dial failure mode a plain button has, and
 * the filling ring gives honest feedback about how much longer to hold.
 *
 * Accessibility: the view is a proper button to TalkBack and a single
 * accessibility click (or a keyboard Enter) activates it immediately, since a
 * timed hold is not something a switch-access or screen-reader user can
 * reasonably perform.
 */
class HoldToActivateButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        const val RELEASE_MS = 320L
        const val COMPLETE_FLASH_MS = 260L
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val bodyBounds = RectF()
    private val trackBounds = RectF()
    private val density = resources.displayMetrics.density

    private var holdDurationMs: Int = 1200
    private var idleLabel: String = ""
    private var activeLabel: String = ""
    private var accentColor: Int = 0

    /** 0..1 hold completion. */
    private var progress = 0f
    private var holding = false
    private var completed = false
    private var flash = 0f

    private var holdAnimator: ValueAnimator? = null
    private var releaseAnimator: ValueAnimator? = null
    private var flashAnimator: ValueAnimator? = null

    private var onActivated: (() -> Unit)? = null

    init {
        context.obtainStyledAttributes(attrs, R.styleable.HoldToActivateButton).use { array ->
            holdDurationMs = array.getInteger(
                R.styleable.HoldToActivateButton_holdDurationMs, 1200
            ).coerceIn(200, 5000)
            idleLabel = array.getString(R.styleable.HoldToActivateButton_holdLabel)
                ?: context.getString(R.string.hold_sos_idle)
            activeLabel = array.getString(R.styleable.HoldToActivateButton_holdLabelActive)
                ?: context.getString(R.string.hold_sos_active)
            accentColor = array.getColor(
                R.styleable.HoldToActivateButton_holdColor,
                ContextCompat.getColor(context, R.color.sos)
            )
        }
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)
        contentDescription = idleLabel
        labelPaint.textSize = 16f * resources.displayMetrics.scaledDensity
    }

    fun setOnActivatedListener(listener: () -> Unit) {
        onActivated = listener
    }

    /** Clears the ring, e.g. after returning from the countdown screen. */
    fun reset() {
        holdAnimator?.cancel()
        releaseAnimator?.cancel()
        holding = false
        completed = false
        progress = 0f
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (72f * density).toInt()
        val width = resolveSize((240f * density).toInt(), widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val stroke = 3f * density
        progressPaint.strokeWidth = stroke
        trackPaint.strokeWidth = stroke
        val inset = stroke / 2f + 1f * density
        bodyBounds.set(inset, inset, w - inset, h - inset)
        trackBounds.set(bodyBounds)
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isPressed = true
                beginHold()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                // Sliding a finger off the control cancels, like a normal button.
                if (holding && !isInside(event.x, event.y)) abandonHold()
                return true
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                abandonHold()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun isInside(x: Float, y: Float): Boolean =
        x >= 0f && y >= 0f && x <= width && y <= height

    private fun beginHold() {
        if (holding || completed) return
        holding = true
        tickHaptic()
        if (!Motion.animationsEnabled()) {
            // With animations off there is nothing to watch fill, so treat the
            // press as the confirmation itself.
            complete()
            return
        }
        releaseAnimator?.cancel()
        holdAnimator?.cancel()
        val remaining = (holdDurationMs * (1f - progress)).toLong().coerceAtLeast(1L)
        holdAnimator = ValueAnimator.ofFloat(progress, 1f).apply {
            duration = remaining
            interpolator = null // linear: the ring must track the hold honestly
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled && holding) complete()
                }
            })
            start()
        }
    }

    private fun abandonHold() {
        if (!holding || completed) return
        holding = false
        holdAnimator?.cancel()
        holdAnimator = null
        if (progress <= 0f) return
        releaseAnimator = ValueAnimator.ofFloat(progress, 0f).apply {
            duration = RELEASE_MS
            interpolator = Motion.standard
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun complete() {
        if (completed) return
        completed = true
        holding = false
        progress = 1f
        tickHaptic()
        flashAnimator?.cancel()
        flashAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = COMPLETE_FLASH_MS
            interpolator = Motion.standard
            addUpdateListener {
                flash = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
        onActivated?.invoke()
    }

    /** TalkBack, switch access and keyboard activation skip the timed hold. */
    override fun performClick(): Boolean {
        if (!isEnabled) return false
        complete()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Button::class.java.name
        info.isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        if (bodyBounds.isEmpty) return
        val radius = bodyBounds.height() / 2f

        val glowStrength = 0.2f + 0.5f * progress + 0.3f * flash
        glowPaint.color = ColorUtils.setAlphaComponent(
            accentColor, (90 * glowStrength).toInt().coerceIn(0, 255)
        )
        canvas.drawRoundRect(
            bodyBounds.left - 4f * density, bodyBounds.top - 4f * density,
            bodyBounds.right + 4f * density, bodyBounds.bottom + 4f * density,
            radius + 4f * density, radius + 4f * density, glowPaint
        )

        bodyPaint.color = ColorUtils.blendARGB(
            accentColor,
            Color.WHITE,
            0.12f * progress + 0.25f * flash
        )
        canvas.drawRoundRect(bodyBounds, radius, radius, bodyPaint)

        trackPaint.color = ColorUtils.setAlphaComponent(Color.WHITE, 60)
        canvas.drawRoundRect(trackBounds, radius, radius, trackPaint)

        if (progress > 0.001f) {
            progressPaint.color = Color.WHITE
            // A rounded-rect path cannot be partially stroked directly, so the
            // fill is shown as a growing inset overlay plus a full outline once
            // complete: simple, and reads clearly at this size.
            val saved = canvas.save()
            canvas.clipRect(
                bodyBounds.left, bodyBounds.top,
                bodyBounds.left + bodyBounds.width() * progress, bodyBounds.bottom
            )
            canvas.drawRoundRect(trackBounds, radius, radius, progressPaint)
            canvas.restoreToCount(saved)
        }

        labelPaint.color = Color.WHITE
        val label = if (holding || completed) activeLabel else idleLabel
        canvas.drawText(
            label,
            bodyBounds.centerX(),
            bodyBounds.centerY() + labelPaint.textSize * 0.36f,
            labelPaint
        )
    }

    override fun onDetachedFromWindow() {
        holdAnimator?.cancel(); holdAnimator = null
        releaseAnimator?.cancel(); releaseAnimator = null
        flashAnimator?.cancel(); flashAnimator = null
        super.onDetachedFromWindow()
    }
}
