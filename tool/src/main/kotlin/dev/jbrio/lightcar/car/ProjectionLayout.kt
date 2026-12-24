package dev.jbrio.lightcar.car

/**
 * Where the projection UI lives inside the video frame.
 *
 * A head unit can declare margins (rows/columns of the frame it does not
 * show) and content insets (areas inside the visible part covered by its own
 * UI, rounded corners or a status bar). AARE lays its UI out inside the
 * remaining content rectangle; Light Car does the same so the projected
 * screen is not clipped or hidden under the car's interface.
 */
data class ProjectionLayout(
    val width: Int,
    val height: Int,
    val marginLeft: Int,
    val marginTop: Int,
    val marginRight: Int,
    val marginBottom: Int,
    val insetLeft: Int = 0,
    val insetTop: Int = 0,
    val insetRight: Int = 0,
    val insetBottom: Int = 0,
) {
    val visibleWidth: Int get() = (width - marginLeft - marginRight).coerceAtLeast(1)
    val visibleHeight: Int get() = (height - marginTop - marginBottom).coerceAtLeast(1)
    val contentLeft: Int get() = marginLeft + insetLeft
    val contentTop: Int get() = marginTop + insetTop
    val contentWidth: Int get() = (width - contentLeft - marginRight - insetRight).coerceAtLeast(1)
    val contentHeight: Int get() = (height - contentTop - marginBottom - insetBottom).coerceAtLeast(1)

    fun describe(): String {
        val sides = "l$marginLeft t$marginTop r$marginRight b$marginBottom"
        val insetSides = "l$insetLeft t$insetTop r$insetRight b$insetBottom"
        val margins = if (marginLeft + marginTop + marginRight + marginBottom > 0) " margins $sides" else ""
        val insets = if (insetLeft + insetTop + insetRight + insetBottom > 0) " insets $insetSides" else ""
        return margins + insets
    }

    companion object {
        fun full(width: Int, height: Int): ProjectionLayout =
            ProjectionLayout(width, height, 0, 0, 0, 0)

        fun of(config: AaVideoConfig): ProjectionLayout {
            val (w, h) = AaMessages.videoResolutionSize(config.resolution)
            // AARE: explicit per-side UiConfig margins win over the legacy
            // width_margin/height_margin pair, otherwise both would be counted.
            val margins = config.uiMargins
            val insets = config.contentInsets ?: config.stableContentInsets
            return of(w, h, config.marginWidth, config.marginHeight, margins, insets)
        }

        fun of(
            width: Int,
            height: Int,
            widthMargin: Int,
            heightMargin: Int,
            margins: AaInsets?,
            insets: AaInsets?,
        ): ProjectionLayout {
            require(width > 0 && height > 0) { "invalid video size ${width}x$height" }
            val (ml, mr) = if (margins != null) {
                clampPair(width, margins.left, margins.right)
            } else {
                widthMargin.coerceIn(0, width - 1).let { it / 2 to it - it / 2 }
            }
            val (mt, mb) = if (margins != null) {
                clampPair(height, margins.top, margins.bottom)
            } else {
                heightMargin.coerceIn(0, height - 1).let { it / 2 to it - it / 2 }
            }
            val (il, ir) = clampPair(width - ml - mr, insets?.left ?: 0, insets?.right ?: 0)
            val (it, ib) = clampPair(height - mt - mb, insets?.top ?: 0, insets?.bottom ?: 0)
            return ProjectionLayout(width, height, ml, mt, mr, mb, il, it, ir, ib)
        }

        /** Two opposite sides clamped to >= 0, leaving at least one pixel between them. */
        private fun clampPair(total: Int, a: Int, b: Int): Pair<Int, Int> {
            val span = (total - 1).coerceAtLeast(0)
            val first = a.coerceIn(0, span)
            val second = b.coerceIn(0, (span - first).coerceAtLeast(0))
            return first to second
        }
    }
}
