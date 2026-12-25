package io.github.angelomarzocchi.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A list alone, then the list with a page beside it: two scenes with an entry in common, on screen
 * together while one leaves and the other arrives. The entry is composed once, in the scene the
 * navigation is going to, and a ball flies to the pane it is really in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class TwoPaneSceneTest {

    @get:Rule
    val rule = createComposeRule()

    private data object Home
    private data object Detail

    /** The last two entries side by side, each half the width. */
    private class TwoPanes(private val start: NavEntry<Any>, private val end: NavEntry<Any>) : Scene<Any> {
        override val key: Any = "two panes"
        override val entries = listOf(start, end)
        override val previousEntries = listOf(start)
        override val content: @Composable () -> Unit = {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { start.Content() }
                Box(Modifier.weight(1f).fillMaxHeight()) { end.Content() }
            }
        }
    }

    private class TwoPanesStrategy : SceneStrategy<Any> {
        override fun SceneStrategyScope<Any>.calculateScene(entries: List<NavEntry<Any>>): Scene<Any>? =
            if (entries.size < 2) null else TwoPanes(entries[entries.size - 2], entries.last())
    }

    private val host = FlightHostState()
    private val gesture = DirectNavigationEventInput()
    private val ball = FlightPaint { size, _, _, _ -> drawRect(Color.Red, size = size) }
    private lateinit var backStack: SnapshotStateList<Any>

    /** In the host's pixels (mdpi: 1dp = 1px): the detail is the right-hand half. */
    private val onHome = Rect(Offset(20f, 700f), Size(40f, 40f))
    private val onDetail = Rect(Offset(200f + 30f, 100f), Size(120f, 120f))

    private var homes = 0
    private var mostHomes = 0
    private var homesEver = 0

    @Composable
    private fun Ball(size: Dp, x: Dp, y: Dp) {
        val anchor = rememberFlightAnchor(BallKey, ball)
        Box(Modifier.offset(x, y).size(size).flightAnchor(anchor).flightHole(anchor))
    }

    private fun start(vararg stack: Any = arrayOf(Home)) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val entries = remember { mutableStateListOf(*stack) }
            backStack = entries
            val owner = LocalNavigationEventDispatcherOwner.current
            DisposableEffect(owner) {
                val dispatcher = owner?.navigationEventDispatcher
                dispatcher?.addInput(gesture)
                onDispose { dispatcher?.removeInput(gesture) }
            }
            FlightHost(state = host, modifier = Modifier.fillMaxSize()) {
                FlightNavDisplay(
                    backStack = entries,
                    onBack = { entries.removeAt(entries.lastIndex) },
                    sceneStrategies = remember { listOf(TwoPanesStrategy(), SinglePaneSceneStrategy()) },
                    entryProvider = entryProvider {
                        entry<Home> {
                            // Its state, and not a new one, whichever scene shows it.
                            remember { homesEver++ }
                            DisposableEffect(Unit) {
                                homes++
                                mostHomes = maxOf(mostHomes, homes)
                                onDispose { homes-- }
                            }
                            Box(Modifier.fillMaxSize()) { Ball(40.dp, 20.dp, 700.dp) }
                        }
                        entry<Detail> { Box(Modifier.fillMaxSize()) { Ball(120.dp, 30.dp, 100.dp) } }
                    },
                )
            }
        }
        frames(5)
    }

    private fun frames(n: Int) = repeat(n) { rule.mainClock.advanceTimeByFrame() }

    /** On the UI thread, and announced: a state written by hand reaches the composition at the next frame. */
    private fun now(action: () -> Unit) {
        rule.runOnUiThread(action)
        rule.waitForIdle()
    }

    private fun bounds(): Rect = rule.runOnIdle { host.drawnBounds(BallKey)!! }

    /** The ball's centre before the next frame and for [n] frames after it. */
    private fun track(n: Int): List<Offset> = listOf(bounds().center) + List(n) {
        frames(1)
        bounds().center
    }

    private fun List<Offset>.longestStep(): Float = zipWithNext { a, b -> (b - a).getDistance() }.max()

    private fun assertRests(on: Any, at: Rect) {
        assertFalse("still in the air", rule.runOnIdle { host.isInAir(BallKey) })
        val by = host.drawnBy(BallKey)
        assertTrue("drawn by $by, not by $on", by.toString().startsWith("$on:"))
        val drawn = bounds()
        assertEquals(at.left, drawn.left, 1f)
        assertEquals(at.top, drawn.top, 1f)
        assertEquals(at.width, drawn.width, 1f)
    }

    private fun assertOneHome() {
        assertEquals("copies of the list composed at once", 1, mostHomes)
        assertEquals("the list was composed anew", 1, homesEver)
        assertEquals("lists on screen", 1, homes)
    }

    @Test
    fun anEntryInBothScenesIsComposedOnce() {
        start()
        now { backStack += Detail }
        frames(200)
        assertOneHome()
        now { backStack.removeAt(backStack.lastIndex) }
        frames(200)
        assertOneHome()
    }

    @Test
    fun turnedRoundHalfwayItIsStillOne() {
        start()
        repeat(3) {
            now { backStack += Detail }
            frames(7)
            now { backStack.removeAt(backStack.lastIndex) }
            frames(5)
        }
        frames(200)
        assertOneHome()
        assertRests(Home, onHome)
    }

    @Test
    fun theBallLandsOnThePaneItIsIn() {
        start()
        now { backStack += Detail }
        val path = track(200)
        assertRests(Detail, onDetail)
        // From where the eye saw it: the list goes to the arriving scene, which is not in place yet.
        assertTrue("it jumped ${path.longestStep()}px in a frame: $path", path.longestStep() < 120f)
        now { backStack.removeAt(backStack.lastIndex) }
        frames(200)
        assertRests(Home, onHome)
    }

    @Test
    fun aBackGestureHangsTheBallBetweenTheTwoScenes() {
        start(Home, Detail)
        assertRests(Detail, onDetail)
        now { gesture.backStarted(gestureAt(0f)) }
        for (step in 1..10) {
            now { gesture.backProgressed(gestureAt(step * 0.05f)) }
            frames(1)
        }
        frames(60)
        assertTrue("in the air under the finger", rule.runOnIdle { host.isInAir(BallKey) })
        val half = bounds().center
        assertEquals((onHome.center.x + onDetail.center.x) / 2f, half.x, 2f)
        assertEquals((onHome.center.y + onDetail.center.y) / 2f, half.y, 2f)
        now { gesture.backCancelled() }
        frames(200)
        assertRests(Detail, onDetail)

        now { gesture.backStarted(gestureAt(0f)) }
        now { gesture.backProgressed(gestureAt(0.3f)) }
        frames(10)
        now { gesture.backCompleted() }
        frames(200)
        assertRests(Home, onHome)
        assertOneHome()
    }

    private fun gestureAt(progress: Float) =
        NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = progress, touchX = progress * 400f, touchY = 400f)

    private companion object {
        const val BallKey = "ball"
    }
}
