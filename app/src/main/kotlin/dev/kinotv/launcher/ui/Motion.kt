package dev.kinotv.launcher.ui

import android.animation.ValueAnimator
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator

object Motion {
    const val FOCUS_MS = 140L
    const val BLUR_MS = 110L
    const val PRESS_DOWN_MS = 70L
    const val PRESS_UP_MS = 100L
    const val PRESS_SCALE = 0.97f
    const val HERO_SETTLE_MS = 300L
    const val HERO_FADE_MS = 200L
    const val DOCK_GRID_MS = 240L
    const val PANEL_IN_MS = 190L
    const val PANEL_OUT_MS = 140L

    val focusInterpolator: Interpolator = PathInterpolator(0.20f, 0.80f, 0.20f, 1.0f)
    val blurInterpolator: Interpolator = PathInterpolator(0.40f, 0.0f, 0.60f, 1.0f)
    val dockGridInterpolator: Interpolator = PathInterpolator(0.22f, 0.80f, 0.24f, 1.0f)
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
