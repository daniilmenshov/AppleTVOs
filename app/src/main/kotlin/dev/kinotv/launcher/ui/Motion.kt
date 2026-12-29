package dev.kinotv.launcher.ui

import android.animation.ValueAnimator
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator

object Motion {
    const val FOCUS_MS = 260L
    const val BLUR_MS = 210L
    const val PRESS_DOWN_MS = 70L
    const val PRESS_UP_MS = 100L
    const val PRESS_SCALE = 0.965f
    const val HERO_SETTLE_MS = 300L
    const val HERO_FADE_MS = 320L
    const val DOCK_GRID_MS = 440L
    const val PANEL_IN_MS = 280L
    const val PANEL_OUT_MS = 220L
    const val CONTROL_OPEN_MS = 360L
    const val CONTROL_CLOSE_MS = 270L
    const val CONTROL_ROW_STAGGER_MS = 20L
    const val CONTROL_REVEAL_MIN_SCALE = 0.94f
    const val LAUNCH_EXPAND_MS = 260L
    const val LAUNCH_DISPATCH_FRACTION = 0f
    const val WIGGLE_PERIOD_MS = 480L
    const val WIGGLE_PHASE_STEP_MS = 47L
    const val WIGGLE_AMPLITUDE_DEG = 0.55f
    const val REORDER_GRAB_SCALE_BOOST = 1.065f
    const val REORDER_SLIDE_MS = 260L
    const val LABEL_FADE_MS = 190L

    // Velvety tvOS 26 damped spring curves
    const val TILE_FOCUS_IN_OMEGA = 16.5f
    const val TILE_FOCUS_IN_DAMPING = 0.86f
    const val TILE_FOCUS_OUT_OMEGA = 19.5f
    const val TILE_FOCUS_OUT_DAMPING = 0.94f
    const val TILE_TILT_OMEGA = 16f
    const val TILE_TILT_DAMPING = 0.86f
    const val DOCK_SCROLL_OMEGA = 13.5f
    const val DOCK_SCROLL_DAMPING = 0.94f
    const val LIBRARY_SCROLL_OMEGA = 13.5f
    const val LIBRARY_SCROLL_DAMPING = 0.95f

    val focusInterpolator: Interpolator = PathInterpolator(0.20f, 0.80f, 0.20f, 1.0f)
    val blurInterpolator: Interpolator = PathInterpolator(0.40f, 0.0f, 0.60f, 1.0f)
    val dockGridInterpolator: Interpolator = PathInterpolator(0.22f, 0.80f, 0.24f, 1.0f)
    val launchExpandInterpolator: Interpolator = PathInterpolator(0.22f, 0.92f, 0.24f, 1.0f)
    val reorderSlideInterpolator: Interpolator = PathInterpolator(0.22f, 0.84f, 0.24f, 1.0f)
    val controlOpenInterpolator: Interpolator = PathInterpolator(0.20f, 0.88f, 0.22f, 1.0f)
    val controlCloseInterpolator: Interpolator = PathInterpolator(0.40f, 0.0f, 0.65f, 1.0f)
    val linearInterpolator: Interpolator = LinearInterpolator()

    fun effectiveDuration(
        baseMs: Long,
        reduceMotion: Boolean,
        systemAnimatorScale: Float
    ): Long {
        if (reduceMotion || systemAnimatorScale <= 0f) return 0L
        return baseMs
    }

    /**
     * Runs an animation or snaps immediately without allocating a ValueAnimator when duration == 0 (T21).
     */
    fun animateOrSnap(
        from: Float,
        to: Float,
        baseMs: Long,
        interpolator: Interpolator,
        reduceMotion: Boolean,
        systemAnimatorScale: Float,
        onUpdate: (Float) -> Unit,
        onEnd: (() -> Unit)? = null
    ): ValueAnimator? {
        val duration = effectiveDuration(baseMs, reduceMotion, systemAnimatorScale)
        if (duration <= 0L) {
            onUpdate(to)
            onEnd?.invoke()
            return null
        }
        return ValueAnimator.ofFloat(from, to).apply {
            this.duration = duration
            this.interpolator = interpolator
            addUpdateListener { anim ->
                onUpdate(anim.animatedValue as Float)
            }
            if (onEnd != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        canceled = true
                    }

                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (!canceled) onEnd()
                    }
                })
            }
            start()
        }
    }
}
