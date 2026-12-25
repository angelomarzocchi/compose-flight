package io.github.angelomarzocchi.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.entryProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An end inside something drawn at half its size — a card at the side of a carousel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class ScaledEndTest {

    @get:Rule
    val rule = createComposeRule()

    private data object Home
    private data object Detail

    private val host = FlightHostState()
    private val ball = FlightPaint { size, _, _, _ -> drawRect(Color.Red, size = size) }

    @Test
    fun itLandsAtTheSizeItIsDrawn() {
        val stack = mutableStateListOf<Any>(Home)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            FlightHost(state = host, modifier = Modifier.fillMaxSize()) {
                FlightNavDisplay(
                    backStack = stack,
                    entryProvider = entryProvider {
                        entry<Home> {
                            val anchor = rememberFlightAnchor(BallKey, ball)
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.offset(20.dp, 700.dp).size(40.dp).flightAnchor(anchor).flightHole(anchor))
                            }
                        }
                        entry<Detail> {
                            val anchor = rememberFlightAnchor(BallKey, ball)
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.offset(100.dp, 100.dp).size(200.dp).graphicsLayer { scaleX = 0.5f; scaleY = 0.5f }) {
                                    Box(Modifier.fillMaxSize().flightAnchor(anchor).flightHole(anchor))
                                }
                            }
                        }
                    },
                )
            }
        }
        repeat(5) { rule.mainClock.advanceTimeByFrame() }
        rule.runOnUiThread { stack += Detail }
        rule.waitForIdle()

        var inAir: Rect? = null
        var landed: Rect? = null
        repeat(300) {
            rule.mainClock.advanceTimeByFrame()
            rule.runOnIdle {
                val bounds = host.drawnBounds(BallKey)
                if (host.isInAir(BallKey)) inAir = bounds else if (inAir != null && landed == null) landed = bounds
            }
        }
        assertTrue("it never landed", landed != null)
        assertEquals(100f, landed!!.width, 1f)
        // The hand-over from the air to the screen is not to be seen.
        assertEquals(landed!!.width, inAir!!.width, 1f)
        assertEquals(landed!!.left, inAir!!.left, 1f)
        assertEquals(landed!!.top, inAir!!.top, 1f)
    }

    private companion object {
        const val BallKey = "ball"
    }
}
