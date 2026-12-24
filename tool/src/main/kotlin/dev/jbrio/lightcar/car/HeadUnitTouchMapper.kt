package dev.jbrio.lightcar.car

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Maps raw head-unit touch coordinates into the selected projection frame.
 *
 * The head unit reports touches in its own touch panel resolution covering the
 * visible area of the video (the frame minus [ProjectionLayout] margins). Our
 * hit-testing works in full frame pixels, so scale into the visible rectangle
 * and add the margins, like AARE's TouchMapper.
 */
class HeadUnitTouchMapper(
    touchWidth: Int,
    touchHeight: Int,
    private val layout: ProjectionLayout,
) {
    private val visW = layout.visibleWidth.coerceAtLeast(1)
    private val visH = layout.visibleHeight.coerceAtLeast(1)
    private val declX = touchWidth
    private val declY = touchHeight

    /**
     * A panel larger than the visible area but with the same aspect ratio is
     * actually reporting visible-area pixels (e.g. Ford SYNC 4), so it must not
     * be scaled twice.
     */
    private val visiblePixels = touchWidth > visW && touchHeight > visH &&
        aspectClose(touchWidth, touchHeight, visW, visH)

    private var srcX = if (visiblePixels) visW else if (touchWidth > 0) touchWidth else visW
    private var srcY = if (visiblePixels) visH else if (touchHeight > 0) touchHeight else visH

    fun map(x: Int, y: Int): Pair<Int, Int> {
        // A coordinate past the declared panel means the declared panel was
        // too small; fall back to the visible area for that axis.
        if (declX > 0 && srcX == declX && x > declX) srcX = visW
        if (declY > 0 && srcY == declY && y > declY) srcY = visH
        val fx = x * (visW.toFloat() / srcX) + layout.marginLeft
        val fy = y * (visH.toFloat() / srcY) + layout.marginTop
        return fx.roundToInt().coerceIn(layout.marginLeft, layout.marginLeft + visW) to
            fy.roundToInt().coerceIn(layout.marginTop, layout.marginTop + visH)
    }

    val panelWidth: Int get() = srcX
    val panelHeight: Int get() = srcY

    private fun aspectClose(aw: Int, ah: Int, bw: Int, bh: Int): Boolean {
        val a = aw.toFloat() / ah
        val b = bw.toFloat() / bh
        return abs(a - b) <= 0.01f * b
    }
}
