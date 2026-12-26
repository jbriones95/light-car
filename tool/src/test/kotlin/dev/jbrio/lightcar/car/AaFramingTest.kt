package dev.jbrio.lightcar.car

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AaFramingTest {

    private fun toBytes(frames: List<AaFrame>): ByteArray {
        val out = ByteArrayOutputStream()
        frames.forEach { AaFraming.writeFrame(out, it) }
        return out.toByteArray()
    }

    @Test
    fun `small payload becomes one bulk frame`() {
        val payload = "hello android auto".toByteArray()
        val frames = AaFraming.encode(
            channelId = AaChannel.CONTROL,
            messageType = AaMessageType.SPECIFIC,
            encryption = AaEncryption.PLAIN,
            payload = payload,
        )
        assertEquals(1, frames.size)
        val frame = frames.single()
        assertEquals(AaFrameType.BULK, frame.header.frameType)
        assertEquals(AaMessageType.SPECIFIC, frame.header.messageType)
        assertEquals(AaEncryption.PLAIN, frame.header.encryption)
        assertContentEquals(payload, frame.payload)
        assertNull(frame.totalSize)
    }

    @Test
    fun `large payload splits and reassembles`() {
        val payload = ByteArray(40_000) { (it % 251).toByte() }
        val frames = AaFraming.encode(
            channelId = AaChannel.VIDEO,
            messageType = AaMessageType.SPECIFIC,
            encryption = AaEncryption.PLAIN,
            payload = payload,
        )
        assertEquals(3, frames.size)
        assertEquals(AaFrameType.FIRST, frames[0].header.frameType)
        assertEquals(40_000, frames[0].totalSize)
        assertEquals(AaFrameType.MIDDLE, frames[1].header.frameType)
        assertEquals(AaFrameType.LAST, frames[2].header.frameType)

        val reader = AaFrameReader(ByteArrayInputStream(toBytes(frames)))
        val assembler = AaMessageAssembler()
        var assembled: AssembledMessage? = null
        while (assembled == null) {
            val frame = assertNotNull(reader.readFrame())
            assertEquals(AaChannel.VIDEO, frame.header.channelId)
            assembled = assembler.append(frame.header, frame.payload, frame.totalSize)
        }
        assertContentEquals(payload, assembled.payload)
    }

    @Test
    fun `encryption is applied per frame`() {
        val payload = ByteArray(33_000) { it.toByte() }
        val seen = mutableListOf<Int>()
        val cipher: (ByteArray) -> ByteArray = { chunk ->
            seen += chunk.size
            chunk.reversedArray()
        }
        val frames = AaFraming.encode(
            channelId = AaChannel.MEDIA_AUDIO,
            messageType = AaMessageType.SPECIFIC,
            encryption = AaEncryption.ENCRYPTED,
            payload = payload,
            encrypt = cipher,
        )
        assertEquals(listOf(16_091, 16_091, 818), seen)
        assertEquals(AaEncryption.ENCRYPTED, frames[0].header.encryption)
        assertContentEquals(
            payload.copyOfRange(0, AaFraming.MAX_FRAME_PAYLOAD).reversedArray(),
            frames[0].payload,
        )
    }

    @Test
    fun `encrypted frame requires a cipher`() {
        assertFailsWith<IllegalArgumentException> {
            AaFraming.encode(
                channelId = 1,
                messageType = AaMessageType.SPECIFIC,
                encryption = AaEncryption.ENCRYPTED,
                payload = byteArrayOf(1),
            )
        }
    }

    @Test
    fun `header flags round trip`() {
        val header = AaFrameHeader(3, AaFrameType.FIRST, AaMessageType.CONTROL, AaEncryption.ENCRYPTED)
        val parsed = AaFrameHeader.parse(header.channelId, header.flags())
        assertEquals(header, parsed)
        // FIRST=1, CONTROL=4, ENCRYPTED=8
        assertEquals(13, header.flags())
    }

    @Test
    fun `truncated frame is rejected`() {
        val bytes = toBytes(
            AaFraming.encode(0, AaMessageType.SPECIFIC, AaEncryption.PLAIN, ByteArray(10))
        )
        assertFailsWith<java.io.EOFException> {
            AaFrameReader(ByteArrayInputStream(bytes.copyOfRange(0, bytes.size - 3))).readFrame()
        }
    }

    @Test
    fun `middle frame without first is rejected`() {
        val assembler = AaMessageAssembler()
        val header = AaFrameHeader(1, AaFrameType.MIDDLE, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        assertFailsWith<AaProtocolException> { assembler.append(header, byteArrayOf(1)) }
    }

    @Test
    fun `interleaved channel fragments are reassembled independently`() {
        val assembler = AaMessageAssembler()
        val a = AaFraming.encode(1, AaMessageType.SPECIFIC, AaEncryption.PLAIN, ByteArray(40_000) { (it % 251).toByte() })
        val b = AaFraming.encode(2, AaMessageType.SPECIFIC, AaEncryption.PLAIN, ByteArray(40_000) { (it % 239).toByte() })
        var aMessage: AssembledMessage? = null
        var bMessage: AssembledMessage? = null
        for (index in 0 until maxOf(a.size, b.size)) {
            a.getOrNull(index)?.let { frame ->
                aMessage = assembler.append(frame.header, frame.payload, frame.totalSize) ?: aMessage
            }
            b.getOrNull(index)?.let { frame ->
                bMessage = assembler.append(frame.header, frame.payload, frame.totalSize) ?: bMessage
            }
        }
        assertContentEquals(ByteArray(40_000) { (it % 251).toByte() }, assertNotNull(aMessage).payload)
        assertContentEquals(ByteArray(40_000) { (it % 239).toByte() }, assertNotNull(bMessage).payload)
    }

    @Test
    fun `bulk message leaves another channel partial message intact`() {
        val assembler = AaMessageAssembler()
        val first = AaFrameHeader(1, AaFrameType.FIRST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        val last = AaFrameHeader(1, AaFrameType.LAST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        val other = AaFrameHeader(2, AaFrameType.BULK, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        assertNull(assembler.append(first, byteArrayOf(1, 2), totalSize = 3))
        assertEquals(9, assertNotNull(assembler.append(other, byteArrayOf(9))).payload.single().toInt())
        assertContentEquals(byteArrayOf(1, 2, 3), assertNotNull(assembler.append(last, byteArrayOf(3))).payload)
    }

    @Test
    fun `a declared message larger than the limit is rejected`() {
        val assembler = AaMessageAssembler()
        val first = AaFrameHeader(1, AaFrameType.FIRST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        assertFailsWith<AaProtocolException> {
            assembler.append(first, byteArrayOf(1), totalSize = AaMessageAssembler.MAX_MESSAGE_SIZE + 1)
        }
    }

    @Test
    fun `fragments exceeding the declared size are rejected`() {
        val assembler = AaMessageAssembler()
        val first = AaFrameHeader(1, AaFrameType.FIRST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        val last = AaFrameHeader(1, AaFrameType.LAST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        assertNull(assembler.append(first, ByteArray(10), totalSize = 20))
        assertFailsWith<AaProtocolException> { assembler.append(last, ByteArray(11)) }
    }

    @Test
    fun `message ending before its declared size is rejected`() {
        val assembler = AaMessageAssembler()
        val first = AaFrameHeader(1, AaFrameType.FIRST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        val last = AaFrameHeader(1, AaFrameType.LAST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        assertNull(assembler.append(first, ByteArray(10), totalSize = 20))
        assertFailsWith<AaProtocolException> { assembler.append(last, ByteArray(5)) }
    }

    @Test
    fun `message without a declared size is still bounded`() {
        val assembler = AaMessageAssembler()
        val first = AaFrameHeader(1, AaFrameType.FIRST, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        val middle = AaFrameHeader(1, AaFrameType.MIDDLE, AaMessageType.SPECIFIC, AaEncryption.PLAIN)
        assertNull(assembler.append(first, ByteArray(AaMessageAssembler.MAX_MESSAGE_SIZE)))
        assertFailsWith<AaProtocolException> { assembler.append(middle, byteArrayOf(1)) }
    }
}
