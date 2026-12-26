package dev.jbrio.lightcar.video

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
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

    @Test
    fun `reusable i420 conversion matches the allocating path on odd sizes`() {
        val width = 5
        val height = 3
        val pixels = IntArray(width * height) { index ->
            val r = (index * 47) and 0xFF
            val g = (index * 89 + 20) and 0xFF
            val b = (index * 131 + 60) and 0xFF
            0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
        }
        val expected = YuvConverter.argbToI420(pixels, width, height)
        val reusable = ByteArray(YuvConverter.frameSize(width, height))
        YuvConverter.argbToI420(pixels, width, height, reusable)
        assertContentEquals(expected, reusable)
    }

    @Test
    fun `nv12 conversion matches i420 planes and reuses its buffer`() {
        val width = 4
        val height = 4
        val pixels = IntArray(width * height) { index ->
            when (index % 4) {
                0 -> 0xFFFF0000.toInt()
                1 -> 0xFF00FF00.toInt()
                2 -> 0xFF0000FF.toInt()
                else -> 0xFFFFFFFF.toInt()
            }
        }
        val i420 = YuvConverter.argbToI420(pixels, width, height)
        val nv12 = YuvConverter.argbToNv12(pixels, width, height)
        val ySize = width * height
        val uvSize = (width + 1) / 2 * ((height + 1) / 2)
        for (i in 0 until ySize) assertEquals(i420[i], nv12[i], "Y byte $i")
        for (i in 0 until uvSize) {
            assertEquals(i420[ySize + i], nv12[ySize + i * 2], "U byte $i")
            assertEquals(i420[ySize + uvSize + i], nv12[ySize + i * 2 + 1], "V byte $i")
        }
        val reusable = ByteArray(YuvConverter.frameSize(width, height))
        YuvConverter.argbToNv12(pixels, width, height, reusable)
        assertContentEquals(nv12, reusable)
    }

    @Test
    fun `i420 to nv12 can reuse its output buffer`() {
        val i420 = byteArrayOf(1, 2, 3, 4, 10, 20)
        val out = ByteArray(6)
        YuvConverter.i420ToNv12(i420, 2, 2, out)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 10, 20), out.toList())
    }
}

