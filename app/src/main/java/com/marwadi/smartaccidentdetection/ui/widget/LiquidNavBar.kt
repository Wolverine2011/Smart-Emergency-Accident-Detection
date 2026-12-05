package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.marwadi.smartaccidentdetection.R
import kotlin.math.abs
import kotlin.math.sin

/**
 * Bottom navigation with a liquid pill that springs between tabs.
 *
 * Built as a real [LinearLayout] holding one focusable child per destination
 * rather than a single canvas-drawn view, so each tab is a genuine touch target
 * with its own TalkBack node and 48dp minimum height. Only the pill behind the
 * tabs is hand-drawn.
 *
 * The pill squashes and stretches as it travels — widening and thinning at the
 * midpoint of the journey, then settling — which is what makes the movement
 * read as liquid rather than as a sliding rectangle.
 *
 * Keeps the same selection contract as the `BottomNavigationView` it replaces:
 * callers supply the existing `R.id.nav_*` ids and get them back unchanged.
 */
class LiquidNavBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private companion object {
        const val TRAVEL_MS = 480L
        const val STRETCH_STRENGTH = 0.22f
    }

    /** One navigation destination. [id] is passed straight back to the listener. */
    data class Item(val id: Int, val iconRes: Int, val label: String)

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val pillBounds = RectF()
    private val density = resources.displayMetrics.density

    private var items: List<Item> = emptyList()
    private var selectedIndex = 0
    private var listener: ((Int) -> Unit)? = null

    /** Animated tab index; fractional while the pill is in flight. */
    private var pillPosition = 0f
    /** 0..1 progress of the current journey, used for the squash/stretch. */
    private var travelProgress = 1f
    private var travelDistance = 0f
    private var pillAnimator: ValueAnimator? = null

    init {
        orientation = HORIZONTAL
        isBaselineAligned = false
        setWillNotDraw(false)
        pillStrokePaint.strokeWidth = 1f * density
    }

    fun setItems(newItems: List<Item>) {
        items = newItems
        removeAllViews()
        newItems.forEachIndexed { index, item ->
            addView(createTab(item, index))
        }
        selectedIndex = selectedIndex.coerceIn(0, (newItems.size - 1).coerceAtLeast(0))
        pillPosition = selectedIndex.toFloat()
        applyTabStyles(animate = false)
    }

    fun setOnItemSelectedListener(callback: (Int) -> Unit) {
        listener = callback
    }

    /** The id of the current destination, or 0 before items are set. */
    val selectedItemId: Int
        get() = items.getOrNull(selectedIndex)?.id ?: 0

    /**
     * Moves the selection without invoking the listener. Use when restoring
     * state, so re-selecting does not reload the fragment.
     */
    fun setSelectedItemIdSilently(id: Int) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0 || index == selectedIndex) return
        select(index, notify = false)
    }

    private fun createTab(item: Item, index: Int): View {
        val tab = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumHeight = (56f * density).toInt()
            setPadding(0, (8f * density).toInt(), 0, (8f * density).toInt())
            contentDescription = item.label
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { select(index, notify = true) }
        }
        tab.addView(
            ImageView(context).apply {
                setImageResource(item.iconRes)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LayoutParams((24f * density).toInt(), (24f * density).toInt())
            }
        )
        tab.addView(
            TextView(context).apply {
                text = item.label
                textSize = 11f
                includeFontPadding = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4f * density).toInt() }
            }
        )
        return tab
    }

    private fun select(index: Int, notify: Boolean) {
        if (index !in items.indices) return
        val changed = index != selectedIndex
        val from = pillPosition
        selectedIndex = index
        applyTabStyles(animate = true)
        if (changed) {
            movePill(from, index.toFloat())
            getChildAt(index)?.tickHaptic()
        }
        if (notify) listener?.invoke(items[index].id)
    }

    private fun movePill(from: Float, to: Float) {
        pillAnimator?.cancel()
        travelDistance = abs(to - from)
        if (!Motion.animationsEnabled()) {
            pillPosition = to
            travelProgress = 1f
            invalidate()
            return
        }
        pillAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TRAVEL_MS
            interpolator = Motion.spring
            addUpdateListener {
                val fraction = it.animatedValue as Float
                travelProgress = fraction
                pillPosition = from + (to - from) * fraction
                invalidate()
            }
            start()
        }
    }

    private fun applyTabStyles(animate: Boolean) {
        val activeColor = ContextCompat.getColor(context, R.color.accent)
        val inactiveColor = ContextCompat.getColor(context, R.color.text_tertiary)
        for (index in 0 until childCount) {
            val tab = getChildAt(index) as? LinearLayout ?: continue
            val icon = tab.getChildAt(0) as? ImageView
            val label = tab.getChildAt(1) as? TextView
            val active = index == selectedIndex
            icon?.setColorFilter(if (active) activeColor else inactiveColor)
            label?.setTextColor(if (active) activeColor else inactiveColor)
            label?.alpha = if (active) 1f else 0.75f
            tab.isSelected = active

            val targetScale = if (active) 1.12f else 1f
            if (animate && Motion.animationsEnabled() && icon != null) {
                icon.animate()
                    .scaleX(targetScale).scaleY(targetScale)
                    .setDuration(Motion.PRESS_OUT_MS)
                    .setInterpolator(Motion.spring)
                    .start()
            } else {
                icon?.scaleX = targetScale
                icon?.scaleY = targetScale
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (items.isEmpty() || childCount == 0 || width == 0) return

        val tabWidth = width.toFloat() / items.size
        val centreX = tabWidth * (pillPosition + 0.5f)
        val centreY = height / 2f

        // Peaks at the midpoint of travel and returns to zero on arrival; scaled
        // by how far the pill had to go, so neighbouring hops barely deform.
        val stretch = sin(travelProgress * Math.PI.toFloat()) *
            STRETCH_STRENGTH * travelDistance.coerceAtMost(2f)

        val halfWidth = tabWidth * 0.40f * (1f + stretch)
        val halfHeight = height * 0.38f * (1f - stretch * 0.45f)
        pillBounds.set(
            centreX - halfWidth, centreY - halfHeight,
            centreX + halfWidth, centreY + halfHeight
        )
        val radius = pillBounds.height() / 2f

        val accent = ContextCompat.getColor(context, R.color.accent)
        pillPaint.color = ColorUtils.setAlphaComponent(accent, 38)
        canvas.drawRoundRect(pillBounds, radius, radius, pillPaint)
        pillStrokePaint.color = ColorUtils.setAlphaComponent(accent, 90)
        canvas.drawRoundRect(pillBounds, radius, radius, pillStrokePaint)
    }

    override fun onDetachedFromWindow() {
        pillAnimator?.cancel()
        pillAnimator = null
        super.onDetachedFromWindow()
    }
}
