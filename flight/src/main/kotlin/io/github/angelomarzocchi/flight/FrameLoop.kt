package io.github.angelomarzocchi.flight

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * What moves something on springs, a step a frame, for as long as [isRestless] says there is something
 * to move, and asleep the rest of the time. The flights of a host, the pages of a navigation and a pane
 * each run on one.
 */
internal class FrameLoop(private val isRestless: () -> Boolean) {
    private val wakeups = Channel<Unit>(Channel.CONFLATED)

    /**
     * A nudge, from what changes during a frame's layout — an anchor laid out for the first time, the
     * navigation moving on. Waiting for the snapshot to say so instead costs a frame: its writes from
     * layout are only announced at the next one.
     */
    fun wake() {
        wakeups.trySend(Unit)
    }

    /**
     * Runs until cancelled. [step] is given the time of the frame, how long since the one before, and
     * the system's animator scale: 0 with animations off, where what moves jumps to its target; 2 with
     * "animator duration scale 2x", where it takes twice as long. [onMoving] is told when it wakes and
     * when it goes back to sleep.
     */
    suspend fun run(onMoving: (Boolean) -> Unit, step: (nowNanos: Long, dtNanos: Long, durationScale: Float) -> Unit): Nothing {
        // How long a frame lasts here, for the first frame after waking, which has no frame before it to
        // measure from: stepped by nothing, what moves would stand still for a frame as it sets off.
        var frameNanos = NominalFrameNanos
        while (true) {
            awaitRestless()
            onMoving(true)
            var last = -1L
            do {
                val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
                withFrameNanos { now ->
                    if (last >= 0L) frameNanos = (now - last).coerceIn(MinFrameNanos, NominalFrameNanos * 4)
                    step(now, if (last < 0L) frameNanos else now - last, scale)
                    last = now
                }
            } while (isRestless())
            onMoving(false)
        }
    }

    suspend fun run(step: (nowNanos: Long, dtNanos: Long, durationScale: Float) -> Unit): Nothing = run({}, step)

    private suspend fun awaitRestless() {
        while (!isRestless()) {
            merge(snapshotFlow { isRestless() }.filter { it }, wakeups.receiveAsFlow()).first()
        }
    }

    private companion object {
        const val NominalFrameNanos = 16_666_667L

        /** A 240 Hz frame, the shortest there is. */
        const val MinFrameNanos = 4_166_667L
    }
}
