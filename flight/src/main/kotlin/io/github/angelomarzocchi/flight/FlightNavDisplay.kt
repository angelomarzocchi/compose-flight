package io.github.angelomarzocchi.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SceneInfo
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberSceneState
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import java.util.concurrent.atomic.AtomicLong

/**
 * A drop-in for Navigation 3's `NavDisplay` whose pages are presences on springs, and which tells a
 * [FlightHost] what the navigation knows: which pages are on screen, which are behind them, and the
 * back gesture as it happens.
 *
 * The pieces and their order are `NavDisplay`'s own (the `backStack` and `entries` overloads): the
 * entries decorated, the scenes worked out, the gesture state, the back handler. Owning the gesture
 * state is the point — the `backStack` overload keeps it to itself. The pages are presences on
 * springs rather than `NavDisplay`'s transitions, which cannot be interrupted: here, going back
 * halfway through a push turns the pages round from where they are, at the speed they have.
 *
 * Every page is also wrapped so that an anchor on it knows which page it is on, where that page is,
 * and whether it has finished arriving. Put a [FlightHost] round it for elements to fly; without one
 * it is just a navigation display with interruptible page motion.
 *
 * @param backStack the back stack, as for `NavDisplay`. Must not be empty.
 * @param onBack pops the stack: by default, the last entry of a [MutableList].
 * @param entryDecorators decorators for the entries, as for `NavDisplay`.
 * @param sceneStrategies how entries are grouped into scenes, as for `NavDisplay`.
 * @param pageMotion how a change of page moves, asked once per change.
 * @param gestureMotion how the pages move under a predictive back gesture.
 * @param entryProvider the content of each key, as for `NavDisplay`.
 */
@Composable
public fun <T : Any> FlightNavDisplay(
    backStack: List<T>,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {
        if (backStack is MutableList<T>) {
            backStack.removeLastOrNull()
        }
    },
    entryDecorators: List<NavEntryDecorator<T>> = listOf(rememberSaveableStateHolderNavEntryDecorator()),
    sceneStrategies: List<SceneStrategy<T>> = listOf(SinglePaneSceneStrategy()),
    pageMotion: () -> PageMotion = { DefaultPageMotion },
    gestureMotion: PageMotion = DefaultPageMotion,
    entryProvider: (key: T) -> NavEntry<T>,
) {
    require(backStack.isNotEmpty()) { "FlightNavDisplay backStack cannot be empty" }
    val host = LocalFlightHost.current
    // First, so the outermost: what the other decorators put on a page is on it too.
    val pages = remember { flightPages<T>() }
    val entries = rememberDecoratedNavEntries(
        backStack = backStack,
        entryDecorators = listOf(pages) + entryDecorators,
        entryProvider = entryProvider,
    )
    val sceneState = rememberSceneState(
        entries = entries,
        sceneStrategies = sceneStrategies,
        onBack = onBack,
    )
    val scene = sceneState.currentScene
    val gestureState = rememberNavigationEventState(
        currentInfo = SceneInfo(scene),
        backInfo = sceneState.previousScenes.map { SceneInfo(it) },
    )
    NavigationBackHandler(
        state = gestureState,
        isBackEnabled = scene.previousEntries.isNotEmpty(),
        onBackCompleted = {
            // NavDisplay's own guard: a stale `isBackEnabled` pops nothing rather than crashing.
            repeat(entries.size - scene.previousEntries.size) { onBack() }
        },
    )

    if (host != null) {
        val previous = sceneState.previousScenes.lastOrNull()
        SideEffect {
            val navigation = host.navigation
            val current = scene.entries.mapTo(HashSet()) { it.contentKey }
            if (current != navigation.current) host.wake()
            navigation.current = current
            navigation.back = previous?.entries?.mapTo(HashSet()) { it.contentKey } ?: emptySet()
            // As NavDisplay reads it: a gesture is a predictive back only with somewhere to go back to.
            navigation.gesture = {
                (gestureState.transitionState as? NavigationEventTransitionState.InProgress)
                    ?.takeIf { navigation.back.isNotEmpty() }
                    ?.latestEvent
                    ?.progress
            }
        }
    }

    PresenceDisplay(
        sceneState = sceneState,
        navigationEventState = gestureState,
        pageMotion = pageMotion,
        gestureMotion = gestureMotion,
        modifier = modifier.onPlaced { host?.restingPages = it },
    )
}

