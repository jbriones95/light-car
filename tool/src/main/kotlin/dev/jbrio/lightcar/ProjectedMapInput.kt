package dev.jbrio.lightcar

import dev.jbrio.lightcar.car.ProjectionLayout
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Normalized visible map rectangle (0..1 of the projected map frame). Light
 * Maps forwards it to Organic Maps with Framework.nativeSetVisibleRect so the
 * vehicle arrow and route are centered in the area not covered by Light Car's
 * guidance band and control bar, like Android Auto's onVisibleAreaChanged.
 */
data class MapViewport(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

fun navMapViewport(layout: ProjectionLayout): MapViewport {
    val m = projectionMetrics(layout)
    val width = layout.width.toFloat().coerceAtLeast(1f)
    val height = layout.height.toFloat().coerceAtLeast(1f)
    // The guidance band covers up to ~40.5% of content height (two-line title).
    // Use a slightly conservative value so the arrow stays below it.
    val band = m.contentHeight * 0.40f
    val left = (m.left / width).coerceIn(0f, 1f)
    val right = (m.right / width).coerceIn(left, 1f)
    val top = ((m.contentTop + band) / height).coerceIn(0f, 1f)
    val bottom = (m.tabTop / height).coerceIn(top, 1f)
    return MapViewport(left, top, right, bottom)
}

data class MapTouchPoint(val id: Int, val x: Float, val y: Float)

sealed interface MapGestureEvent {
    /** Normalized pan delta (fractions of the map frame). */
    data class Scroll(val dx: Float, val dy: Float) : MapGestureEvent

    /** Zoom factor (>1 = zoom in) and normalized focus point. */
    data class Scale(val factor: Float, val focusX: Float, val focusY: Float) : MapGestureEvent

    /** Double tap: recenter/follow the current position. */
    data object Locate : MapGestureEvent
}

/**
 * Light Car's map gesture recognizer, modelled on CoMaps/Organic Maps' car
 * SurfaceCallback (scroll/scale forwarded to the map engine). It works on
 * frame coordinates and only starts on the map page above the control bar.
 */
class ProjectedMapGesture {
    private data class Pointer(val x: Float, val y: Float)

    private val pointers = LinkedHashMap<Int, Pointer>()
    private var active = false
    private var moved = false
    private var accumX = 0f
    private var accumY = 0f
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    fun reset() {
        pointers.clear()
        active = false
        moved = false
        accumX = 0f
        accumY = 0f
    }

    fun onPress(pointerId: Int, x: Float, y: Float, timestampMs: Long, m: ProjectedMetrics): MapGestureEvent? {
        if (pointers.isEmpty()) {
            active = inMapArea(x, y, m)
            moved = false
            accumX = 0f
            accumY = 0f
            if (!active) return null
        }
        if (!active) return null
        pointers[pointerId] = Pointer(x, y)
        if (pointers.size != 1) return null
        val slop = (m.unit * 0.09f).coerceAtLeast(24f)
        val isDoubleTap = timestampMs - lastTapAt in 1..DOUBLE_TAP_MS &&
            hypot(x - lastTapX, y - lastTapY) <= slop
        if (isDoubleTap) {
            lastTapAt = 0L
            pointers.clear()
            active = false
            return MapGestureEvent.Locate
        }
        lastTapAt = timestampMs
        lastTapX = x
        lastTapY = y
        return null
    }

    fun onMove(points: List<MapTouchPoint>, m: ProjectedMetrics): List<MapGestureEvent> {
        if (!active || pointers.isEmpty()) return emptyList()
        val current = LinkedHashMap<Int, Pointer>()
        points.forEach { point ->
            if (pointers.containsKey(point.id)) current[point.id] = Pointer(point.x, point.y)
        }
        if (current.isEmpty()) return emptyList()
        val events = mutableListOf<MapGestureEvent>()
        if (current.size >= 2) {
            val ids = current.keys.take(2)
            val prev0 = pointers[ids[0]]
            val prev1 = pointers[ids[1]]
            val cur0 = current[ids[0]]
            val cur1 = current[ids[1]]
            if (prev0 != null && prev1 != null && cur0 != null && cur1 != null) {
                val previousDistance = hypot(prev1.x - prev0.x, prev1.y - prev0.y)
                val currentDistance = hypot(cur1.x - cur0.x, cur1.y - cur0.y)
                if (previousDistance > 1f && currentDistance > 1f) {
                    val factor = currentDistance / previousDistance
                    if (abs(factor - 1f) > 0.004f) {
                        moved = true
                        accumX = 0f
                        accumY = 0f
                        events += MapGestureEvent.Scale(
                            factor = factor.coerceIn(0.25f, 4f),
                            focusX = normalizeX((cur0.x + cur1.x) / 2f, m),
                            focusY = normalizeY((cur0.y + cur1.y) / 2f, m),
                        )
                    }
                }
            }
        } else {
            val id = current.keys.first()
            val previous = pointers[id]
            val currentPoint = current.getValue(id)
            if (previous != null) {
                accumX += currentPoint.x - previous.x
                accumY += currentPoint.y - previous.y
                val threshold = (m.unit * 0.025f).coerceAtLeast(2f)
                if (hypot(accumX, accumY) >= threshold) {
                    moved = true
                    val mapHeight = (m.tabBottom - m.contentTop).coerceAtLeast(1f)
                    events += MapGestureEvent.Scroll(
                        dx = accumX / m.usableWidth.coerceAtLeast(1f),
                        dy = accumY / mapHeight,
                    )
                    accumX = 0f
                    accumY = 0f
                }
            }
        }
        pointers.clear()
        pointers.putAll(current)
        return events
    }

    fun onRelease(pointerId: Int) {
        pointers.remove(pointerId)
        if (pointers.isEmpty()) {
            if (moved) lastTapAt = 0L
            active = false
            moved = false
            accumX = 0f
            accumY = 0f
        }
    }

    private fun inMapArea(x: Float, y: Float, m: ProjectedMetrics): Boolean =
        x >= m.contentLeft && x <= m.contentLeft + m.contentWidth &&
            y >= m.contentTop && y <= m.tabTop

    private fun normalizeX(x: Float, m: ProjectedMetrics): Float =
        ((x - m.left) / m.usableWidth.coerceAtLeast(1f)).coerceIn(0f, 1f)

    private fun normalizeY(y: Float, m: ProjectedMetrics): Float {
        val mapHeight = (m.tabBottom - m.contentTop).coerceAtLeast(1f)
        return ((y - m.contentTop) / mapHeight).coerceIn(0f, 1f)
    }

    companion object {
        const val DOUBLE_TAP_MS = 340L
    }
}
