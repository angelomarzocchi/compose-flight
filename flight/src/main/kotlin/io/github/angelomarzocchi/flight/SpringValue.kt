package io.github.angelomarzocchi.flight

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

/**
 * Time as animation-core's springs take it: whole milliseconds (`FloatSpringSpec` truncates the nanos),
 * so a 16.67 ms frame stepped as it comes would run a spring 4% slow at 60 Hz and as much again at 120.
 * What is under a millisecond is carried to the next frame instead.
 */
internal class SpringClock {
    private var carryNanos = 0L

    /** Of [dtNanos] and what was left over, the whole milliseconds, in nanos; the rest is kept. */
    fun take(dtNanos: Long): Long {
        val total = carryNanos + dtNanos
        val whole = total / NanosPerMilli * NanosPerMilli
        carryNanos = total - whole
        return whole
    }

    fun reset() {
        carryNanos = 0L
    }

    private companion object {
        const val NanosPerMilli = 1_000_000L
    }
}

/**
 * How much of a page or a pane is there, 0 to 1, on a spring: where it is, how fast it goes, and where
 * it is going. A new [target] is all a change of mind is.
 */
internal class SpringValue(at: Float) {
    private val state = mutableFloatStateOf(at)

    /** Snapshot state: it changes on every frame of motion, so read it in draw. */
    var value: Float
        get() = state.floatValue
        set(value) {
            state.floatValue = value
        }
    var velocity = 0f
    var target = at
        private set

    /** At rest on its target: written only when that changes, so it can be read in composition. */
    var atRest by mutableStateOf(true)
        private set

    private val clock = SpringClock()

    /** Still, where it is going. */
    fun isStill(): Boolean = abs(value - target) < RestDistance && abs(velocity) < RestVelocity

    /** Going to [target], from where it is and at the speed it has. */
    fun aim(target: Float) {
        this.target = target
        noteRest(isStill())
    }

    /** A push of [velocity] a second, that changes nothing about where it is going. */
    fun push(velocity: Float) {
        this.velocity += velocity
        noteRest(false)
    }

    /** A frame of [dtNanos] on [spring]; straight to the target with a [durationScale] of 0. */
    fun step(dtNanos: Long, durationScale: Float, spring: FlightSpring) {
        if (durationScale == 0f) jump() else spring(clock.take((dtNanos / durationScale).toLong()), spring)
        val still = isStill()
        // Exactly there once still: a page left a fraction of a pixel off draws its text blurred.
        if (still && value != target) jump()
        noteRest(still)
    }

    private fun spring(nanos: Long, spring: FlightSpring) {
        if (nanos <= 0L) return
        val from = AnimationVector1D(value)
        val to = AnimationVector1D(target)
        val v = AnimationVector1D(velocity)
        val next = spring.scalar.getValueFromNanos(nanos, from, to, v).value
        velocity = spring.scalar.getVelocityFromNanos(nanos, from, to, v).value
        value = next
    }

    private fun jump() {
        value = target
        velocity = 0f
    }

    private fun noteRest(still: Boolean) {
        if (atRest != still) atRest = still
    }

    companion object {
        /** At rest: a thousandth of a full width is under a pixel on any phone. */
        const val RestDistance = 0.0005f
        private const val RestVelocity = 0.02f
    }
}