/**
 * A slide and a fade: the page coming to the top from half a width towards the start, the one
 * leaving going a whole width — towards the start on a push, the end on a pop.
 */
public val DefaultPageMotion: PageMotion = SlideAndFade(towardsStart = -1f)

private class SlideAndFade(private val towardsStart: Float) : PageMotion {
    override fun GraphicsLayerScope.place(presence: Float, arriving: Boolean, back: Boolean) {
        val width = size.width
        translationX = (1f - presence) * towardsStart * when {
            arriving -> width / 2f
            back -> -width
            else -> width
        }
        alpha = presence.coerceIn(0f, 1f)
    }

    override fun forDirection(layoutDirection: LayoutDirection): PageMotion =
        if (layoutDirection == LayoutDirection.Rtl) RightToLeft else DefaultPageMotion
}

private val RightToLeft = SlideAndFade(towardsStart = 1f)

/**
 * One page of the navigation, as Flight sees it: the entry's [key], and where its content is laid
 * out — inside the page's own slide, fade and scale. Whether a page has arrived is read from where
 * it is, frame to frame.
 */
@Stable
internal class FlightPage(val key: Any, val pane: FlightPaneState? = null, val parent: FlightPage? = null) {
    var coordinates: LayoutCoordinates? = null

    /**
     * Where the page rests, outside its own motion: a pane's own box. Null for the navigation's pages,
     * which rest where their [scene] has them.
     */
    var rest: LayoutCoordinates? = null

    /**
     * The box of the scene the page is in: a page that is one of two panes rests where its pane is, not
     * where the navigation is.
     */
    var scene: SceneBox? = null

    /** How much of the page is left, 0 to 1: its presence, for what is in the air on its behalf. */
    var shown: State<Float>? = null

    /** How many panes up from the navigation's pages: what is on a pane is over what is under it. */
    val depth: Int = if (pane == null) 0 else (parent?.depth ?: 0) + 1

    /**
     * When it was first composed. Of two panes over the same page, the one composed later is drawn over
     * the other, as a box draws its children — so long as both are always composed, which a pane is
     * meant to be: it shows and hides its content itself.
     */
    val born: Long = births.getAndIncrement()

    /** A pane whose back is on: back is its own, unless a pane open over it answers first. Snapshot state. */
    var takesBack: Boolean by mutableStateOf(false)

    /** On screen: a page, or a pane open over one that is. Reads snapshot state. */
    fun isUp(): Boolean = pane?.isOpen != false && parent?.isUp() != false

    /** On [other], or on a pane composed in it. */
    fun isIn(other: FlightPage): Boolean {
        var page: FlightPage? = this
        while (page != null) {
            if (page === other) return true
            page = page.parent
        }
        return false
    }

    /**
     * Under a pane open over it on the same navigation page, not inside it, that answers back: back is
     * that pane's. A pane composed
     * in another's content registers its back after the panes composed beside that one, and the last
     * registered answers first — whatever is drawn over it. Reads snapshot state.
     */
    fun isCovered(panes: Collection<FlightPage>): Boolean {
        val root = root()
        return panes.any {
            it !== this && it.takesBack && it.root() === root && it.isUp() && !it.isIn(this) && compareOnTop(it, this) > 0
        }
    }

    /** The navigation's page this one is over. */
    private fun root(): FlightPage = parent?.root() ?: this

    /** From the navigation's page down to this one. */
    private fun chain(): List<FlightPage> {
        val pages = ArrayList<FlightPage>(depth + 1)
        var page: FlightPage? = this
        while (page != null) {
            pages += page
            page = page.parent
        }
        pages.reverse()
        return pages
    }

