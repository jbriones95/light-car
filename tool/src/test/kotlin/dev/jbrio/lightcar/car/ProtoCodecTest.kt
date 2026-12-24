package dev.jbrio.lightcar.car

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProtoCodecTest {

    @Test
    fun `round trips scalar and nested fields`() {
        val bytes = ProtoWriter().apply {
            int32(1, 7)
            string(2, "light car")
            bool(3, true)
            int64(4, 1234567890123L)
            message(5) {
                uint32(1, 48000)
                uint32(2, 16)
                uint32(3, 2)
            }
            int32(6, -42)
        }.toByteArray()

        val reader = ProtoReader(bytes)
        var a = 0
        var b = ""
        var c = false
        var d = 0L
        var sampleRate = 0
        var channels = 0
        var e = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> a = reader.readInt32()
                2 -> b = reader.readString()
                3 -> c = reader.readBool()
                4 -> d = reader.readInt64()
                5 -> {
                    val nested = reader.readMessage(tag)
                    while (nested.hasNext()) {
                        val nestedTag = nested.readTag()
                        when (nested.fieldNumber(nestedTag)) {
                            1 -> sampleRate = nested.readUInt32()
                            3 -> channels = nested.readUInt32()
                            else -> nested.skipField(nestedTag)
                        }
                    }
                }

                6 -> e = reader.readInt32()
                else -> reader.skipField(tag)
            }
        }
        assertEquals(7, a)
        assertEquals("light car", b)
        assertTrue(c)
        assertEquals(1234567890123L, d)
        assertEquals(48000, sampleRate)
        assertEquals(2, channels)
        assertEquals(-42, e)
    }

    @Test
    fun `negative int32 uses a ten byte varint`() {
        val bytes = ProtoWriter().apply { int32(1, -1) }.toByteArray()
        // tag (1 byte) + 10 byte sign-extended varint
        assertEquals(11, bytes.size)
        val reader = ProtoReader(bytes)
        val tag = reader.readTag()
        assertEquals(-1, reader.readInt32())
        assertFalse(reader.hasNext())
        assertEquals(1, ProtoReader(bytes).fieldNumber(tag))
    }

    @Test
    fun `unknown fields are skipped`() {
        val bytes = ProtoWriter().apply {
            string(9, "skip me")
            message(10) { int32(1, 1) }
            int32(1, 5)
        }.toByteArray()

        val reader = ProtoReader(bytes)
        var value = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            if (reader.fieldNumber(tag) == 1) value = reader.readInt32() else reader.skipField(tag)
        }
        assertEquals(5, value)
    }

    @Test
    fun `packed repeated values decode`() {
        val packed = ProtoWriter().apply {
            varint(3)
            varint(4)
            varint(5)
        }.toByteArray()
        val bytes = ProtoWriter().apply { bytes(1, packed) }.toByteArray()

        val reader = ProtoReader(bytes)
        val tag = reader.readTag()
        assertEquals(ProtoWriter.WIRE_LENGTH_DELIMITED, reader.wireType(tag))
        val inner = ProtoReader(reader.readBytes())
        val values = mutableListOf<Int>()
        while (inner.hasNext()) values += inner.readUInt32()
        assertEquals(listOf(3, 4, 5), values)
    }

    @Test
    fun `empty message round trips`() {
        assertContentEquals(ByteArray(0), ProtoWriter().apply { message(3) {} }.toByteArray().let { bytes ->
            val reader = ProtoReader(bytes)
            val tag = reader.readTag()
            reader.readMessage(tag).let { nested ->
                val out = java.io.ByteArrayOutputStream()
                while (nested.hasNext()) out.write(nested.readTag())
                out.toByteArray()
            }
        })
    }
}
