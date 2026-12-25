package io.github.angelomarzocchi.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.flow.first

/**
 * A pane: a layer that comes and goes over a page without the back stack knowing — a panel beside
 * the page, a sheet over it. What a page is to [FlightNavDisplay], for what is not a destination:
 * the page under it stays composed and alive.
 *
 * It has a presence on a spring, 0 gone and 1 in place, like a page's. [open] and [close] change
 * where the spring is going, never the presence, so one called halfway through the other turns the
 * pane round from where it is, at the speed it has.
 *
 * A finger can take it: [hold], then [dragTo] for as long as the finger moves, then [release] with
 * the speed the finger had. While it is held, an element with one end on the pane and one under it
 * hangs between the two, as far along as the pane is — as it does between two pages under a back
 * gesture. Shown by [FlightPane], which also closes it on back, predictively.
 *
 * Reads of [presence], [isOpen], [isHeld], [isVisible] and [isSettled] are snapshot reads.
 *
 * @param open whether it starts in place.
 * @param spring the spring its presence moves on when no finger holds it.
 */
@Stable
public class FlightPaneState(open: Boolean = false, spring: FlightSpring = FlightPaneDefaults.Spring) {

    internal var spring: FlightSpring = spring

    private val value = SpringValue(if (open) 1f else 0f)

    /**
     * How much of the pane is there: 0 gone, 1 in place. It can go a little past either when it is
     * let go of fast, or on a spring that bounces.
     */
    public val presence: Float
        get() = value.value

    /** Where it is going: in place, or gone. True from the moment it is told, not once it arrives. */
    public var isOpen: Boolean by mutableStateOf(open)
        private set

    /** In a hand: a finger on it ([hold]), or a back gesture under way. */
    public var isHeld: Boolean by mutableStateOf(false)
        private set

    /** Something of it is on screen, or about to be: [FlightPane] composes its content while this holds. */
    public val isVisible: Boolean
        get() = isOpen || isHeld || !value.atRest || presence > 0f

    /** In place and still: it has arrived and nothing is moving it. */
    public val isSettled: Boolean
        get() = isOpen && !isHeld && value.atRest

    /** On the gesture's spring: a back gesture that found the pane still. */
    private var underFinger = false

    /** The hand is a back gesture's: the presence follows its progress on a spring. */
    private var backGesture = false

    /** The host whose flights look at this pane, to wake when it changes. */
    internal var host: FlightHostState? = null

    internal val loop = FrameLoop { isRestless() }

    /** Brings it in: from where it is, at the speed it has. */
    public fun open() {
        settle(open = true)
    }

    /** Sends it away: from where it is, at the speed it has. */
    public fun close() {
        settle(open = false)
    }

    /**
     * A finger takes it, where it is. Until [release] the presence is whatever [dragTo] says, and
     * [isOpen] stays as it was: a pane held is neither opening nor closing yet.
     */
    public fun hold() {
        if (backGesture) return
        isHeld = true
        value.velocity = 0f
        wake()
    }

    /** Under the finger: the presence is [presence], kept to 0..1. Nothing happens unless it is held. */
    public fun dragTo(presence: Float) {
        if (!isHeld || backGesture) return
        value.value = presence.coerceIn(0f, 1f)
    }

    /** Under the finger: the presence changes by [delta]. */
    public fun dragBy(delta: Float) {
        dragTo(presence + delta)
    }

    /**
     * The finger lets go: the pane goes [open] or away from where it is, at [velocity] — the
     * finger's, in presences per second (its pixels per second over the distance a whole presence
     * covers), positive towards open.
     */
    public fun release(open: Boolean, velocity: Float = 0f) {
        if (backGesture) return
        value.velocity = velocity
        settle(open)
    }

    /**
     * A push, at [velocity] presences per second, that changes nothing about where it is going: a
     * closed pane shows itself for a moment and goes back. An answer to a tap on its handle.
     */
    public fun nudge(velocity: Float) {
        if (isHeld) return
        value.push(velocity)
        wake()
    }

    private fun settle(open: Boolean) {
        backGesture = false
        underFinger = false
        isHeld = false
        isOpen = open
        value.aim(if (open) 1f else 0f)
        wake()
    }

    /** A back gesture begins or ends, as [FlightPane] sees it. Only what changes is applied. */
    internal fun backGesture(active: Boolean) {
        if (active && !backGesture && isOpen && !isHeld) {
            backGesture = true
            underFinger = value.isStill()
            isHeld = true
            wake()
        } else if (!active && backGesture) {
            // Let go without going back: it stays, from where the gesture left it. Gone back, [close]
            // has already said so.
            backGesture = false
            underFinger = false
            isHeld = false
            value.aim(if (isOpen) 1f else 0f)
            wake()
        }
    }

    /** On a finger there is nothing to step: the finger moves it. */
    internal fun isRestless(): Boolean =
        if (isHeld && !backGesture) false else backGesture || !value.atRest || !value.isStill()

    internal fun step(dtNanos: Long, durationScale: Float, backProgress: Float?) {
        if (isHeld && !backGesture) return
        if (backGesture && backProgress != null) value.aim(1f - backProgress.coerceIn(0f, 1f))
        value.step(dtNanos, durationScale, if (underFinger) FlightSpring.Gesture else spring)
    }

    private fun wake() {
        loop.wake()
        host?.wake()
    }
}

