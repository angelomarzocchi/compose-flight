package io.github.angelomarzocchi.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.runtime.entryProvider
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [DefaultPageMotion] goes by start and end: read from right to left, everything goes the other way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class ReadingDirectionTest {

    @get:Rule
    val rule = createComposeRule()

    private data object Home
    private data object Detail

    private var home: LayoutCoordinates? = null
    private var detail: LayoutCoordinates? = null

    /** How far from its rest each page is, six frames into a push and six into the pop: home, then detail. */
    private fun offsets(direction: LayoutDirection): List<Float> {
        val stack = mutableStateListOf<Any>(Home)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                FlightNavDisplay(
                    backStack = stack,
                    entryProvider = entryProvider {
                        entry<Home> { Box(Modifier.fillMaxSize().onPlaced { home = it }) }
                        entry<Detail> { Box(Modifier.fillMaxSize().onPlaced { detail = it }) }
                    },
                )
            }
        }
        frames(5)
        change { stack += Detail }
        frames(6)
        val pushed = seen()
        frames(200)
        change { stack.removeAt(stack.lastIndex) }
        frames(6)
        return pushed + seen()
    }

    private fun seen() = rule.runOnIdle { listOf(home!!.positionInRoot().x, detail!!.positionInRoot().x) }

    private fun frames(n: Int) = repeat(n) { rule.mainClock.advanceTimeByFrame() }

    private fun change(action: () -> Unit) {
        rule.runOnUiThread(action)
        rule.waitForIdle()
    }

    @Test
    fun leftToRightThePageLeavesToTheLeftAndGoesBackToTheRight() {
        val (homePushed, detailPushed, homePopped, detailPopped) = offsets(LayoutDirection.Ltr)
        assertTrue("$homePushed", homePushed < -10f)
        assertTrue("$detailPushed", detailPushed < -10f)
        assertTrue("$homePopped", homePopped < -10f)
        assertTrue("$detailPopped", detailPopped > 10f)
    }

    @Test
    fun rightToLeftItIsTheOtherWayRound() {
        val (homePushed, detailPushed, homePopped, detailPopped) = offsets(LayoutDirection.Rtl)
        assertTrue("$homePushed", homePushed > 10f)
        assertTrue("$detailPushed", detailPushed > 10f)
        assertTrue("$homePopped", homePopped > 10f)
        assertTrue("$detailPopped", detailPopped < -10f)
    }
}
