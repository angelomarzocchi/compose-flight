---
name: compose-flight
description: How to use the Flight library (io.github.angelomarzocchi.flight) for interruptible shared-element transitions in Jetpack Compose with Navigation 3. Load it before adding an element that flies between screens, before replacing SharedTransitionLayout / sharedElement / NavDisplay with Flight, before writing a FlightPaint, PageMotion, FlightPane (a panel or sheet over a page, dragged by a finger or closed by predictive back) or anything that reads LocalPagePresence, and when a flight jumps, blinks, lands in the wrong place or does not fly at all.
---

# Flight

Flight flies an element between two screens as a spring-driven object whose target is read from the
back stack. It replaces `SharedTransitionLayout` + `Modifier.sharedElement` + `NavDisplay`. Do not mix
the two systems on the same screens.

Package: `io.github.angelomarzocchi.flight`.
Gradle: `implementation("com.github.angelomarzocchi:compose-flight:<version>")` from
`https://jitpack.io`. minSdk 24, compileSdk 37.

## The three pieces — all three are required

1. **`FlightHost`** round the navigation. It runs the frame loop and draws elements in the air.
2. **`FlightNavDisplay`** instead of `NavDisplay`. Same parameters (`backStack`, `onBack`,
   `entryDecorators`, `sceneStrategies`, `entryProvider`) plus `pageMotion` / `gestureMotion`.
   It is what tells the host which page is on top and how far a back gesture has gone.
3. **An anchor on every screen** where the element appears, all with the **same key**.

```kotlin
FlightHost(Modifier.fillMaxSize()) {
    FlightNavDisplay(backStack = backStack, entryProvider = entryProvider {
        entry<ListKey> { ListScreen() }
        entry<DetailKey> { DetailScreen(it.id) }
    })
}
```

Without a `FlightHost` up the tree, `rememberFlightAnchor` returns null and every modifier that takes
the anchor is a no-op: the screen draws the element in place and nothing flies. That is the intended
behaviour in previews and screenshot tests, and the first thing to check when "nothing flies".

## Making an element fly

Choose one of the two ways to draw it in the air.

**A. Painted** — when you can draw the element with a few `DrawScope` calls (a circle, an avatar, a
shape). Sharp at every size.

```kotlin
val Dot = FlightPaint { size, from, to, morph ->
    val color = lerp(from as Color, to as Color, morph)
    drawCircle(color, radius = size.minDimension / 2f)
}

@Composable
fun Dot(id: String, color: Color, modifier: Modifier) {
    val anchor = rememberFlightAnchor(key = DotKey(id), paint = Dot)
    anchor?.look = color                 // what this end looks like; becomes `from`/`to`
    Canvas(modifier.flightAnchor(anchor).flightHole(anchor)) { drawCircle(color) }
}
```

- `flightAnchor(anchor)` marks where the element rests on this screen.
- `flightHole(anchor)` hides the screen's own drawing while the element is away. **Forget it and the
  element is drawn twice** during a flight.
- `look` can be anything (a `Color`, a data class); the paint casts it back. Set it every composition.
- `morph` goes 0→1 from `from`'s look to `to`'s; it turns back with the flight.

**B. Recorded** — when the element is the screen's own content at two sizes (a title, a row of
avatars, a chip). No paint code.

```kotlin
val anchor = rememberFlightAnchor(TitleKey(id), remember { RecordedPaint(single = false) })
Text(title, style = style, modifier = Modifier.recordedFlightAnchor(anchor))
```

`recordedFlightAnchor` does `flightAnchor` + `flightHole` + recording. `RecordedPaint(single = false)`
cross-fades the two ends' recordings as the size changes; `single = true` scales only the larger one.

## Rules that keep a flight correct

- **Keys**: the same key on both screens, and unique per element (`PlanetKey(id)`, not `"planet"`).
  Use data classes or strings; never a lambda or an object created in composition.
- **Paint stability**: create a `FlightPaint` once (top-level `val` or `remember`). A new paint object
  every composition is harmless but wasteful.
- **Anchors live inside pages**: an anchor must be composed inside a `FlightNavDisplay` entry to know
  which page it is on. An anchor outside any page (e.g. in an app bar) is allowed; it is where the
  element goes when no page on top has it — pair it with `FlightLayer.Chrome` (below).
