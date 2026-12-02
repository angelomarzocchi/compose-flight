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
 * A pane that slides in from the right over the one page of a [FlightNavDisplay], and a ball with one
 * end on the page and one on the pane. The clock is driven by hand, one frame at a time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class FlightPaneTest {

    @get:Rule
    val rule = createComposeRule()

    private data object Home

    private val host = FlightHostState()
    private var pane = FlightPaneState()
    private val gesture = DirectNavigationEventInput()
    private val ball = FlightPaint { size, _, _, _ -> drawRect(Color.Red, size = size) }
    private val slide = PageMotion { presence, _, _ -> translationX = size.width * (1f - presence.coerceIn(0f, 1f)) }

    /** Where the ball rests on the page and on the pane, in the host's pixels (mdpi: 1dp = 1px). */
    private val onPage = Rect(Offset(20f, 700f), Size(40f, 40f))
    private val onPane = Rect(Offset(100f, 100f), Size(200f, 200f))

    private var pageEnd: FlightAnchor? = null
    private var paneComposed = false
    private var mayLeave = true

    @Composable
    private fun Ball(size: Dp, x: Dp, y: Dp, onAnchor: (FlightAnchor?) -> Unit = {}) {
        val anchor = rememberFlightAnchor(BallKey, ball)
        onAnchor(anchor)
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
                                Ball(40.dp, 20.dp, 700.dp) {
                                    pageEnd = it
                                    it?.canLeave = { mayLeave }
                                }
                                FlightPane(pane, Modifier.fillMaxSize(), motion = slide) {
                                    DisposableEffect(Unit) {
                                        paneComposed = true
                                        onDispose { paneComposed = false }
                                    }
                                    Box(Modifier.fillMaxSize()) { Ball(200.dp, 100.dp, 100.dp) }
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

    /**
     * On the UI thread, and announced: a state written by hand reaches the composition at the next
     * frame, as one written by a touch does on a phone.
     */
    private fun now(action: () -> Unit) {
        rule.runOnUiThread(action)
        rule.waitForIdle()
    }

    /** The ball's centre for [n] frames, one per frame. */
    private fun track(n: Int): List<Offset> = List(n) {
        rule.mainClock.advanceTimeByFrame()
        rule.runOnIdle { host.drawnBounds(BallKey)!!.center }
    }

    /** Frames until nothing flies and the pane is still, at most [limit]. */
    private fun settle(limit: Int = 300) {
        var left = limit
        while (left-- > 0) {
            rule.mainClock.advanceTimeByFrame()
            if (rule.runOnIdle { !host.isFlying && !pane.isRestless() }) {
                frames(2)
                return
            }
        }
        error("still moving after $limit frames")
    }

    private fun List<Offset>.peakKick(): Float =
        zipWithNext { a, b -> b - a }.zipWithNext { a, b -> (b - a).getDistance() }.maxOrNull() ?: 0f

    private fun assertRestsOnPage() {
        val drawnBy = host.drawnBy(BallKey)
        assertTrue("drawn by $drawnBy, not by the page", drawnBy.toString().startsWith("$Home:"))
    }

    private fun assertNear(expected: Rect, actual: Rect?, tolerance: Float = 1f) {
        assertNotNull(actual)
        actual!!
        assertEquals(expected.left, actual.left, tolerance)
        assertEquals(expected.top, actual.top, tolerance)
        assertEquals(expected.width, actual.width, tolerance)
        assertEquals(expected.height, actual.height, tolerance)
    }

    @Test
    fun aClosedPaneIsNotComposedAndTheBallIsOnThePage() {
        start()
        rule.runOnIdle {
            assertFalse(paneComposed)
            assertFalse(pane.isVisible)
            assertRestsOnPage()
            assertNear(onPage, host.drawnBounds(BallKey))
        }
    }

    @Test
    fun openingFliesTheBallOntoThePaneAndClosingBringsItBack() {
        start()
        now { pane.open() }
        val inAir = List(8) {
            frames(1)
            rule.runOnIdle { host.isInAir(BallKey) }
        }
        assertTrue("in the air within a few frames of opening: $inAir", inAir.any { it })
        settle()
        rule.runOnIdle {
            assertTrue(paneComposed)
            assertTrue(pane.isSettled)
            assertEquals(1f, pane.presence, 0f)
            assertSame("the pane draws it", pane, host.drawnBy(BallKey))
            assertNear(onPane, host.drawnBounds(BallKey))
        }

        now { pane.close() }
        settle()
        rule.runOnIdle {
            assertEquals(0f, pane.presence, 0f)
            assertFalse("a pane gone is not composed", paneComposed)
            assertRestsOnPage()
            assertNear(onPage, host.drawnBounds(BallKey))
        }
    }

    @Test
    fun closingHalfwayTurnsTheSameFlightRoundWithoutAJump() {
        start()
        now { pane.open() }
        val reference = track(60).peakKick()
        settle()
        now { pane.close() }
        settle()

        now { pane.open() }
        val out = track(8)
        now { pane.close() }
        val back = track(90)
        val path = out + back
        assertTrue(
            "turning round kicked ${path.peakKick()}px a frame, a whole flight ${reference}px",
            path.peakKick() <= 2.5f * reference,
        )
        settle()
        rule.runOnIdle {
            assertRestsOnPage()
            assertNear(onPage, host.drawnBounds(BallKey))
        }
    }

    @Test
    fun aPaneInAHandHangsTheBallBetweenThePageAndThePane() {
        start()
        now { pane.hold() }
        for (step in 1..10) {
            now { pane.dragTo(step * 0.05f) }
            frames(1)
        }
        frames(40)
        rule.runOnIdle {
            assertTrue(pane.isHeld)
            assertFalse("held, it is not open yet", pane.isOpen)
            assertEquals(0.5f, pane.presence, 0f)
            assertTrue("in the air under the finger", host.isInAir(BallKey))
            assertNear(lerp(onPage, onPane, 0.5f), host.drawnBounds(BallKey), tolerance = 2f)
        }

        // Let go short of the way: back to the page, pane and ball.
        now { pane.release(open = false) }
        settle()
        rule.runOnIdle {
            assertFalse(pane.isVisible)
            assertRestsOnPage()
            assertNear(onPage, host.drawnBounds(BallKey))
        }

        // Taken again and thrown open: the speed of the finger carries it in.
        now { pane.hold() }
        now { pane.dragTo(0.2f) }
        frames(3)
        now { pane.release(open = true, velocity = 3f) }
        settle()
        rule.runOnIdle {
            assertTrue(pane.isSettled)
            assertSame(pane, host.drawnBy(BallKey))
            assertNear(onPane, host.drawnBounds(BallKey))
        }

        // And from open, a finger takes it back: the ball leaves the pane with it.
        now { pane.hold() }
        now { pane.dragTo(0.6f) }
        frames(40)
        rule.runOnIdle {
            assertTrue("still open while held", pane.isOpen)
            assertTrue(host.isInAir(BallKey))
            assertNear(lerp(onPage, onPane, 0.6f), host.drawnBounds(BallKey), tolerance = 2f)
        }
        now { pane.release(open = false, velocity = -2f) }
        settle()
        rule.runOnIdle {
            assertRestsOnPage()
            assertNear(onPage, host.drawnBounds(BallKey))
        }
    }

    @Test
    fun aScreenComposedWithItsPaneOpenHasTheBallOnThePane() {
        pane = FlightPaneState(open = true)
        mayLeave = false
        start()
        rule.runOnIdle {
            assertTrue(pane.isSettled)
            assertFalse("it was on the pane already: nothing to fly", host.isInAir(BallKey))
            assertSame(pane, host.drawnBy(BallKey))
            assertNear(onPane, host.drawnBounds(BallKey))
        }
    }

    @Test
    fun anEndKeepsTheBallUntilItMayLeave() {
        mayLeave = false
        start()
        now { pane.open() }
        settle()
        frames(30)
        rule.runOnIdle {
            assertTrue(pane.isSettled)
            assertFalse("took off from an end that had not let it go", host.isInAir(BallKey))
            assertRestsOnPage()
        }
        mayLeave = true
        frames(3)
        assertTrue("still on the page once it may leave", rule.runOnIdle { host.isInAir(BallKey) })
        settle()
        rule.runOnIdle { assertSame(pane, host.drawnBy(BallKey)) }
    }

    @Test
    fun backClosesAnOpenPaneFollowingTheGesture() {
        start()
        now { pane.open() }
        settle()

        now { gesture.backStarted(gestureAt(0f)) }
        for (step in 1..8) {
            now { gesture.backProgressed(gestureAt(step * 0.05f)) }
            frames(1)
        }
        frames(30)
        rule.runOnIdle {
            assertTrue(pane.isHeld)
            assertEquals(0.6f, pane.presence, 0.01f)
            assertTrue("in the air under the gesture", host.isInAir(BallKey))
            assertNear(lerp(onPage, onPane, 0.6f), host.drawnBounds(BallKey), tolerance = 3f)
        }
        now { gesture.backCancelled() }
        settle()
        rule.runOnIdle {
            assertTrue("cancelled, it stays", pane.isSettled)
            assertSame(pane, host.drawnBy(BallKey))
            assertNear(onPane, host.drawnBounds(BallKey))
        }

        now { gesture.backStarted(gestureAt(0f)) }
        now { gesture.backProgressed(gestureAt(0.3f)) }
        frames(10)
        now { gesture.backCompleted() }
        settle()
        rule.runOnIdle {
            assertFalse(pane.isOpen)
            assertFalse(pane.isVisible)
            assertRestsOnPage()
            assertNear(onPage, host.drawnBounds(BallKey))
        }
    }

    @Test
    fun aNudgeShowsAClosedPaneAndLetsItGoBack() {
        start()
        now { pane.nudge(4f) }
        val peak = List(20) {
            frames(1)
            rule.runOnIdle { pane.presence }
        }.max()
        assertTrue("showed itself: $peak", peak > 0.03f && peak < 0.5f)
        rule.runOnIdle { assertFalse("a nudge does not open it", pane.isOpen) }
        settle()
        rule.runOnIdle {
            assertEquals(0f, pane.presence, 0f)
            assertFalse(pane.isVisible)
            assertFalse("the ball never left the page", host.isInAir(BallKey))
            assertRestsOnPage()
        }
    }

    private fun gestureAt(progress: Float) = NavigationEvent(
        swipeEdge = NavigationEvent.EDGE_LEFT,
        progress = progress,
        touchX = progress * 400f,
        touchY = 400f,
    )

    private companion object {
        const val BallKey = "ball"
    }
}