    internal companion object {
        private val births = AtomicLong()

        /**
         * Which of two pages is drawn over the other: positive when [a] is, zero for the same page. A
         * pane is over the pages under it; of two panes over the same page — however many panes up
         * each one's anchor is — the one composed later; of pages of two navigation entries, the one
         * more panes up, as before.
         */
        fun compareOnTop(a: FlightPage?, b: FlightPage?): Int {
            if (a === b) return 0
            if (a == null || b == null) return (a?.depth ?: 0).compareTo(b?.depth ?: 0)
            val ofA = a.chain()
            val ofB = b.chain()
            if (ofA[0] !== ofB[0]) return a.depth.compareTo(b.depth)
            var i = 1
            while (i < ofA.size && i < ofB.size && ofA[i] === ofB[i]) i++
            // One is on a pane over the other's page: the pane is on top.
            if (i == ofA.size || i == ofB.size) return ofA.size.compareTo(ofB.size)
            // Two panes over the same page: the one drawn later.
            return ofA[i].born.compareTo(ofB[i].born)
        }
    }

    /**
     * On top, for an element to go to: one of the navigation's [current] pages, or a pane that is
     * open over one. Reads snapshot state.
     */
    fun stands(current: Set<Any>): Boolean =
        if (pane == null) key in current else pane.isOpen && parent?.stands(current) != false

    /** In a hand, over a page that is on top: its elements hang between it and what is under. */
    fun isHeld(current: Set<Any>): Boolean = pane?.isHeld == true && parent?.stands(current) != false

    /**
     * Where it rests, in the host's pixels: its own box, or its place in its scene, which fills the
     * navigation at [pagesOrigin].
     */
    fun origin(host: LayoutCoordinates, pagesOrigin: Offset): Offset {
        rest?.takeIf { it.isAttached }?.let { return host.localPositionOf(it, Offset.Zero) }
        val scene = scene?.coordinates?.takeIf { it.isAttached } ?: return pagesOrigin
        val own = coordinates?.takeIf { it.isAttached } ?: return pagesOrigin
        return pagesOrigin + scene.localPositionOf(own, Offset.Zero)
    }
}

/** The page an anchor is on; null outside a navigation entry, where an anchor is on no page. */
internal val LocalFlightPage = staticCompositionLocalOf<FlightPage?> { null }

/**
 * Wraps every page in a box that reports where the page's content is, and tells what is inside which
 * page it is on. The box passes its constraints through untouched: the page is laid out exactly as it
 * would be without it.
 *
 * An entry that is in two scenes on screen together is composed in one of them, and moves to the other
 * with all its state. Navigation 3 has a decorator of its own for it, told by `NavDisplay` which scene
 * has the entry through a local nobody else can reach: hence this one.
 */
private fun <T : Any> flightPages(): NavEntryDecorator<T> {
    val contents = HashMap<Any, @Composable (@Composable () -> Unit) -> Unit>()
    return NavEntryDecorator(onPop = { contents.remove(it) }) { entry ->
        if (entry.contentKey !in LocalEntriesElsewhere.current) {
            key(entry.contentKey) {
                // Remembered here too: a popped entry is still shown while its page leaves.
                val content = remember { contents.getOrPut(entry.contentKey) { movableContentOf { content -> content() } } }
                content { PageContent(entry) }
            }
        }
    }
}

@Composable
private fun PageContent(entry: NavEntry<*>) {
    val host = LocalFlightHost.current
    val page = remember(entry.contentKey) { FlightPage(entry.contentKey) }
    // The presence is PresenceDisplay's, already provided round the page.
    val shown = LocalPagePresence.current?.rememberShown()
    val scene = LocalSceneBox.current
    // On its way to another scene: where its elements are drawn is read now, before it is laid out there.
    val seen = remember(scene) { if (page.scene != null) host?.restingOn(page) else null }
    SideEffect {
        page.shown = shown
        if (page.scene !== scene) {
            page.scene = scene
            seen?.forEach { (flight, bounds) -> host?.leaveFrom(flight, bounds) }
        }
    }
    CompositionLocalProvider(LocalFlightPage provides page) {
        Box(Modifier.onPlaced { page.coordinates = it }, propagateMinConstraints = true) {
            entry.Content()
        }
    }
}
