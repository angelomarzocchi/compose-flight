# Changelog

## Unreleased

- **Fix**: an entry in two scenes at once — a list alone, then the list with a page beside it, from a
  `SceneStrategy` of yours — crashed the app with "Key … was used multiple times". It is now composed
  once, in the scene the navigation is going to, and moves there with its state, as in `NavDisplay`.
- **Fix**: an element with an end in a pane that does not start where the navigation does, the right-hand
  one of two, flew to the wrong place and never landed. When its page moves to another scene it takes off
  from where it is seen, and a screen that starts with both panes has it in place at once.
- **Fix**: an end inside something scaled (a card at the side of a carousel) was flown to at the size it is
  laid out, and changed size in one frame as it landed. It is now flown to at the size it is drawn.
- **Fix**: `DefaultPageMotion` goes by start and end, as it says: read from right to left it is mirrored.
- **New**: `PageMotion.forDirection(layoutDirection)`, for a motion of yours to do the same. It is the
  motion itself unless you say otherwise.
- **Fix**: under a back gesture the pages followed the finger a frame behind the elements. Together now.
- The Compose BOM comes as an `api` dependency, so an app without one compiles against the versions it runs on.
- The public API is written down in `flight/api/flight.api`, and CI fails when it changes unannounced.

## 1.2.1

- **Fix**: of two panes over the same page, the one composed later is on top, as it is drawn — and so is
  everything on it. An element with an end on a pane inside the first pane and one on the second went to
  the inner pane, because it was more panes up, and stayed under the second: it now goes to the second,
  and flies back to the inner pane as that one closes.
- **Fix**: back closes the pane on top. A pane opened inside another one registered its back after the
  panes composed beside that one, so back closed it even with a pane open over it; now a pane open over
  another on the same page answers first.

## 1.2.0

- **New**: `FlightPane` and `FlightPaneState` — a layer that comes and goes over a page without the back
  stack knowing: a panel beside the page, a sheet over it, with the page under it still composed and
  alive. It has a presence on a spring, like a page: `open()` and `close()` turn it round from where it
  is, at the speed it has. A finger can take it (`hold`, `dragTo`, `release` with the finger's speed),
  `nudge` shows a closed one for a moment, and back closes an open one predictively, the presence
  following the gesture. To Flight a pane is a page on top of its page: an element with one end on the
  pane and one under it flies between the two as the pane opens and closes, and hangs between them, as
  far along as the pane is, while a hand holds it.
- **New**: `FlightAnchor.canLeave`. An end can keep its element until what the screen draws over it is
  out of the way: in the air the element is drawn over the screen, so controls on a picture would vanish
  the frame it takes off. The mirror of `canLand`.
- **New**: `FlightLayer.Local`. Flights drawn by a `FlightOverlay` the screen places among its own
  layers — over a pane that slides in, under the sheet that opens above it — rather than over everything.
- A screen composed with its pane already in place (come back to, or restored) has the element on the
  pane from the first frame, rather than flying there.

## 1.1.1

- JitPack builds the library again: use this version. 1.1.0 was tagged but never built, so it cannot be installed.

## 1.1.0

- **New**: `FlightAnchor.canLand`. An end that is itself fading can keep the element in the air, drawn
  whole, until it can show it: landed there, the element would fade with it, or vanish.
- **Fix**: an end going away while its element flies no longer doubles the element's light. The cross-fade
  was left halfway between two looks that were now the same one, so `RecordedPaint` added a recording to
  itself until the element landed.
- **New**: `RecordedPaint(overflow = true)`, for ends that draw outside their box.
- **Fix**: `RecordedPaint` cross-fades without a dip: the two ends are added rather than laid over each
  other, so what is the same at both keeps its colour all the way.
- **New**: `FlightAnchor.hasOtherEnd()`, to keep an element that will fly out of its screen's fade.
- **New**: `recordedFlightAnchor(anchor, spill)`. With `RecordedPaint(overflow = true)`, what an end draws
  outside its box is no longer cut while the ends cross-fade (a border centred on the edge lost half its
  width, a glow disappeared): a recording drawn see-through passes through a layer of its own size, now
  `spill` larger. The cross-fade's own layer goes as far as that, instead of three times the element's size.
- **New**: `FlightAnchor.held`. Under a back gesture a held element stays with its screen, wherever the
  screen moves it, instead of hanging between the two pages; it takes off when the page changes, from
  where it is and at the speed it had. For a screen that drives the back gesture itself, with the
  element under the finger (drag a photo down to go back to the grid).
- **Fix**: an element going home to a page that is leaving fades with that page. Sent back to a list
  and tapped again straight away, an element on its way to the list was left in the air with nowhere
  on the new page to go, and stayed drawn over that page, opaque, for up to half a second until it
  landed on a page nobody could see any more.
- **Fix**: an element in the air with no place left to go rests on the end there is, rather than being
  drawn where it last was.

## 1.0.0

- First stable release. The API is the one of 0.2.0; from here on it follows semantic versioning.

## 0.2.0

- **Fix**: a tap on the page coming back is no longer taken by the page leaving. A page leaving the
  top but drawn over it — a pop, or a push sent back halfway — stayed on top for touches too until it
  was gone, so tapping the list again right after going back did nothing. Such a page is now laid out
  under every page and drawn in its place by a stand-in nothing can touch: it looks the same, and
  touches reach the page on top of the stack. Compose's `NavDisplay` still loses such a tap for up to a
  quarter of a second (`TapDuringPopTest`, in the README); Flight takes it from the first frame the
  list is on screen.
- **Fix**: a `FlightPaint` draws in the element's own bounds. Its `DrawScope` used to be the whole
  overlay, only moved to the element's corner, so `size` and `center` were the screen's: a
  `drawCircle(color)` with no centre — the README's own example — flew half a screen off the element
  and jumped onto it on landing. Paints that drew from the `size` parameter and the origin are
  unaffected.
- Side by side with Compose's shared elements: `CompareActivity` in the demo plays the same script on
  Flight and on `SharedTransitionLayout` + `NavDisplay`, recorded in the README.
- How light it is: `CostTest` counts what the script costs each engine's pages (compositions,
  measures, placements, draws) and runs in CI; `:benchmark` times it on a phone (stutters, frames,
  CPU per thread, memory), with a finger resting on the screen so that adaptive displays stay at their
  full rate. The script includes a quick swipe back with the element tapped again straight after.

## 0.1.1

- `FlightHostState.drawnBy(key)` is public, as `drawnBounds` already was: in a test, which page holds an
  element once a gesture is over, or `"air"` while it flies.

## 0.1.0

- First release: `FlightHost`, `FlightNavDisplay`, anchors, `FlightOverlay`, `PagePresence`.
