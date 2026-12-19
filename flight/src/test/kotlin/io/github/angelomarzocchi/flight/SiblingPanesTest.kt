package io.github.angelomarzocchi.flight

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.entryProvider
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Two panes over the same page, the second composed after the first and so drawn over it, and a pane
 * inside the first: a ball with an end on the page, one on the inner pane and one on the second pane.
 * The inner pane is more panes up than the second, but under it: the ball goes where it is seen, and
 * back is the second pane's, though the inner one, composed when the first opened, registered last.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class SiblingPanesTest {

    @get:Rule
    val rule = createComposeRule()

    private data object Home

    private val host = FlightHostState()
    private val outer = FlightPaneState()
    private val inner = FlightPaneState()
    private val over = FlightPaneState()
    private val ball = FlightPaint { size, _, _, _ -> drawRect(Color.Red, size = size) }
    private val still = PageMotion { _, _, _ -> }
    private val gesture = DirectNavigationEventInput()

    /** Where the ball rests, in the host's pixels (mdpi: 1dp = 1px). */
    private val onPage = Rect(Offset(20f, 700f), Size(40f, 40f))
    private val onInner = Rect(Offset(100f, 100f), Size(200f, 200f))
    private val onOver = Rect(Offset(50f, 400f), Size(120f, 120f))

    @Composable
    private fun Ball(size: Dp, x: Dp, y: Dp) {
        val anchor = rememberFlightAnchor(Key, ball)
        Box(Modifier.offset(x, y).size(size).flightAnchor(anchor).flightHole(anchor).background(Color.Red))
    }

    private fun start() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val stack = remember { mutableStateListOf<Any>(Home) }
            val owner = LocalNavigationEventDispatcherOwner.current
            DisposableEffect(owner) {
                val dispatcher = owner?.navigationEventDispatcher
                dispatcher?.addInput(gesture)
                onDispose { dispatcher?.removeInput(gesture) }
            }
            FlightHost(state = host, modifier = Modifier.fillMaxSize()) {
                FlightNavDisplay(
                    backStack = stack,
                    onBack = {},
                    entryProvider = entryProvider {
                        entry<Home> {
                            Box(Modifier.fillMaxSize()) {
                                Ball(40.dp, 20.dp, 700.dp)
                                FlightPane(outer, Modifier.fillMaxSize(), motion = still) {
                                    Box(Modifier.fillMaxSize()) {
                                        FlightPane(inner, Modifier.fillMaxSize(), motion = still) {
                                            Box(Modifier.fillMaxSize()) { Ball(200.dp, 100.dp, 100.dp) }
                                        }
                                    }
                                }
                                FlightPane(over, Modifier.fillMaxSize(), motion = still) {
                                    Box(Modifier.fillMaxSize()) { Ball(120.dp, 50.dp, 400.dp) }
                                }
                            }
                        }
                    },
                )
            }
        }
        frames(5)
    }

    private fun frames(n: Int) = repeat(n) { rule.mainClock.advanceTimeByFrame() }

    private fun now(action: () -> Unit) {
        rule.runOnUiThread(action)
        rule.waitForIdle()
    }

    private fun settle(limit: Int = 300) {
        var left = limit
        while (left-- > 0) {
            rule.mainClock.advanceTimeByFrame()
            val still = rule.runOnIdle { !host.isFlying && !outer.isRestless() && !inner.isRestless() && !over.isRestless() }
            if (still) {
                frames(2)
                return
            }
        }
        error("still moving after $limit frames")
    }

    private fun assertNear(expected: Rect, actual: Rect?, tolerance: Float = 1f) {
        assertNotNull(actual)
        actual!!
        assertEquals(expected.left, actual.left, tolerance)
        assertEquals(expected.top, actual.top, tolerance)
        assertEquals(expected.width, actual.width, tolerance)
        assertEquals(expected.height, actual.height, tolerance)
    }

    private fun openInner() {
        start()
        now { outer.open() }
        settle()
        now { inner.open() }
        settle()
        rule.runOnIdle {
            assertSame("the inner pane draws it", inner, host.drawnBy(Key))
            assertNear(onInner, host.drawnBounds(Key))
        }
    }

    @Test
    fun aPaneComposedLaterIsOverAPaneInsideTheOneBefore() {
        openInner()

        now { over.open() }
        settle()
        rule.runOnIdle {
            assertSame("the pane drawn over draws it", over, host.drawnBy(Key))
            assertNear(onOver, host.drawnBounds(Key))
        }

        now { over.close() }
        settle()
        rule.runOnIdle {
            assertSame("back on the inner pane", inner, host.drawnBy(Key))
            assertNear(onInner, host.drawnBounds(Key))
        }
    }

    @Test
    fun theTopPaneInAHandHangsTheBallBetweenItAndTheInnerPane() {
        openInner()
        now { over.open() }
        settle()

        now { over.hold() }
        now { over.dragTo(0.5f) }
        frames(40)
        rule.runOnIdle {
            assertTrue("in the air under the finger", host.isInAir(Key))
            assertNear(lerp(onInner, onOver, 0.5f), host.drawnBounds(Key), tolerance = 2f)
        }

        now { over.release(open = false, velocity = -2f) }
        settle()
        rule.runOnIdle {
            assertSame(inner, host.drawnBy(Key))
            assertNear(onInner, host.drawnBounds(Key))
        }
    }

    @Test
    fun backClosesThePaneDrawnOverNotTheOneRegisteredLast() {
        openInner()
        now { over.open() }
        settle()

        now { gesture.backStarted(gestureAt(0f)) }
        now { gesture.backProgressed(gestureAt(0.3f)) }
        frames(10)
        rule.runOnIdle {
            assertTrue("the pane on top follows the gesture", over.isHeld)
            assertFalse("the one under it does not", inner.isHeld)
        }
        now { gesture.backCompleted() }
        settle()
        rule.runOnIdle {
            assertFalse(over.isOpen)
            assertTrue("the inner pane stays", inner.isOpen)
            assertSame(inner, host.drawnBy(Key))
        }

        // Then back is the inner pane's again.
        now { gesture.backStarted(gestureAt(0f)) }
        now { gesture.backProgressed(gestureAt(0.3f)) }
        frames(5)
        now { gesture.backCompleted() }
        settle()
        rule.runOnIdle {
            assertFalse(inner.isOpen)
            assertTrue(outer.isOpen)
        }
    }

    private fun gestureAt(progress: Float) = NavigationEvent(
        swipeEdge = NavigationEvent.EDGE_LEFT,
        progress = progress,
        touchX = progress * 400f,
        touchY = 400f,
    )

    private companion object {
        const val Key = "ball"
    }
}
