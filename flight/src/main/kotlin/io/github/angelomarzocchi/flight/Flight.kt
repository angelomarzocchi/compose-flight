package io.github.angelomarzocchi.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlin.math.abs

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

    private val flights = mutableStateMapOf<Any, Flight>()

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
            flights[key] = Flight(anchor)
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

    /**
     * A nudge for the frame loop, from what changes during a frame's layout — an anchor laid out for
     * the first time, the navigation moving on. Waiting for the snapshot to say so instead costs a
     * frame: its writes from layout are only announced at the next one.
     */
    private val wakeups = Channel<Unit>(Channel.CONFLATED)

    internal fun wake() {
        wakeups.trySend(Unit)
    }

    /** Until something has to move. */
    internal suspend fun awaitRestless() {
        while (!isRestless()) {
            merge(snapshotFlow { isRestless() }.filter { it }, wakeups.receiveAsFlow()).first()
        }
    }

    private fun pagesOrigin(host: LayoutCoordinates): Offset =
        restingPages?.takeIf { it.isAttached }?.let { host.localPositionOf(it, Offset.Zero) } ?: Offset.Zero

    internal fun step(frameNanos: Long, dtNanos: Long, durationScale: Float) {
        val host = coordinates?.takeIf { it.isAttached } ?: return
        val origin = pagesOrigin(host)
        flights.values.forEach { it.step(host, origin, navigation, frameNanos, dtNanos, durationScale, springs, jumpPx) }
        frame++
    }

    /** The elements resting on [page], and where each is drawn. Read without observing it. */
    internal fun restingOn(page: FlightPage): Map<Flight, Rect> = Snapshot.withoutReadObservation {
        val host = coordinates?.takeIf { it.isAttached } ?: return@withoutReadObservation emptyMap()
        val seen = HashMap<Flight, Rect>()
        flights.values.forEach { flight ->
            val home = flight.home?.takeIf { it.page?.isIn(page) == true }
            home?.actualBounds(host)?.let { seen[flight] = it }
        }
        seen
    }

    /** [flight]'s page has gone to another scene, which may not be in place yet: see [Flight.leaveFrom]. */
    internal fun leaveFrom(flight: Flight, bounds: Rect) {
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

/**
 * The host the anchors below register with. Null outside a [FlightHost]: previews and screenshot
 * tests then draw every element where it is, and nothing flies.
 */
public val LocalFlightHost: ProvidableCompositionLocal<FlightHostState?> = compositionLocalOf { null }

/**
 * Where elements fly: put it round the navigation ([FlightNavDisplay]), so flights are drawn over the
 * pages and keep to the same area the pages do. Put it inside a `Scaffold`'s content and they fly
 * under its top bar, which the Scaffold draws after its content. What has to fly over the bars too
 * ([FlightLayer.Chrome]) is drawn by a [FlightOverlay] further out, on the same [state].
 *
 * @param springs how elements move: where and how big, how their look morphs, and under a back
 *   gesture. Pass `FlightSprings(spatial = FlightSpring.of(MaterialTheme.motionScheme.defaultSpatialSpec(), …))`
 *   to fly on your theme's motion scheme.
 */
@Composable
public fun FlightHost(
    modifier: Modifier = Modifier,
    state: FlightHostState = remember { FlightHostState() },
    springs: FlightSprings = FlightSprings.Default,
    content: @Composable () -> Unit,
) {
    val jumpPx = with(LocalDensity.current) { JumpDistance.toPx() }
    SideEffect {
        state.jumpPx = jumpPx
        state.springs = springs
    }
    LaunchedEffect(state) {
        // How long a frame lasts here, for the first frame after waking, which has no frame before it
        // to measure from: stepped by nothing, the element would stand still for a frame at take-off.
        var frameNanos = NominalFrameNanos
        while (true) {
            // Asleep until something has to move: a tap, a gesture, a page with an anchor arriving.
            state.awaitRestless()
            var last = -1L
            do {
                // The system's animator scale: 0 with animations off, where flights jump to their
                // target; 2 with "animator duration scale 2x", where they take twice as long.
                val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
                withFrameNanos { now ->
                    if (last >= 0L) frameNanos = (now - last).coerceIn(MinFrameNanos, NominalFrameNanos * 4)
                    state.step(now, if (last < 0L) frameNanos else now - last, scale)
                    last = now
                }
            } while (state.isRestless())
        }
    }
    CompositionLocalProvider(LocalFlightHost provides state) {
        Box(modifier.onPlaced { state.coordinates = it }, propagateMinConstraints = true) {
            content()
            FlightOverlay(state, FlightLayer.Content, Modifier.matchParentSize())
        }
    }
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

/**
 * Draws [state]'s flights of [layer], over whatever was laid out before it. Its own node, sibling to
 * what it covers, so that a frame of flight redraws this alone: an overlay on the content's own node
 * would draw all of it again every frame. Touches pass through: it has nothing to touch.
 *
 * [FlightHost] places the [FlightLayer.Content] overlay itself. Place a [FlightLayer.Chrome] one as the
 * last child of whatever holds your bars and your [FlightHost].
 */
@Composable
public fun FlightOverlay(state: FlightHostState, layer: FlightLayer, modifier: Modifier = Modifier) {
    val overlay = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Spacer(
        modifier
            .onPlaced { overlay[0] = it }
            .drawBehind { with(state) { drawFlights(layer, overlay[0]) } },
    )
}

/**
 * How much a target's step may change from one frame to the next and still be motion rather than a
 * jump. A list being dragged changes it by a dp or two; a layout that re-lays itself out moves it tens
 * of dp at once. The first frame of a target's own spring can land either side, and either way it
 * reads as continuous: carried, or smoothed by the flight's spring.
 */
private val JumpDistance = 12.dp

private const val NominalFrameNanos = 16_666_667L

/** A 240 Hz frame, the shortest there is. */
private const val MinFrameNanos = 4_166_667L

/**
 * How an element draws itself in the air: at [size], [morph] of the way from [from]'s look to
 * [to]'s — the looks its two ends gave their [FlightAnchor]s. Drawn, not recorded: sharp at every
 * size, and nothing is laid out while it flies.
 *
 * The DrawScope is the element's own, as a `Canvas`'s is at rest: its origin is the element's top
 * left and its `size` and `center` are [size]'s, so the same drawing code serves both. It is not
 * clipped: a shadow or a glow may spill over.
 */
public fun interface FlightPaint {
    public fun DrawScope.paint(size: Size, from: Any, to: Any, morph: Float)
}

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

    internal var flight: Flight? by mutableStateOf(null)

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

/**
 * This screen's copy of [key]'s element, or null where nothing flies — no host, no [key] — and the
 * screen draws it where it is, as always.
 *
 * Every copy of one element shares its [key], and the copy on the page on top of the stack is where
 * the element goes. [paint] draws it in the air, on [layer]; the screen gives the anchor its
 * [FlightAnchor.look]. Every copy of one element must fly on the same layer.
 *
 * Put the anchor on the composable that is the element's place with [flightAnchor], and leave the
 * place empty while the element is away with [flightHole] — or use [recordedFlightAnchor], which does
 * both and flies the screen's own drawing.
 */
@Composable
public fun rememberFlightAnchor(key: Any?, paint: FlightPaint, layer: FlightLayer = FlightLayer.Content): FlightAnchor? {
    val host = LocalFlightHost.current ?: return null
    if (key == null) return null
    val page = LocalFlightPage.current
    val anchor = remember(host, key, page, layer) { FlightAnchor(page, layer) }
    SideEffect { anchor.paint = paint }
    DisposableEffect(anchor) {
        host.register(key, anchor)
        onDispose { host.unregister(key, anchor) }
    }
    return anchor
}

/** Where [anchor]'s element sits on this screen: on the composable that is its place. */
public fun Modifier.flightAnchor(anchor: FlightAnchor?): Modifier =
    if (anchor == null) this else onPlaced { anchor.place(it) }

/**
 * The place of an element drawn by the screen itself, left empty while the element is anywhere else:
 * in the air the host draws it, at the other end the other screen does.
 */
public fun Modifier.flightHole(anchor: FlightAnchor?): Modifier =
    if (anchor == null) this else drawWithContent { if (!anchor.isAway()) drawContent() }

/**
 * [anchor]'s place, with what is drawn in it recorded: drawn here at rest, and flown as the recording
 * in the air — the screen's own drawing, scaled, with nothing laid out again. For what is the same
 * thing at two sizes (a title at two type scales, a stack of avatars), with [RecordedPaint] as the
 * anchor's paint.
 *
 * Recorded whether or not it is shown, so the arriving end has a recording from its first frame.
 *
 * [spill]: how far outside its box the element draws (a border centred on its edge, a glow), for a
 * [RecordedPaint] with `overflow`. A recording cross-fading passes through a layer of its own size, and
 * what is beyond that is cut. The larger, the costlier: give it what it needs.
 */
@Composable
public fun Modifier.recordedFlightAnchor(anchor: FlightAnchor?, spill: Dp = 0.dp): Modifier {
    if (anchor == null) return this
    val layer = rememberGraphicsLayer()
    val look = remember(anchor, layer) { RecordedLook(layer) }
    SideEffect { anchor.look = look }
    return this
        .flightAnchor(anchor)
        .drawWithContent {
            val pad = spill.roundToPx()
            layer.topLeft = IntOffset(-pad, -pad)
            layer.record(IntSize(size.width.toInt() + 2 * pad, size.height.toInt() + 2 * pad)) {
                translate(pad.toFloat(), pad.toFloat()) { this@drawWithContent.drawContent() }
            }
            look.size = size
            look.spill = pad.toFloat()
            if (!anchor.isAway()) {
                // The host may have drawn it see-through, cross-fading in the air.
                layer.alpha = 1f
                layer.blendMode = BlendMode.SrcOver
                drawLayer(layer)
            }
        }
}

/** One end's recording, and how big it was: the look [recordedFlightAnchor] gives its anchor. */
public class RecordedLook internal constructor(internal val layer: GraphicsLayer) {
    internal var size: Size = Size.Zero

    /** How far outside [size] it was recorded, in pixels. */
    internal var spill = 0f
}

/**
 * Flies [recordedFlightAnchor]s: each end's recording scaled to the width of the bounds in the air,
 * hung from their top and cut to them — so a short block and a tall one both grow out of the box as
 * it opens, rather than one of them spilling over it.
 *
 * [single]: only the larger end's recording, shrunk to the smaller's — one picture at two sizes,
 * sharp all the way because a recording is drawing, not pixels. Otherwise the two cross-fade as the
 * bounds go from one end's size to the other's: the fade spread over the whole flight, and turned
 * back with it. Added rather than laid over each other, so what is the same at both ends keeps its
 * colour all the way: two layers at half opacity would let a quarter of the background through.
 *
 * [overflow]: not cut to the bounds, for ends that draw outside their box (a glow) and hold the same
 * shape at both sizes. How far outside is each end's `spill`, in [recordedFlightAnchor].
 */
public class RecordedPaint(private val single: Boolean, private val overflow: Boolean = false) : FlightPaint {
    override fun DrawScope.paint(size: Size, from: Any, to: Any, morph: Float) {
        val a = from as? RecordedLook ?: return
        val b = to as? RecordedLook ?: return
        if (overflow) {
            paintEnds(a, b, size, morph)
        } else {
            clipRect(0f, 0f, size.width, size.height) { paintEnds(a, b, size, morph) }
        }
    }

    private fun DrawScope.paintEnds(a: RecordedLook, b: RecordedLook, size: Size, morph: Float) {
        if (single) {
            // The larger, once it has been recorded at all: the end just arrived may not have been.
            val recorded = listOf(a, b).filter { it.size.width > 0f }
            recorded.maxByOrNull { it.size.width }?.let { drawRecording(it, size, 1f) }
        } else {
            val toward = when {
                b.size.width <= 0f -> 0f
                a.size.width <= 0f -> 1f
                else -> progressBetween(a.size, b.size, size, morph)
            }
            if (toward <= 0f || toward >= 1f) {
                drawRecording(a, size, 1f - toward)
                drawRecording(b, size, toward)
            } else {
                // The second end is added to the first in a layer of their own: alone, it would be
                // added to what is behind the flight as well.
                val margin = if (overflow) maxOf(a.spill * size.width / a.size.width, b.spill * size.width / b.size.width) else 0f
                drawIntoCanvas { canvas ->
                    canvas.withSaveLayer(Rect(-margin, -margin, size.width + margin, size.height + margin), Paint()) {
                        drawRecording(a, size, 1f - toward)
                        drawRecording(b, size, toward, BlendMode.Plus)
                    }
                }
            }
        }
    }

    private fun DrawScope.drawRecording(look: RecordedLook, size: Size, alpha: Float, blend: BlendMode = BlendMode.SrcOver) {
        if (alpha <= 0f || look.size.width <= 0f || look.size.height <= 0f) return
        val scale = size.width / look.size.width
        look.layer.alpha = alpha.coerceAtMost(1f)
        look.layer.blendMode = blend
        scale(scale, scale, pivot = Offset.Zero) { drawLayer(look.layer) }
    }
}

/**
 * How far an element in the air has gone from one end's look to the other's, read off its own size:
 * [value] of the way from [from] to [to], 0 to 1. What a look that grows uses, so that everything in
 * it changes together with the size rather than on a clock of its own; [fallback] when the two ends
 * are the same size.
 */
public fun progressBetween(from: Float, to: Float, value: Float, fallback: Float): Float =
    if (abs(to - from) < 1f) fallback.coerceIn(0f, 1f) else ((value - from) / (to - from)).coerceIn(0f, 1f)

/** The same for a size: along whichever side changes more between the two ends. */
public fun progressBetween(from: Size, to: Size, value: Size, fallback: Float): Float =
    if (abs(to.width - from.width) >= abs(to.height - from.height)) {
        progressBetween(from.width, to.width, value.width, fallback)
    } else {
        progressBetween(from.height, to.height, value.height, fallback)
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

/** Where a flight is going this frame. */
private sealed interface Aim {
    /** Nowhere new: resting where it is. */
    data object Stay : Aim

    /** The anchor on the page on top, where it will rest once that page does. */
    class At(val anchor: FlightAnchor) : Aim

    /**
     * In a hand: [progress] of the way from [from] to [to] — under a back gesture, from the page on top
     * to the one behind it; with a pane held, from what is under the pane to the pane. [home] is the
     * one of the two it belongs to if the hand lets go now.
     */
    class Between(val from: FlightAnchor, val to: FlightAnchor, val progress: Float, val home: FlightAnchor) : Aim

    /** No page on top has it: home to the last place it was going, wherever that page is now. */
    class Follow(val anchor: FlightAnchor) : Aim
}

/** One element: its anchors, where it rests, and — in the air — its body. */
internal class Flight(first: FlightAnchor) {
    val anchors = mutableStateListOf(first)

    /** The layer it is drawn on in the air: its first anchor's, which every other shares. */
    val layer: FlightLayer = first.layer

    /** The anchor it rests on; null while it is in the air. */
    var home: FlightAnchor? by mutableStateOf(first)
        private set

    val isInAir: Boolean
        get() = home == null

    private val body = FlightBody()

    // The two looks it is between, [body.morph] of the way from the first to the second.
    private var lookFrom = first
    private var lookTo = first

    /** The last anchor it was going to: where it goes home to if no page on top has it any more. */
    private var aimedAt: FlightAnchor? = null

    /** On the gesture's spring: a gesture that found it at rest. */
    private var underFinger = false

    /** How opaque it is drawn in the air: below 1 only while it goes home to a page that is leaving. */
    var fade = 1f
        private set

    /** How much of that page there was when the element was left to it. */
    private var fadeFrom: Float? = null

    // The anchor whose motion the flight is carried by, and where it was a frame ago: its place, how
    // far it was scrolled, and how far it had moved on its own.
    private var scrolled: FlightAnchor? = null
    private var lastTarget = Offset.Zero
    private var lastScroll = Offset.Zero
    private var lastDrift = Offset.Zero

    /** How far from its rest the target's page was drawn a frame ago; null with no frame yet. */
    private var lastPageOffset: Offset? = null

    // Where it was resting a frame ago, and when: what a page moving it hands on at take-off.
    private var trail: Offset? = null
    private var trailNanos = 0L

    init {
        first.flight = this
    }

    fun add(anchor: FlightAnchor) {
        anchors += anchor
        anchor.flight = this
        // Both ends arrived in the same frame — a tap that keys its own end along with the page it
        // opens: the element is at the end whose page was already on screen, whichever of the two
        // happened to register first. Lazy lists compose their items while they are laid out, so which
        // one that is cannot be told from the order.
        val resting = home
        // The same for a screen composed with its pane already in place — a screen come back to, or
        // restored: the element is on the pane, where it was left, not on its way there.
        // And for two pages that arrive together, side by side: it is on the one it would go to.
        val together = resting?.page != null && !resting.isOnShownPage() &&
            anchor.page != null && !anchor.isOnShownPage() && Topmost.compare(anchor, resting) > 0
        val onPaneInPlace = anchor.page?.pane?.isSettled == true && FlightPage.compareOnTop(anchor.page, resting?.page) > 0
        if (resting != null && !resting.placed && ((!resting.isOnShownPage() && anchor.isOnShownPage()) || onPaneInPlace || together)) {
            home = anchor
            lookFrom = anchor
            lookTo = anchor
        }
    }

    fun remove(anchor: FlightAnchor) {
        anchors -= anchor
        anchor.flight = null
        if (home === anchor) {
            // Its page went with the element on it: the element goes with whichever end is left.
            home = anchors.maxByOrNull { it.order }
        }
        if (lookFrom === anchor || lookTo === anchor) {
            // One look left, whichever way the morph had got to: it is all there is to draw, once.
            val left = if (lookFrom === anchor) lookTo else lookFrom
            lookFrom = left
            lookTo = left
            body.morph = 1f
            body.morphVelocity = 0f
        }
        if (aimedAt === anchor) aimedAt = null
        if (scrolled === anchor) scrolled = null
    }

    private fun aim(navigation: FlightNavigation): Aim {
        val current = navigation.current
        // A pane in a hand, with the element on it and a place for it underneath: between the two, as
        // far along as the hand has the pane.
        val inHand = anchors.filter { it.placed && it.isInHand(current) }.maxWithOrNull(Topmost)
        if (inHand != null) {
            val held = inHand.page
            val under = anchors.filter { it.placed && it.page !== held && it.stands(current) }.maxWithOrNull(Topmost)
            val pane = held?.pane
            if (under != null && pane != null) {
                return Aim.Between(under, inHand, pane.presence.coerceIn(0f, 1f), home = if (pane.isOpen) inHand else under)
            }
        }
        val top = anchors.filter { it.placed && it.stands(current) }.maxWithOrNull(Topmost)
        if (top != null) {
            val progress = navigation.gesture()
            if (progress != null && !top.held) {
                val backPages = navigation.back
                val back = anchors.filter { it.placed && it.isOn(backPages) }.maxByOrNull { it.order }
                if (back != null && back !== top) return Aim.Between(top, back, progress, home = top)
            }
            return Aim.At(top)
        }
        if (home != null) return Aim.Stay
        val last = aimedAt?.takeIf { it.placed && it in anchors } ?: anchors.filter { it.placed }.maxByOrNull { it.order }
        return last?.let { Aim.Follow(it) } ?: Aim.Stay
    }

    fun isRestless(navigation: FlightNavigation): Boolean {
        val home = home ?: return true
        return when (val aim = aim(navigation)) {
            // At rest on the page on top while a back gesture runs: followed frame by frame, because
            // the page can carry it off before the page behind is there to fly to.
            is Aim.At -> aim.anchor !== home || navigation.gesture() != null
            is Aim.Between -> true
            else -> false
        }
    }

    fun step(
        host: LayoutCoordinates,
        pagesOrigin: Offset,
        navigation: FlightNavigation,
        frameNanos: Long,
        dtNanos: Long,
        durationScale: Float,
        springs: FlightSprings,
        jumpPx: Float,
    ) {
        val aim = aim(navigation)
        val resting = home
        if (resting != null) {
            // Somewhere to go, and leave to go: an end can keep the element until what the screen draws
            // over it is out of the way.
            val takesOff = when (aim) {
                is Aim.At -> aim.anchor !== resting
                is Aim.Between -> true
                else -> false
            } && resting.canLeave()
            val at = resting.actualBounds(host) ?: return
            if (!takesOff) {
                trail = at.center
                trailNanos = frameNanos
                return
            }
            // Take-off: where the element is drawn this very frame, page and all — and as fast as its
            // page was carrying it, if it was: a page can move on the first frame of a back gesture, a
            // frame before the page behind is there to fly to.
            takeOff(resting, at)
            val from = trail
            if (from != null && frameNanos - trailNanos in 1..dtNanos * 2) {
                body.push((at.center - from) * (NanosPerSecond / (frameNanos - trailNanos)))
            }
            trail = null
            underFinger = aim is Aim.Between
        }

        val target: Rect
        val morphTarget: Float
        var spring = springs.spatial
        val landsOn: FlightAnchor?
        when (aim) {
            is Aim.At -> {
                val anchor = aim.anchor
                val rest = anchor.restBounds(host, pagesOrigin) ?: return
                if (anchor !== aimedAt) lastPageOffset = null
                carry(anchor, rest, jumpPx)
                lookToward(anchor)
                morphTarget = 1f
                underFinger = false
                aimedAt = anchor
                // Its page still sliding or fading in: where the page will rest. Its page still: where
                // the page is — which is its rest, unless the page stopped a few dp short of it, and
                // the element must land where the page shows it. A page still but far from its rest
                // has not set off yet: its rest it is.
                val pageOffset = anchor.pageOffset(host, pagesOrigin)
                val pageStill = lastPageOffset?.let { (pageOffset - it).getDistance() < StillPx } == true
                lastPageOffset = pageOffset
                val arrived = pageStill && pageOffset.getDistance() <= jumpPx * StuckJumps
                target = if (arrived) rest.translate(pageOffset) else rest
                // It rests once its page does: before, the page is still moving, and the element
                // would move with it the moment it landed.
                landsOn = anchor.takeIf { arrived }
            }
            is Aim.Between -> {
                val from = aim.from.restBounds(host, pagesOrigin) ?: return
                val to = aim.to.restBounds(host, pagesOrigin) ?: return
                target = lerp(from, to, aim.progress)
                lookBetween(aim.from, aim.to)
                morphTarget = aim.progress
                if (underFinger) spring = springs.gesture
                aimedAt = aim.home
                scrolled = null
                landsOn = null
            }
            is Aim.Follow -> {
                target = aim.anchor.actualBounds(host) ?: return
                lookToward(aim.anchor)
                morphTarget = 1f
                underFinger = false
                scrolled = null
                landsOn = aim.anchor
            }
            Aim.Stay -> {
                // In the air with no place left to go: it rests on the end there is, which draws it if it can.
                if (home == null) home = anchors.maxByOrNull { it.order }
                return
            }
        }

        fadeWith(aim, dtNanos, durationScale)
        if (durationScale == 0f) {
            body.jumpTo(target, morphTarget)
        } else {
            body.step((dtNanos / durationScale).toLong(), target, morphTarget, spring, springs.effects)
        }
        // Landing: on its target and still, so the anchor draws it where it already is.
        if (landsOn != null && landsOn.canLand() && body.isAtRest(target, morphTarget)) home = landsOn
    }

    /** Off [from], drawn at [at], and still. */
    private fun takeOff(from: FlightAnchor, at: Rect) {
        body.snapTo(at)
        lookFrom = from
        lookTo = from
        body.morph = 1f
        body.morphVelocity = 0f
        fade = 1f
        fadeFrom = null
        underFinger = false
        scrolled = null
        lastPageOffset = null
        home = null
    }

    /**
     * The page it rests on has moved to another scene in this very composition — a list alone, now
     * beside the page it opened — while [at] is where the eye has the element. With another end to go
     * to on the [current] pages it takes off from there: a frame later it would be wherever the
     * arriving scene has got to.
     */
    fun leaveFrom(at: Rect, current: Set<Any>) {
        val resting = home ?: return
        if (anchors.any { it !== resting && it.stands(current) } && resting.canLeave()) {
            takeOff(resting, at)
            trail = null
        }
    }

    /**
     * Going home to a page that is leaving, it leaves with it: drawn in the air it is over the page on
     * top, and it would stay there, opaque, until it lands. From all there is of it, whatever the page's
     * own fade had reached, down to nothing together with the page. Called back on top, it recovers.
     */
    private fun fadeWith(aim: Aim, dtNanos: Long, durationScale: Float) {
        val shown = (aim as? Aim.Follow)?.anchor?.pageShown()
        if (shown != null) {
            val from = fadeFrom ?: shown.coerceAtLeast(MinFadeFrom).also { fadeFrom = it }
            fade = minOf(fade, (shown / from).coerceIn(0f, 1f))
        } else {
            fadeFrom = null
            fade = if (durationScale == 0f) 1f else (fade + dtNanos / durationScale / RecoverNanos).coerceAtMost(1f)
        }
    }

    /**
     * The target moving under the flight. What carries on from the frame before is carried one to
     * one — a list scrolling, something turning — so the element rides it the same frame and lands on
     * it even while it moves. What does not is the spring's: a layout that jumps (a banner appearing
     * above) moves only the target, and the element gets there smoothly.
     */
    private fun carry(anchor: FlightAnchor, target: Rect, jumpPx: Float) {
        val scroll = anchor.scrollOffset()
        if (scrolled === anchor) {
            val (carried, drift) = carriedSince(target.center, scroll, jumpPx)
            body.translate(carried)
            lastDrift = drift
        } else {
            lastDrift = Offset.Zero
        }
        scrolled = anchor
        lastTarget = target.center
        lastScroll = scroll
    }

    /**
     * How far the target has carried the element since the last step — the scroll, and its own motion
     * if that goes on from the frame before — and that motion of its own, for the next frame to be
     * compared with. A jump carries nothing but the scroll.
     */
    private fun carriedSince(target: Offset, scroll: Offset, jumpPx: Float): Pair<Offset, Offset> {
        val byScroll = scroll - lastScroll
        val drift = target - lastTarget - byScroll
        return if ((drift - lastDrift).getDistance() <= jumpPx) (byScroll + drift) to drift else byScroll to Offset.Zero
    }

    /**
     * Where to draw it this frame. The step ran before this frame's layout, so a target that has moved
     * since has carried the element a frame further: drawn there, it is where the anchor will draw it
     * the frame it lands, rather than a frame behind.
     */
    private fun drawnBody(host: LayoutCoordinates, pagesOrigin: Offset, jumpPx: Float): Rect {
        val bounds = body.bounds
        val anchor = scrolled?.takeIf { it === aimedAt } ?: return bounds
        val target = anchor.restBounds(host, pagesOrigin) ?: return bounds
        return bounds.translate(carriedSince(target.center, anchor.scrollOffset(), jumpPx).first)
    }

    /** Going to [anchor]: the look turns towards its, from the look there is now. */
    private fun lookToward(anchor: FlightAnchor) {
        if (anchor === lookTo) return
        if (anchor === lookFrom) {
            // Turning round: the same cross-fade, run back.
            lookFrom = lookTo
            lookTo = anchor
            body.morph = 1f - body.morph
            body.morphVelocity = -body.morphVelocity
            return
        }
        lookFrom = if (body.morph >= 0.5f) lookTo else lookFrom
        lookTo = anchor
        body.morph = 0f
        body.morphVelocity = 0f
    }

    /** In a hand the look goes from one end's to the other's, as the place does. */
    private fun lookBetween(top: FlightAnchor, back: FlightAnchor) {
        if (lookFrom === top && lookTo === back) return
        if (lookFrom === back && lookTo === top) {
            lookFrom = top
            lookTo = back
            body.morph = 1f - body.morph
            body.morphVelocity = -body.morphVelocity
            return
        }
        val showing = if (body.morph >= 0.5f) lookTo else lookFrom
        lookFrom = top
        lookTo = back
        body.morph = if (showing === back) 1f else 0f
        body.morphVelocity = 0f
    }

    fun DrawScope.draw(host: LayoutCoordinates, pagesOrigin: Offset, jumpPx: Float) {
        if (home != null || fade <= 0f) return
        val paint = lookTo.paint ?: return
        val bounds = drawnBody(host, pagesOrigin, jumpPx)
        // Inset rather than moved: the paint's own size and centre are the element's, as a Canvas's
        // are at rest, so a `drawCircle(color)` lands where the element is. Nothing is clipped.
        val drawn = {
            inset(bounds.left, bounds.top, size.width - bounds.right, size.height - bounds.bottom) {
                with(paint) { paint(bounds.size, lookFrom.look, lookTo.look, body.morph) }
            }
        }
        if (fade >= 1f) {
            drawn()
        } else {
            // A layer, for a paint of several strokes to fade as one. Only here: a flight on its way draws straight.
            drawIntoCanvas { it.withSaveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = fade }, drawn) }
        }
    }

    fun drawnBounds(host: LayoutCoordinates, pagesOrigin: Offset, jumpPx: Float): Rect? =
        home?.let { return it.actualBounds(host) } ?: drawnBody(host, pagesOrigin, jumpPx)

    private companion object {
        /**
         * Of two places on top: the one drawn over the other — on a pane over the other's page, or on
         * the later of two panes over the same page — then the newer.
         */
        val Topmost: Comparator<FlightAnchor> = Comparator { a, b ->
            FlightPage.compareOnTop(a.page, b.page).takeIf { it != 0 } ?: a.order.compareTo(b.order)
        }

        /** A page that moved less than this since the frame before is still. */
        const val StillPx = 0.5f

        /** How far short of its rest, in jumps, a page can be stuck and still count as arrived. */
        const val StuckJumps = 4f

        const val NanosPerSecond = 1_000_000_000f

        /** Of a page all but gone: the fade measured from this, not from nothing. */
        const val MinFadeFrom = 0.001f

        /** From nothing back to opaque, when the page it was left to comes back on top. */
        const val RecoverNanos = 100_000_000f
    }
}
