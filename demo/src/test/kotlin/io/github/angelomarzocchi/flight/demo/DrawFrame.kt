package io.github.angelomarzocchi.flight.demo

import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot

private var drawn = 0

/**
 * Draws the window: Robolectric draws only when asked to, and a capture draws all of it.
 *
 * What a capture leaves behind is tens of megabytes outside the Java heap, let go of only when the
 * collector passes; and the heap is so quiet here that it does not pass. Left alone, a script of a
 * thousand frames took 9 GB, and the CI machine with it: so the collector is called by hand.
 */
internal fun ComposeTestRule.drawFrame() {
    onRoot().captureToImage()
    if (++drawn % FramesPerCollection == 0) System.gc()
}

private const val FramesPerCollection = 20
