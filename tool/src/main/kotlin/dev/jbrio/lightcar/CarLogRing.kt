package dev.jbrio.lightcar

import dev.jbrio.lightcar.car.CarLogLine

/**
 * Fixed-capacity ring of log lines. The backing array never reallocates; only
 * [snapshot] creates a list for collectors.
 */
internal class CarLogRing(private val capacity: Int) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val items = arrayOfNulls<CarLogLine>(capacity)
    private var start = 0
    private var count = 0

    val size: Int get() = count

    fun add(line: CarLogLine) {
        if (count < capacity) {
            items[(start + count) % capacity] = line
            count++
        } else {
            items[start] = line
            start = (start + 1) % capacity
        }
    }

    fun snapshot(): List<CarLogLine> {
        if (count == 0) return emptyList()
        val out = ArrayList<CarLogLine>(count)
        for (index in 0 until count) {
            out.add(items[(start + index) % capacity]!!)
        }
        return out
    }

    fun clear() {
        items.fill(null)
        start = 0
        count = 0
    }
}
