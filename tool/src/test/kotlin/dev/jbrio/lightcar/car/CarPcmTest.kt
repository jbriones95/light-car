package dev.jbrio.lightcar.car

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame

class CarPcmTest {
    @Test
    fun `same format passes through without copying`() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        assertSame(pcm, CarPcm.convert16(pcm, 48_000, 2, 48_000, 2))
    }

    @Test
    fun `mono chime duplicates into stereo`() {
        // Two mono frames: 0x0102 and 0x0304.
        val mono = byteArrayOf(0x02, 0x01, 0x04, 0x03)
        val stereo = CarPcm.convert16(mono, 48_000, 1, 48_000, 2)
        assertContentEquals(byteArrayOf(0x02, 0x01, 0x02, 0x01, 0x04, 0x03, 0x04, 0x03), stereo)
    }

    @Test
    fun `stereo capture downmixes to mono at the target rate`() {
        // 3 stereo frames at 48 kHz -> 1 mono frame at 16 kHz.
        val stereo = byteArrayOf(
            0x00, 0x04, 0x00, 0x02, // L=0x0400, R=0x0200 -> avg 0x0300
            0x00, 0x04, 0x00, 0x02,
            0x00, 0x04, 0x00, 0x02,
        )
        val mono = CarPcm.convert16(stereo, 48_000, 2, 16_000, 1)
        assertEquals(2, mono.size)
        assertContentEquals(byteArrayOf(0x00, 0x03), mono)
    }

    @Test
    fun `reusable converter reuses its output buffer`() {
        val converter = CarPcmConverter(48_000, 2, 16_000, 1)
        val stereo = byteArrayOf(
            0x00, 0x04, 0x00, 0x02,
            0x00, 0x04, 0x00, 0x02,
            0x00, 0x04, 0x00, 0x02,
        )
        val first = converter.convert(stereo, 0, stereo.size)
        val buffer = converter.buffer
        assertEquals(2, first)
        assertEquals(listOf<Byte>(0x00, 0x03), buffer.copyOf(first).toList())
        val second = converter.convert(stereo, 0, stereo.size)
        assertEquals(2, second)
        assertSame(buffer, converter.buffer)
    }
}
