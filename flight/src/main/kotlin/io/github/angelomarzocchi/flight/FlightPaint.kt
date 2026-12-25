package io.github.angelomarzocchi.flight

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.withSaveLayer
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first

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
