package dev.kinotv.launcher.ui

import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Analytic solution for a damped oscillator. Time is in seconds, velocity in units/s. */
internal class SpringValue(initial: Float) {
    var position = initial
        private set
    var velocity = 0f
        private set
    var target = initial
        private set
    private var frequency = 32f
    private var damping = .82f

    fun retarget(goal: Float, omega: Float, ratio: Float) {
        target = goal
        frequency = omega
        damping = ratio
    }

    fun reset(value: Float) {
        position = value
        target = value
        velocity = 0f
    }

    fun impulse(speed: Float) {
        velocity = speed
    }

    fun advance(seconds: Float): Boolean {
        if (seconds <= 0f) return position != target || velocity != 0f
        val dt = seconds.coerceAtMost(.25f)
        val delta = position - target
        val rate = frequency * damping
        val decay = exp(-rate * dt)
        val b = velocity + rate * delta
        val c: Float
        val s: Float
        if (damping == 1f) {
            c = 1f
            s = dt
        } else {
            val wd = frequency * sqrt(1f - damping * damping)
            c = cos(wd * dt)
            s = sin(wd * dt) / wd
        }
        position = target + decay * (delta * c + b * s)
        velocity = decay * (velocity * c - (frequency * frequency * delta + rate * velocity) * s)
        if (abs(position - target) < .00025f && abs(velocity) < .01f) {
            reset(target)
            return false
        }
        return true
    }
}

/** Android's animation clock applies the system scale once. Retargeting keeps velocity. */
internal class SpringFrames(
    private val finish: () -> Unit,
    private val update: (Float) -> Boolean
) {
    private var lastTime = 0L
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 500L
        interpolator = LinearInterpolator()
        addUpdateListener { animator ->
            val time = animator.currentPlayTime
            val elapsed = (time - lastTime).coerceAtLeast(0L)
            lastTime = time
            val active = update(elapsed * .001f)
            if (!active) animator.cancel()
            else if (animator.animatedFraction >= 1f) finish()
        }
    }

    fun start(scale: Float) {
        if (scale <= 0f || clock.isStarted) return
        lastTime = 0L
        clock.start()
    }

    fun stop() {
        clock.cancel()
        lastTime = 0L
    }
}
