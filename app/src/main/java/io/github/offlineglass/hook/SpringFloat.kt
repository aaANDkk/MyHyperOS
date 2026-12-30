package io.github.offlineglass.hook

import android.view.Choreographer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/** Main-thread spring integrator for navigation gestures and visibility transitions. */

internal class SpringFloat(

    initialValue: Float,

    private val stiffness: Float,

    dampingRatio: Float,

    private val threshold: Float,

    private val update: (value: Float, velocity: Float) -> Unit,

) : Choreographer.FrameCallback {

    private val damping = 2f * dampingRatio * sqrt(stiffness)
    private var monotonicReturn = false

    internal fun returnTo(newTarget: Float) {
        monotonicReturn = true
        if (velocity * (newTarget - value) <= 0f) velocity = 0f
        animateTo(newTarget)
    }

    internal fun resumeOscillation() {
        monotonicReturn = false
    }

    private val choreographer = Choreographer.getInstance()

    private var value = initialValue

    private var target = initialValue

    private var lastFrameNanos = 0L

    private var running = false

    internal val isRunning: Boolean get() = running

    var velocity = 0f

        private set

    fun animateTo(newTarget: Float) {

        target = newTarget

        if (!running) {

            running = true

            lastFrameNanos = 0L

            choreographer.postFrameCallback(this)

        }

    }

    fun snapTo(newValue: Float) {

        cancel()

        value = newValue

        target = newValue

        velocity = 0f

        update(value, velocity)

    }

    fun cancel() {

        if (running) choreographer.removeFrameCallback(this)

        running = false

        lastFrameNanos = 0L

    }

    override fun doFrame(frameTimeNanos: Long) {

        if (!running) return

        if (lastFrameNanos == 0L) {

            lastFrameNanos = frameTimeNanos

            update(value, velocity)

            choreographer.postFrameCallback(this)

            return

        }

        val totalDt = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 1f / 20f)

        lastFrameNanos = frameTimeNanos

        val steps = ceil(totalDt / (1f / 120f)).toInt().coerceAtLeast(1)

        val dt = totalDt / steps

        repeat(steps) {

            val distance = target - value
            val acceleration = stiffness * distance -
                (if (monotonicReturn) 2f * sqrt(stiffness) else damping) * velocity
            velocity += acceleration * dt
            val delta = velocity * dt
            if (monotonicReturn && (delta * distance < 0f || abs(delta) >= abs(distance))) {
                if (delta * distance >= 0f) value = target
                velocity = 0f
            } else value += delta

        }

        update(value, velocity)

        if (abs(value - target) <= threshold && abs(velocity) <= threshold * 10f) {

            value = target

            velocity = 0f

            running = false

            lastFrameNanos = 0L

            update(value, velocity)

        } else {

            choreographer.postFrameCallback(this)

        }

    }

}