- **Do not read `LocalNavAnimatedContentScope`** inside `FlightNavDisplay`: it does not exist and
  throws. For content that should fade/slide *with* its page, read
  `LocalPagePresence.current?.rememberShown()` (a `State<Float>` 0→1) and apply it in `graphicsLayer`.
- **`isSettled`**: `LocalPagePresence.current?.isSettled` is true once the page is on top and still —
  use it to start work that should wait for the transition (e.g. requesting focus).
- **Lazy lists**: anchors inside `LazyColumn` items work, including while the list scrolls; the flight
  rides the scroll. Give the item a stable `key`.
- **Two panes** (a `SceneStrategy` that puts a list beside its page): works as in `NavDisplay`. An entry in
  both the scene leaving and the one arriving is composed once, in the one the navigation is going to.
- **One layer per element**: every anchor of one key must use the same `FlightLayer`.

## Placement

- Inside a `Scaffold`, put `FlightHost` in the content slot (padded by the Scaffold's padding): flights
  then pass *under* the top bar, like the pages.
- For an element that lives in a bar and flies into a page (an avatar → profile), give its anchors
  `layer = FlightLayer.Chrome`, hold the `FlightHostState` yourself, and draw
  `FlightOverlay(state, FlightLayer.Chrome, Modifier.matchParentSize())` as the last child of the box
  that holds both the Scaffold and the host.

## Page motion

`pageMotion: () -> PageMotion` is asked once per change of page; `gestureMotion` is used under a
predictive back gesture. A `PageMotion` is a pure function of the page's presence (0 gone → 1 on top):

```kotlin
val Fade = PageMotion { presence, arriving, back -> alpha = presence.coerceIn(0f, 1f) }
```

`arriving`/`back` say how the current trip began and stay fixed if it is turned round. Clamp alpha:
the presence can overshoot 0..1 slightly. Override `under`/`over` to paint a backdrop or a veil inside
the page's layer, `forDirection` to give the mirror image on a right-to-left screen (`translationX` is always
towards the right; `DefaultPageMotion` already does it), and `covers = true` for a motion where the new page always grows over the old one.

## An element under the finger

To drag an element back to the previous page (a photo pulled down to its grid), drive a real back
gesture with a `DirectNavigationEventInput` added to the `navigationEventDispatcher`, so the page behind
is composed under it. Set `anchor.held = true` for the drag and move the element with a `graphicsLayer`
placed before `flightAnchor`, and after any `pointerInput` that reads the finger. It stays with the
screen, and takes off from where it is on `backCompleted()`. Pass a still `gestureMotion` for that
gesture, or the page's fade takes the element with it, and fade the screen's own background yourself.

## A pane: a layer over a page that is not a destination

For a panel that slides in beside a page, or a sheet over it, while the page underneath stays alive (a
camera preview, a player): a `FlightPane`. It is to a page what a page is to the back stack, with a
presence on a spring (0 gone, 1 in place).

```kotlin
val pane = rememberFlightPaneState()            // saved: open or closed
Box {
    PageContent()                               // has an anchor with key K
    FlightPane(pane, Modifier.fillMaxSize(), motion = SlideFromEnd) {
        PanelContent()                          // has an anchor with the same key K
    }
}
val SlideFromEnd = PageMotion { presence, _, _ -> translationX = size.width * (1f - presence.coerceIn(0f, 1f)) }
```

- `pane.open()` / `pane.close()`: the content is composed only while something of the pane is there.
  The element with an end on the pane and one under it flies between the two, and turns round with it.
- **Under a finger**: `pane.hold()` when the drag starts, `pane.dragTo(presence)` or `dragBy(delta)` as
  it moves, `pane.release(open = …, velocity = …)` when it ends — the velocity in presences per second
  (pixels per second over the distance a whole presence covers), positive towards open. While it is
  held the element hangs between its two ends, as far along as the pane is. Always release: put it in
  a `finally` if the gesture can be cancelled. `pane.nudge(velocity)` shows a closed pane for a moment.
