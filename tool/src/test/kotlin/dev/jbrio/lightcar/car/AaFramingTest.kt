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
            assembled = assembler.append(frame.header, frame.payload)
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
}
