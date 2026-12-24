package dev.jbrio.lightcar

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CarAudioTest {

    @Test
    fun `chime is 16 bit mono pcm of the requested length`() {
        val chime = CarAudio.chime(durationMs = 320)
        assertEquals(48_000 * 320 / 1000 * 2, chime.size)
    }

    @Test
    fun `chime is audible but quiet and starts at zero`() {
        val chime = CarAudio.chime(durationMs = 100)
        val samples = chime.toPcm16Shorts()
        assertEquals(0, samples.first().toInt())
        assertTrue(samples.maxOf { kotlin.math.abs(it.toInt()) } in 1..8_000)
        assertTrue(kotlin.math.abs(samples.last().toInt()) < 500)
    }

    @Test
    fun `short conversion round trips little endian samples`() {
        val samples = shortArrayOf(0, 1, -1, 1234, -1234, Short.MAX_VALUE)
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { index, value ->
            bytes[index * 2] = (value.toInt() and 0xFF).toByte()
            bytes[index * 2 + 1] = ((value.toInt() shr 8) and 0xFF).toByte()
        }
        assertEquals(samples.toList(), bytes.toPcm16Shorts().toList())
    }
}
