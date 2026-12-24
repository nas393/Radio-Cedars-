package com.mawja.radio

import kotlin.math.max
import kotlin.math.min

/** The sizes behind the car salon. Pure numbers, so any car screen shape can be checked without a car. */
object CarLayout {
    /** Where the room sits on the screen: its drawn size and its top-left corner. */
    class Room(val w: Float, val h: Float, val x: Float, val y: Float, val scrollX: Float, val scrollY: Float)

    /**
     * Fill the whole [sw]x[sh] screen with a [rw]x[rh] picture: no bars, never stretched.
     * A NaN scroll means "not moved yet": put the point ([fx], [fy], in % of the picture) at ([cx], [cy]) on the screen.
     */
    fun room(rw: Float, rh: Float, sw: Float, sh: Float, scrollX: Float, scrollY: Float, fx: Float, fy: Float, cx: Float, cy: Float): Room {
        val k = max(sw / rw, sh / rh)
        val w = max(sw, rw * k); val h = max(sh, rh * k)
        val sx = (if (scrollX.isNaN()) fx / 100 * w - cx else scrollX).coerceIn(0f, w - sw)
        val sy = (if (scrollY.isNaN()) fy / 100 * h - cy else scrollY).coerceIn(0f, h - sh)
        return Room(w, h, -sx, -sy, sx, sy)
    }

    /** Buttons and text grow on big screens and tighten in split screen. [vw] and [vh] are the free area in dp. */
    fun scale(vw: Float, vh: Float): Float = min(vw / 800f, vh / 440f).coerceIn(.85f, 1.5f)

    /** Lays pills out left to right, wrapping to new rows. A pill that would touch [bottom] is left out (null). */
    fun flow(widths: List<Float>, left: Float, top: Float, right: Float, bottom: Float, height: Float, gap: Float): List<Pair<Float, Float>?> {
        var x = left; var y = top
        return widths.map { w ->
            if (x > left && x + w > right) { x = left; y += height + gap }
            if (y + height > bottom) null else (x to y).also { x += w + gap }
        }
    }
}