- **Dragging the pane from inside its own content** (a finger on the panel pulls the panel): the content
  moves under the finger, and Compose (ui 1.12) does not deliver a move to a node whose position, as the
  node sees it, has not changed. The pane then gets every other event, follows the finger at half speed and
  reads its fling wrong. Set `ComposeUiFlags.isTriggerMoveEventsWhenLocationHasNotChangedEnabled = true`
  once at start-up (Compose's own fix, off by default in 1.12), move the pane by `positionChange()`, and
  measure the finger with `VelocityTracker.addPointerInputChange` from the down event on — never
  `addPosition(change.position)`, which on a moving node reads a fraction of the speed, or its opposite.
  A gesture that starts on what does not move (the page under the pane) has none of this.
- **Back** closes an open pane predictively; pass `backEnabled = false` to handle it yourself. A
  `BackHandler` composed inside the content, or after the pane, comes first when enabled; so does a
  pane open over this one on the same page, even one this pane's content composed later.
- **Several panes over one page**: compose them all, always, in the order they are drawn — a pane hides
  its own content when closed, so never put one in an `if`. Of two panes side by side, the one composed
  later is over the other, and so is a pane inside it: an element with an end on each goes to the later
  one, and back closes it first.
- **Never read `pane.presence` in composition**: it changes every frame. Read it in `graphicsLayer` or
  draw lambdas; in composition read `isOpen`, `isHeld`, or a `derivedStateOf { pane.isVisible }`.
- Everything that moves with the pane should be a function of its presence (the `motion`, a dimming, a
  handle), so that it reverses with it. What is inside reads it from `LocalPagePresence`.
- **Where the flight is drawn**: by default over everything (the host's overlay). For an element that
  must pass over the pane but under what the screen opens above it, give every anchor of the key
  `layer = FlightLayer.Local` and place
  `LocalFlightHost.current?.let { FlightOverlay(it, FlightLayer.Local, Modifier.fillMaxSize()) }`
  right after the pane.
- **Controls drawn over the element at rest** (an island on a picture) are covered the frame it takes
  off. Fade them out first and hold the element until they are gone:
  `anchor?.canLeave = { controlsAlpha.value <= 0.01f }`, and bring them back when `!anchor.isAway()`.

## Springs

Defaults are Material 3 Expressive's (`FlightSprings.Default`). To follow a theme's motion scheme:
`FlightSprings(spatial = FlightSpring.of(scheme.defaultSpatialSpec<Float>(), FlightSpring.Spatial), …)`
passed to `FlightHost(springs = …)`. With system animations off (`animator duration scale 0`) flights
jump to their target.

## Testing a flight

`FlightHostState` exposes `isInAir(key)`, `isFlying` and `drawnBounds(key)` (in the host's pixels).
Drive the clock by hand (`mainClock.autoAdvance = false`, `advanceTimeByFrame()`), record
`drawnBounds(key)!!.center` every frame, and assert continuity: the largest frame-to-frame change of
velocity of an interrupted flight should stay within ~2× that of an uninterrupted one. A flight takes
off within ~3 frames of the back stack changing (composition, layout of the new anchor, first step).

## Troubleshooting

| Symptom | Cause |
|---|---|
| Nothing flies | No `FlightHost` above, `NavDisplay` used instead of `FlightNavDisplay`, keys differ, or the key is null. |
| Element drawn twice mid-flight | Missing `flightHole` (or use `recordedFlightAnchor`). |
| Element blinks at take-off or landing | The paint draws differently from the screen at rest; draw the same thing, at the given `size`. |
| Lands a few pixels off its place | The anchor reports where its modifier sits in the chain: put `flightAnchor` after the modifiers that move or pad the element (`offset`, `padding`), so it measures the bounds that are actually drawn. |
| Crash reading `LocalNavAnimatedContentScope` | Use `LocalPagePresence`. |
| Element flies under the top bar but should be over it | Use `FlightLayer.Chrome` and a `FlightOverlay` outside the Scaffold. |
| Controls over the element vanish the frame it takes off | The element in the air is drawn over the screen. Fade them first and gate take-off with `canLeave`. |
| A `FlightLayer.Local` element disappears in flight | No `FlightOverlay(state, FlightLayer.Local)` composed, or two anchors of the key on different layers. |
| A pane dragged from its own content lags the finger, or a quick fling is not taken | Compose drops moves to a node that moves with the finger: see "Dragging the pane from inside its own content". |
| The screen recomposes every frame of a pane's motion | `pane.presence` (or `isVisible`) read in composition: read it in a draw lambda or through `derivedStateOf`. |
