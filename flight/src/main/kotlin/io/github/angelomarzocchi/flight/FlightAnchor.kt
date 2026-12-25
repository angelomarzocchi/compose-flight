package io.github.angelomarzocchi.flight

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import kotlinx.coroutines.flow.first

/**
 * One of the places an element can be: one screen's copy of it.
 *
 * At rest the element is drawn by the screen, as it always was — with whatever the screen draws round
 * it. While it is anywhere else ([isAway]) the screen leaves its place empty and the host draws it.
 */
@Stable
public class FlightAnchor internal constructor(internal val page: FlightPage?, internal val layer: FlightLayer) {
    internal var coordinates: LayoutCoordinates? = null

    /** Laid out at least once: until then there is nowhere to fly to, or from. */
    internal var placed by mutableStateOf(false)
        private set

    internal var flight: ElementFlight? by mutableStateOf(null)

    /**
     * What this end looks like, for [FlightPaint]: set by the screen, opaque to the host. A colour, a
     * size, a data class of everything the paint needs — whatever your paint casts it back to.
     */
    public var look: Any = Unit

    /**
     * In the screen's hands: under a back gesture the element stays on this anchor, drawn by the screen
     * wherever the screen moves it, rather than hanging between the two pages. It takes off when the
     * page changes, from where it is and at the speed it had. For a screen that drives the back gesture
     * itself, with the element under the finger. Set it on the page on top before the gesture reaches
     * the page behind.
     */
    public var held: Boolean = false

    /**
     * Whether the element may land here now; until then it waits in the air, over the end, drawn whole.
     * For an end that is itself fading, or not yet where it can show the element: landed there, the
     * element would fade with it. Asked on every frame of flight, so it can read anything; give it
     * something that comes true, or the element never lands.
     */
    public var canLand: () -> Boolean = { true }

    /**
     * Whether the element may take off from here now; until then it stays, drawn by the screen. For an
     * end with something of the screen's drawn over it — controls on a picture: in the air the element
     * is drawn over them, so they would vanish the frame it takes off. Fade them first, and let it go
     * once they are gone. Asked on every frame it would take off, so it can read anything; give it
     * something that comes true, or the element never leaves.
     */
    public var canLeave: () -> Boolean = { true }

    /**
     * Whether the element has another end to fly to or from, laid out. Such an element should stay out of
     * any fade of its screen's: it would take off dimmed and turn whole in the air. Reads snapshot state.
     */
    public fun hasOtherEnd(): Boolean = flight?.anchors?.any { it !== this && it.placed } == true

    internal var paint: FlightPaint? = null

    /** When it was registered: of two anchors on the page on top, the newer wins. */
    internal var order = 0L

    /**
     * The element is somewhere else — in the air, or resting at another end — so this end draws a hole
     * where it would be. Reads snapshot state: call it in draw.
     */
    public fun isAway(): Boolean {
        val flight = flight ?: return false
        return flight.home !== this
    }

    /** On one of the navigation's [pages]: false for an anchor on a pane, or on no page at all. */
    internal fun isOn(pages: Set<Any>): Boolean = page?.let { it.pane == null && it.key in pages } == true

    /** On top, for the element to go to: on one of the [current] pages, or on a pane open over one. */
    internal fun stands(current: Set<Any>): Boolean = page?.stands(current) == true

    /** On a pane a hand is holding. */
    internal fun isInHand(current: Set<Any>): Boolean = page?.isHeld(current) == true

    /** On a page that has been laid out before: one already on screen, not one arriving. */
    internal fun isOnShownPage(): Boolean = page?.coordinates != null

    /** The host it is registered with, to wake when it is laid out for the first time. */
    internal var host: FlightHostState? = null

    internal fun place(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        if (!placed) {
            placed = true
            host?.wake()
        }
    }

    /** How much of its page is left, 0 to 1; null for an anchor on no page, or a page without a presence. */
    internal fun pageShown(): Float? = page?.shown?.value

    /** How far from where it rests its page is drawn: zero at rest, or for an anchor on no page. */
    internal fun pageOffset(host: LayoutCoordinates, pagesOrigin: Offset): Offset {
        val page = page ?: return Offset.Zero
        val pageCoordinates = page.coordinates?.takeIf { it.isAttached } ?: return Offset.Zero
        return host.localPositionOf(pageCoordinates, Offset.Zero) - page.origin(host, pagesOrigin)
    }

    /** Where it is on screen, page transitions and all, in the host's pixels. */
    internal fun actualBounds(host: LayoutCoordinates): Rect? =
        coordinates?.takeIf { it.isAttached }?.let { host.localBoundingBoxOf(it, clipBounds = false) }

    /**
     * Where it is once its page is at rest: measured inside the page, which carries the page's slide,
     * fade and scale, and put where the page rests. The page sliding in does not move it: it is
     * already where the page is going.
     */
    internal fun restBounds(host: LayoutCoordinates, pagesOrigin: Offset): Rect? {
        val own = coordinates?.takeIf { it.isAttached } ?: return null
        val page = page ?: return actualBounds(host)
        val pageCoordinates = page.coordinates?.takeIf { it.isAttached } ?: return actualBounds(host)
        // Its box as it is drawn, not its size as it is laid out: something between the two may scale it.
        return pageCoordinates.localBoundingBoxOf(own, clipBounds = false).translate(page.origin(host, pagesOrigin))
    }

    /** How far the lists it is in have scrolled it, in its page: what a flight follows one to one. */
    internal fun scrollOffset(): Offset {
        val own = coordinates?.takeIf { it.isAttached } ?: return Offset.Zero
        val pageCoordinates = page?.coordinates?.takeIf { it.isAttached } ?: return Offset.Zero
        return pageCoordinates.localPositionOf(own, Offset.Zero, includeMotionFrameOfReference = true) -
            pageCoordinates.localPositionOf(own, Offset.Zero, includeMotionFrameOfReference = false)
    }
}
