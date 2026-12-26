package dev.jbrio.lightcar

import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.CarLogLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CarLogRingTest {
    private fun line(index: Int) = CarLogLine(index.toLong(), CarLogLevel.Info, "line $index")

    @Test
    fun `keeps lines in order below capacity`() {
        val ring = CarLogRing(3)
        ring.add(line(1))
        ring.add(line(2))

        assertEquals(2, ring.size)
        assertEquals(listOf("line 1", "line 2"), ring.snapshot().map { it.text })
    }

    @Test
    fun `drops the oldest line once full`() {
        val ring = CarLogRing(3)
        (1..5).forEach { ring.add(line(it)) }

        assertEquals(3, ring.size)
        assertEquals(listOf("line 3", "line 4", "line 5"), ring.snapshot().map { it.text })
    }

    @Test
    fun `clear empties the ring`() {
        val ring = CarLogRing(2)
        ring.add(line(1))
        ring.add(line(2))

        ring.clear()

        assertEquals(0, ring.size)
        assertTrue(ring.snapshot().isEmpty())
    }

    @Test
    fun `capacity must be positive`() {
        assertFailsWith<IllegalArgumentException> { CarLogRing(0) }
    }
}
