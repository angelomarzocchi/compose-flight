package io.github.angelomarzocchi.flight

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first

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
internal class ElementFlight(first: FlightAnchor) {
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
