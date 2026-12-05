package com.marwadi.smartaccidentdetection.ui.widget

import android.animation.ValueAnimator
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator

/**
 * Shared motion vocabulary. Everything the UI animates goes through here so the
 * timing and easing stay consistent across screens.
 *
 * Every entry point is a no-op when the user has turned animations off in
 * developer options or accessibility settings, matching the existing
 * [ValueAnimator.areAnimatorsEnabled] checks already used by the dashboard.
 */
object Motion {

    /** Fast out, long settle. The default for entrances and state changes. */
    val standard: Interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** Overshoots slightly past the target, then settles. For press release. */
    val spring: Interpolator = PathInterpolator(0.16f, 1.18f, 0.3f, 1f)

    /** Slow start, decisive finish. For things that travel a long way. */
    val emphasized: Interpolator = PathInterpolator(0.35f, 0f, 0.1f, 1f)

    /** Symmetrical. For looping ambient motion. */
    val ambient: Interpolator = PathInterpolator(0.4f, 0f, 0.6f, 1f)

    const val PRESS_IN_MS = 90L
    const val PRESS_OUT_MS = 280L
    const val ENTER_MS = 520L
    const val STAGGER_MS = 55L

    fun animationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()
}

/**
 * iOS-style press feedback: the view shrinks under the finger and springs back
 * on release.
 *
 * The touch listener always returns false, so the view's own [View.onTouchEvent]
 * still drives clicks, long-presses and ripples.
 */
@Suppress("ClickableViewAccessibility")
fun View.springPress(pressedScale: Float = 0.96f) {
    if (!Motion.animationsEnabled()) return
    setOnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> view.animate()
                .scaleX(pressedScale).scaleY(pressedScale)
                .setDuration(Motion.PRESS_IN_MS)
                .setInterpolator(Motion.standard)
                .start()

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> view.animate()
                .scaleX(1f).scaleY(1f)
                .setDuration(Motion.PRESS_OUT_MS)
                .setInterpolator(Motion.spring)
                .start()
        }
        false
    }
}

/** Applies [springPress] to every direct child that can be clicked. */
fun ViewGroup.springPressChildren() {
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child.isClickable) child.springPress()
        if (child is ViewGroup) child.springPressChildren()
    }
}

/**
 * Choreographed entrance: children rise, fade and scale into place one after
 * another. Called once per screen from `onViewCreated`.
 *
 * Children already hidden are skipped so an empty-state view does not animate
 * itself into visibility.
 */
fun ViewGroup.staggerIn(
    initialDelayMs: Long = 40L,
    stepMs: Long = Motion.STAGGER_MS,
    riseDp: Float = 28f
) {
    if (!Motion.animationsEnabled()) return
    val rise = riseDp * resources.displayMetrics.density
    var shown = 0
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child.visibility != View.VISIBLE) continue
        child.alpha = 0f
        child.translationY = rise
        child.scaleX = 0.97f
        child.scaleY = 0.97f
        child.animate()
            .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(Motion.ENTER_MS)
            .setStartDelay(initialDelayMs + shown * stepMs)
            .setInterpolator(Motion.standard)
            .start()
        shown++
    }
}

/**
 * Rolls a displayed number from its current value to a new one.
 * Returns the animator so callers can cancel it when the view goes away.
 */
fun animateValue(
    from: Float,
    to: Float,
    durationMs: Long = 700L,
    interpolator: Interpolator = Motion.standard,
    onUpdate: (Float) -> Unit
): ValueAnimator? {
    if (!Motion.animationsEnabled() || from == to) {
        onUpdate(to)
        return null
    }
    return ValueAnimator.ofFloat(from, to).apply {
        duration = durationMs
        this.interpolator = interpolator
        addUpdateListener { onUpdate(it.animatedValue as Float) }
        start()
    }
}

/** A single light tap, used for countdown ticks and segment selection. */
fun View.tickHaptic() {
    val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
    } else {
        HapticFeedbackConstants.VIRTUAL_KEY
    }
    // Respects the user's system haptics setting; failures are not worth surfacing.
    runCatching { performHapticFeedback(constant) }
}
