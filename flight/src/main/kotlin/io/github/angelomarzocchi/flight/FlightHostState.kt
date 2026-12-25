package io.github.angelomarzocchi.flight

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates

/**
 * Flight: elements that fly between screens as physical objects, not as segments of a transition.
 *
 * Each element is a flight: a centre, a size and a look, each on a spring, pulled towards one of the
 * places it can be — its [FlightAnchor]s. Which place is read from the back stack, which changes the
 * instant the user taps, so going back halfway through a flight is the same flight with a new target:
 * it curves round from where it is, at the speed it has. Nothing is rewound, and nothing waits for the
 * page under it to finish moving.
 *
 * The host is the one frame loop that moves them, running only while something flies, and the place
 * that draws them in the air — after its content, so over the pages. An element that has to fly over
 * the app's bars as well is drawn a layer further out, over the whole chrome ([FlightLayer],
 * [FlightOverlay]). A frame of flight invalidates those overlays' draw and nothing else: no
 * composition, no layout, not even the pages' own drawing.
 */
@Stable
public class FlightHostState {

    /** The host's own: flights are drawn, and anchors measured, in them. */
    internal var coordinates: LayoutCoordinates? = null

    /** Where the pages are at rest: the navigation's, which every page fills. */
    internal var restingPages: LayoutCoordinates? = null

    internal val navigation = FlightNavigation()

    internal var springs = FlightSprings.Default

    /** A target moving more than this in a frame, beyond how it was already moving, has jumped. */
    internal var jumpPx = 32f

    private val flights = mutableStateMapOf<Any, ElementFlight>()

    /** The panes composed under this host: of two, back goes to the one drawn over the other. */
    internal val panes = mutableStateListOf<FlightPage>()

    /** Ticks once a frame while something flies: read in draw, it is what redraws the flights. */
    internal var frame by mutableIntStateOf(0)
        private set

    private var nextOrder = 0L

    /** Whether [key]'s element is in the air: neither resting on a screen nor gone. */
    public fun isInAir(key: Any): Boolean = flights[key]?.isInAir == true

    /** Whether anything at all is in the air. */
    public val isFlying: Boolean
        get() = flights.values.any { it.isInAir }

    internal fun register(key: Any, anchor: FlightAnchor) {
        anchor.order = nextOrder++
        anchor.host = this
        val flight = flights[key]
        if (flight == null) {
            flights[key] = ElementFlight(anchor)
        } else {
            flight.add(anchor)
        }
    }

    internal fun unregister(key: Any, anchor: FlightAnchor) {
        anchor.host = null
        val flight = flights[key] ?: return
        flight.remove(anchor)
        if (flight.anchors.isEmpty()) flights.remove(key)
        wake()
    }

    /** Something must move: a flight in the air, or one whose target is no longer where it rests. */
    internal fun isRestless(): Boolean = flights.values.any { it.isRestless(navigation) }

    /** What moves them, asleep until something has to move: a tap, a gesture, a page with an anchor arriving. */
    internal val loop = FrameLoop { isRestless() }

    internal fun wake() = loop.wake()

    private fun pagesOrigin(host: LayoutCoordinates): Offset =
        restingPages?.takeIf { it.isAttached }?.let { host.localPositionOf(it, Offset.Zero) } ?: Offset.Zero

    internal fun step(frameNanos: Long, dtNanos: Long, durationScale: Float) {
        val host = coordinates?.takeIf { it.isAttached } ?: return
        val origin = pagesOrigin(host)
        flights.values.forEach { it.step(host, origin, navigation, frameNanos, dtNanos, durationScale, springs, jumpPx) }
        frame++
    }

    /** The elements resting on [page], and where each is drawn. Read without observing it. */
    internal fun restingOn(page: FlightPage): Map<ElementFlight, Rect> = Snapshot.withoutReadObservation {
        val host = coordinates?.takeIf { it.isAttached } ?: return@withoutReadObservation emptyMap()
        val seen = HashMap<ElementFlight, Rect>()
        flights.values.forEach { flight ->
            val home = flight.home?.takeIf { it.page?.isIn(page) == true }
            home?.actualBounds(host)?.let { seen[flight] = it }
        }
        seen
    }

    /** [flight]'s page has gone to another scene, which may not be in place yet: see [ElementFlight.leaveFrom]. */
    internal fun leaveFrom(flight: ElementFlight, bounds: Rect) {
        flight.leaveFrom(bounds, navigation.current)
        frame++
        wake()
    }

    /**
     * The flights of [layer] in the air, drawn by an overlay laid out at [overlay]: in the host's
     * pixels, moved to the overlay's.
     */
    internal fun DrawScope.drawFlights(layer: FlightLayer, overlay: LayoutCoordinates?) {
        // Read to be redrawn every frame of flight.
        frame
        val host = coordinates?.takeIf { it.isAttached } ?: return
        val shift = overlay?.takeIf { it.isAttached }?.localPositionOf(host, Offset.Zero) ?: Offset.Zero
        val origin = pagesOrigin(host)
        translate(shift.x, shift.y) {
            flights.values.forEach { if (it.layer == layer) with(it) { draw(host, origin, jumpPx) } }
        }
    }

    /**
     * Where [key]'s element is drawn: its bounds in the air, its anchor's at rest, in the host's
     * pixels. Null when nothing with that key is registered. Useful to measure a flight frame by frame
     * in a test.
     */
    public fun drawnBounds(key: Any): Rect? {
        val host = coordinates?.takeIf { it.isAttached } ?: return null
        return flights[key]?.drawnBounds(host, pagesOrigin(host), jumpPx)
    }

    /** How opaque [key]'s element is drawn in the air; null when it is not in the air. */
    internal fun airAlpha(key: Any): Float? = flights[key]?.takeIf { it.isInAir }?.fade

    /**
     * Who draws [key]'s element: `"air"` while it flies, or the key of the page whose anchor it rests
     * on; null otherwise. For tests: which page holds it once a gesture is over.
     */
    public fun drawnBy(key: Any): Any? = flights[key]?.let { it.home?.page?.key ?: if (it.isInAir) "air" else null }
}

/** Where a flight is drawn while it is in the air. */
public enum class FlightLayer {
    /** Over the pages, under the bars: everything that flies from one page to another. */
    Content,

    /**
     * Over the bars as well: what flies out of the app's chrome and into a page — an avatar in the
     * top bar opening a profile. Drawn by a [FlightOverlay] you place yourself, over the chrome.
     */
    Chrome,

    /**
     * At a depth of the screen's own choosing: drawn by a [FlightOverlay] the screen places among its
     * own layers — over a pane that slides in, under the sheet that opens above it. For an element
     * that flies between a page and a [FlightPane] on it, which the host's own overlay would draw over
     * everything the screen has. One such overlay at a time: two composed together both draw.
     */
    Local,
}

/** What the navigation says, for the host to pick targets from. Written by [FlightNavDisplay]. */
@Stable
internal class FlightNavigation {
    /** The pages of the scene on screen, by their entries' content keys. */
    var current: Set<Any> by mutableStateOf(emptySet())

    /** The pages a back gesture would go back to: the previous scene's. */
    var back: Set<Any> by mutableStateOf(emptySet())

    /** How far a back gesture has gone, 0 to 1; null with no gesture. Reads snapshot state. */
    var gesture: () -> Float? = { null }
}