/** What a pane does unless told otherwise. */
public object FlightPaneDefaults {
    /** The pages' own spring: no bounce, so a pane that fills the screen stops at its edge. */
    public val Spring: FlightSpring = FlightSpring(
        androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
        androidx.compose.animation.core.Spring.StiffnessMediumLow,
    )

    /** A fade. */
    public val Motion: PageMotion = PageMotion { presence, _, _ -> alpha = presence.coerceIn(0f, 1f) }
}

/**
 * A [FlightPaneState] that survives recomposition, and whether it is open a configuration change
 * and process death too.
 */
@Composable
public fun rememberFlightPaneState(
    open: Boolean = false,
    spring: FlightSpring = FlightPaneDefaults.Spring,
): FlightPaneState {
    val state = rememberSaveable(saver = Saver(save = { it.isOpen }, restore = { FlightPaneState(it, spring) })) {
        FlightPaneState(open, spring)
    }
    SideEffect { state.spring = spring }
    return state
}

/**
 * Shows a pane: [content] laid out in [modifier]'s box, where the pane rests, and moved by [motion]
 * as its presence goes from 0 to 1 and back. The content is composed only while something of the
 * pane is there ([FlightPaneState.isVisible]).
 *
 * To Flight the pane is a page on top of the page it is composed in. An anchor inside [content] is on
 * the pane: while the pane is open its element flies there, from an anchor of the same key under it,
 * and back when it closes; while a hand holds the pane, the element hangs between the two. What is
 * inside reads the pane's presence from [LocalPagePresence].
 *
 * Back closes an open pane, predictively: under the gesture the presence follows the finger, and let
 * go it carries on at the speed the finger gave it. A back handler composed inside [content], or
 * after the pane, comes first, as always; and so does a pane open over this one — composed after it
 * beside it, or beside a pane it is in — even if this one registered its back later.
 *
 * @param motion how the content moves with the presence: a [PageMotion], asked with `arriving`
 *   true and `back` false whichever way the pane is going.
 * @param backEnabled whether back closes the pane while it is open.
 */
@Composable
public fun FlightPane(
    state: FlightPaneState,
    modifier: Modifier = Modifier,
    motion: PageMotion = FlightPaneDefaults.Motion,
    backEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val host = LocalFlightHost.current
    val parent = LocalFlightPage.current
    val page = remember(state, parent) { FlightPage(key = state, pane = state, parent = parent) }
    DisposableEffect(state, host) {
        state.host = host
        onDispose { if (state.host === host) state.host = null }
    }
    DisposableEffect(page, host) {
        host?.panes?.add(page)
        onDispose { host?.panes?.remove(page) }
    }
    SideEffect { page.takesBack = backEnabled }
    // A pane open over this one, beside it or beside a pane it is in, answers back first.
    val covered by remember(page, host) { derivedStateOf { host != null && page.isCovered(host.panes) } }

    // Without a dispatcher — a preview, a test of one composable — there is no back to answer.
    val gestureState = if (LocalNavigationEventDispatcherOwner.current != null) {
        val gesture = rememberNavigationEventState(currentInfo = PaneInfo, backInfo = listOf(PaneInfo))
        NavigationBackHandler(
            state = gesture,
            isBackEnabled = backEnabled && state.isOpen && !covered,
            onBackCompleted = { state.close() },
        )
        val inGesture by remember(gesture) {
            derivedStateOf { gesture.transitionState is NavigationEventTransitionState.InProgress }
        }
        // Read here, so that the gesture beginning or ending composes this again.
        val active = inGesture
        SideEffect { state.backGesture(active) }
        gesture
    } else {
        null
    }

    LaunchedEffect(state, gestureState) {
        state.loop.run { _, dtNanos, durationScale ->
            state.step(dtNanos, durationScale, gestureState?.progress())
        }
    }

    // Derived: the presence changes every frame, whether there is something to show does not.
    val visible by remember(state) { derivedStateOf { state.isVisible } }
    if (!visible) return
    val direction = LocalLayoutDirection.current
    val placed = remember(motion, direction) { motion.forDirection(direction) }
    val presence = remember(state) { PanePresence(state) }
    val shown = presence.rememberShown()
    SideEffect { page.shown = shown }
    CompositionLocalProvider(
        LocalFlightPage provides page,
        LocalPagePresence provides presence,
    ) {
        // Where it rests: outside the motion, which the box inside carries.
        Box(modifier.onPlaced { page.rest = it }, propagateMinConstraints = true) {
            Box(
                Modifier.graphicsLayer { with(placed) { place(state.presence, arriving = true, back = false) } },
                propagateMinConstraints = true,
            ) {
                // Each on a layer of its own: they change every frame, the content does not.
                Spacer(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer()
                        .drawBehind { with(placed) { under(state.presence, arriving = true, back = false) } },
                )
                Box(Modifier.onPlaced { page.coordinates = it }, propagateMinConstraints = true) {
                    content()
                }
                Spacer(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer()
                        .drawBehind { with(placed) { over(state.presence, arriving = true, back = false) } },
                )
            }
        }
    }
}

/** Back from a pane goes nowhere the navigation knows: one info for where it is and where it goes. */
private object PaneInfo : NavigationEventInfo()

private class PanePresence(private val state: FlightPaneState) : PagePresence {
    override val isSettled: Boolean
        get() = state.isSettled

    @Composable
    override fun rememberShown(): State<Float> = remember(state) { derivedStateOf { state.presence.coerceIn(0f, 1f) } }
}
