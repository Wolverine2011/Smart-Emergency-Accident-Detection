package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.use
import com.marwadi.smartaccidentdetection.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The animated backdrop every screen sits on: a handful of large, soft colour
 * blobs drifting slowly behind the glass panels.
 *
 * Drawn into a bitmap a fraction of the view's size and then upscaled with
 * bilinear filtering. That upscale *is* the blur — it gives genuinely soft
 * gradients for the cost of filling a few thousand pixels per frame, instead of
 * needing a real blur pass (which would mean RenderEffect and API 31+).
 *
 * Animation stops whenever the view is detached or hidden, so a screen in the
 * back stack costs nothing. When the user has animations switched off a single
 * static frame is drawn instead.
 */
class AuroraView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private companion object {
        /** Blobs are rendered at 1/SCALE_DIVISOR of the view size. */
        const val SCALE_DIVISOR = 10
        const val MIN_BUFFER_PX = 24
        /** One full loop of the drift pattern. */
        const val CYCLE_MS = 28_000L
    }

    /** A blob and the Lissajous path its centre travels along. */
    private class Blob(
        val color: Int,
        /** Centre of the orbit, as a fraction of the view's width/height. */
        val originX: Float,
        val originY: Float,
        /** Orbit size, as a fraction of the view's width/height. */
        val travelX: Float,
        val travelY: Float,
        /** Relative speeds on each axis; differing values avoid a circular orbit. */
        val rateX: Float,
        val rateY: Float,
        val phase: Float,
        /** Blob radius, as a fraction of the view's smaller edge. */
        val radius: Float
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blitPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val sourceRect = Rect()
    private val destRect = Rect()

    private var buffer: Bitmap? = null
    private var bufferCanvas: Canvas? = null

    private var blobs: List<Blob> = emptyList()
    private var baseColor: Int = Color.BLACK
    private var emergency = false
    private var intensity = 1f

    /** 0..1 position within the drift cycle. */
    private var progress = 0f
    private var drift: ValueAnimator? = null

    init {
        context.obtainStyledAttributes(attrs, R.styleable.AuroraView).use {
            emergency = it.getInt(R.styleable.AuroraView_auroraPalette, 0) == 1
            intensity = it.getFloat(R.styleable.AuroraView_auroraIntensity, 1f).coerceIn(0f, 1f)
        }
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        rebuildPalette()
    }

    /** Switches between the standard cyan/violet palette and the SOS red one. */
    fun setEmergencyPalette(value: Boolean) {
        if (emergency == value) return
        emergency = value
        rebuildPalette()
        invalidate()
    }

    private fun rebuildPalette() {
        fun color(id: Int) = ContextCompat.getColor(context, id)
        baseColor = color(if (emergency) R.color.sos_background else R.color.bg_base)
        val one: Int
        val two: Int
        val three: Int
        if (emergency) {
            one = color(R.color.sos_aurora_1)
            two = color(R.color.sos_aurora_2)
            three = color(R.color.sos_aurora_3)
        } else {
            one = color(R.color.aurora_1)
            two = color(R.color.aurora_2)
            three = color(R.color.aurora_3)
        }
        // Four overlapping blobs read as one continuous field; three leaves gaps.
        blobs = listOf(
            Blob(one, 0.18f, 0.12f, 0.22f, 0.14f, 1f, 1.6f, 0f, 0.78f),
            Blob(two, 0.86f, 0.30f, 0.18f, 0.20f, 1.4f, 1f, 1.9f, 0.70f),
            Blob(three, 0.30f, 0.82f, 0.26f, 0.16f, 0.8f, 1.3f, 3.4f, 0.66f),
            Blob(two, 0.74f, 0.94f, 0.20f, 0.18f, 1.7f, 0.9f, 5.1f, 0.58f)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        buffer?.recycle()
        if (w <= 0 || h <= 0) {
            buffer = null
            bufferCanvas = null
            return
        }
        val bw = (w / SCALE_DIVISOR).coerceAtLeast(MIN_BUFFER_PX)
        val bh = (h / SCALE_DIVISOR).coerceAtLeast(MIN_BUFFER_PX)
        val created = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        buffer = created
        bufferCanvas = Canvas(created)
        sourceRect.set(0, 0, bw, bh)
        destRect.set(0, 0, w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = buffer
        val target = bufferCanvas
        if (bitmap == null || target == null) {
            canvas.drawColor(baseColor)
            return
        }
        renderBlobs(target, bitmap.width.toFloat(), bitmap.height.toFloat())
        canvas.drawBitmap(bitmap, sourceRect, destRect, blitPaint)
    }

    private fun renderBlobs(target: Canvas, width: Float, height: Float) {
        target.drawColor(baseColor, android.graphics.PorterDuff.Mode.SRC)
        if (width <= 0f || height <= 0f) return
        val shorterEdge = min(width, height)
        val angle = progress * 2f * Math.PI.toFloat()
        for (blob in blobs) {
            val cx = (blob.originX + blob.travelX * cos(angle * blob.rateX + blob.phase)) * width
            val cy = (blob.originY + blob.travelY * sin(angle * blob.rateY + blob.phase)) * height
            val radius = blob.radius * shorterEdge
            if (radius <= 0f) continue
            // Opaque at the centre, fully transparent at the rim, with a soft
            // mid stop so the falloff does not look like a hard circle.
            val core = withAlpha(blob.color, (0.85f * intensity))
            val mid = withAlpha(blob.color, (0.35f * intensity))
            val edge = withAlpha(blob.color, 0f)
            paint.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(core, mid, edge),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            target.drawCircle(cx, cy, radius, paint)
        }
        paint.shader = null
    }

    private fun withAlpha(color: Int, fraction: Float): Int {
        val alpha = (255f * fraction.coerceIn(0f, 1f)).toInt()
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    // ---- Lifecycle: never animate while off-screen -------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startDrift()
    }

    override fun onDetachedFromWindow() {
        stopDrift()
        buffer?.recycle()
        buffer = null
        bufferCanvas = null
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) startDrift() else stopDrift()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startDrift() else stopDrift()
    }

    private fun startDrift() {
        if (drift != null || !isAttachedToWindow || visibility != VISIBLE) return
        if (!Motion.animationsEnabled()) {
            // Honour the accessibility setting: one static frame, mid-cycle.
            progress = 0.25f
            invalidate()
            return
        }
        drift = ValueAnimator.ofFloat(progress, progress + 1f).apply {
            duration = CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = null // constant angular speed; easing would make it lurch
            addUpdateListener {
                progress = (it.animatedValue as Float) % 1f
                invalidate()
            }
            start()
        }
    }

    private fun stopDrift() {
        drift?.cancel()
        drift = null
    }
}
