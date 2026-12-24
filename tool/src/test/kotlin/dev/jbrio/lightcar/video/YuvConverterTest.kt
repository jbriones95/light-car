package dev.jbrio.lightcar.video

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class YuvConverterTest {

    private fun assertNear(expected: Int, actual: Int, tolerance: Int, label: String = "") {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "$label expected $expected ± $tolerance but was $actual",
        )
    }

    private fun solid(color: Int, width: Int = 4, height: Int = 4): IntArray =
        IntArray(width * height) { color }

    @Test
    fun `white maps to full luma and neutral chroma`() {
        val i420 = YuvConverter.argbToI420(solid(0xFFFFFFFF.toInt()), 4, 4)
        assertNear(16 + 219, i420[0].toInt() and 0xFF, 3, "Y")
        assertNear(128, i420[16].toInt() and 0xFF, 3, "U")
        assertNear(128, i420[20].toInt() and 0xFF, 3, "V")
    }

    @Test
    fun `black maps to limited range black`() {
        val i420 = YuvConverter.argbToI420(solid(0xFF000000.toInt()), 4, 4)
        assertNear(16, i420[0].toInt() and 0xFF, 2, "Y")
        assertNear(128, i420[16].toInt() and 0xFF, 2, "U")
    }

    @Test
    fun `red has high v and low u`() {
        val i420 = YuvConverter.argbToI420(solid(0xFFFF0000.toInt(), 2, 2), 2, 2)
        val y = i420[0].toInt() and 0xFF
        val u = i420[4].toInt() and 0xFF
        val v = i420[5].toInt() and 0xFF
        assertTrue(y in 70..95, "red luma was $y")
        assertTrue(u in 80..100, "red u was $u")
        assertTrue(v in 225..250, "red v was $v")
    }

    @Test
    fun `nv12 interleaves uv`() {
        // 2x2 frame: Y=4 bytes, U=1, V=1
        val i420 = byteArrayOf(1, 2, 3, 4, 10, 20)
        val nv12 = YuvConverter.i420ToNv12(i420, 2, 2)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 10, 20), nv12.toList())
    }

    @Test
    fun `nv21 swaps the chroma order`() {
        val i420 = byteArrayOf(1, 2, 3, 4, 10, 20)
        val nv21 = YuvConverter.i420ToNv21(i420, 2, 2)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 20, 10), nv21.toList())
    }

    @Test
    fun `average luma is computed over the y plane`() {
        val i420 = ByteArray(2 * 2 + 1 * 1 * 2) { 0 }
        i420[0] = 100.toByte()
        i420[1] = 200.toByte()
        assertEquals(300 / 4, YuvConverter.averageLuma(i420, 2, 2))
    }
}

