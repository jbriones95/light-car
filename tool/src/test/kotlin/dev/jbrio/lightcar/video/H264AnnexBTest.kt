package dev.jbrio.lightcar.video

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class H264AnnexBTest {

    private fun avcc(vararg nals: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        nals.forEach { nal ->
            out.write(byteArrayOf(
                ((nal.size ushr 24) and 0xFF).toByte(),
                ((nal.size ushr 16) and 0xFF).toByte(),
                ((nal.size ushr 8) and 0xFF).toByte(),
                (nal.size and 0xFF).toByte(),
            ))
            out.write(nal)
        }
        return out.toByteArray()
    }

    @Test
    fun `converts length prefixed nals to annex b`() {
        val nal1 = byteArrayOf(0x67, 0x11, 0x22)
        val nal2 = byteArrayOf(0x68, 0x33)
        val result = H264AnnexB.normalize(avcc(nal1, nal2))
        assertContentEquals(
            byteArrayOf(0, 0, 0, 1, 0x67, 0x11, 0x22, 0, 0, 0, 1, 0x68, 0x33),
            result,
        )
    }

    @Test
    fun `leaves annex b untouched`() {
        val data = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3)
        assertContentEquals(data, H264AnnexB.normalize(data))
        val shortStart = byteArrayOf(0, 0, 1, 0x65, 1)
        assertContentEquals(shortStart, H264AnnexB.normalize(shortStart))
    }

    @Test
    fun `leaves malformed length prefixed data untouched`() {
        val data = byteArrayOf(0, 0, 0, 50, 1, 2, 3)
        assertContentEquals(data, H264AnnexB.normalize(data))
    }

    @Test
    fun `config is prepended only to idr frames`() {
        val config = byteArrayOf(0, 0, 0, 1, 0x67, 0x42)
        val idr = byteArrayOf(0, 0, 0, 1, 0x65, 0x01)
        val nonIdr = byteArrayOf(0, 0, 0, 1, 0x41, 0x01)
        assertContentEquals(config + idr, H264AnnexB.withConfig(config, idr))
        assertContentEquals(nonIdr, H264AnnexB.withConfig(config, nonIdr))
    }

    @Test
    fun `detects idr nals`() {
        assertTrue(H264AnnexB.isIdr(byteArrayOf(0, 0, 0, 1, 0x65, 0)))
        assertTrue(H264AnnexB.isIdr(byteArrayOf(0, 0, 1, 0x05)))
        assertFalse(H264AnnexB.isIdr(byteArrayOf(0, 0, 0, 1, 0x41, 0)))
    }

    @Test
    fun `combines csd buffers`() {
        val csd0 = byteArrayOf(0, 0, 0, 1, 0x67, 1)
        val csd1 = byteArrayOf(0, 0, 0, 1, 0x68, 2)
        assertContentEquals(csd0 + csd1, H264AnnexB.config(csd0, csd1))
        assertEquals(null, H264AnnexB.config(null, null))
    }
}
