package io.github.angelomarzocchi.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.flow.first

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
    LaunchedEffect(state) { state.loop.run(state::step) }
    CompositionLocalProvider(LocalFlightHost provides state) {
        Box(modifier.onPlaced { state.coordinates = it }, propagateMinConstraints = true) {
            content()
            FlightOverlay(state, FlightLayer.Content, Modifier.matchParentSize())
        }
    }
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
