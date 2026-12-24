package dev.jbrio.lightcar.car

import com.thelightphone.sdk.LightUsbAccessoryConnection
import com.thelightphone.sdk.isAndroidAuto
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UsbAaLinkTest {

    private class FakeAccessoryConnection(incoming: ByteArray) : LightUsbAccessoryConnection {
        private val input = ByteArrayInputStream(incoming)
        val outgoing = ByteArrayOutputStream()
        var closed = false

        override val inputStream: InputStream get() = input
        override val outputStream: OutputStream get() = outgoing

        override fun close() {
            closed = true
        }
    }

    private fun frameBytes(vararg frames: AaFrame): ByteArray {
        val out = ByteArrayOutputStream()
        frames.forEach { AaFraming.writeFrame(out, it) }
        return out.toByteArray()
    }

    @Test
    fun `reads frames from the accessory stream`() {
        val expected = AaFraming.encode(
            channelId = AaChannel.CONTROL,
            messageType = AaMessageType.SPECIFIC,
            encryption = AaEncryption.PLAIN,
            payload = byteArrayOf(0, 1, 2, 3),
        )
        val connection = FakeAccessoryConnection(frameBytes(*expected.toTypedArray()))
        val link = UsbAaLink(connection)

        val frame = assertNotNull(link.readFrame())
        assertEquals(AaChannel.CONTROL, frame.header.channelId)
        assertContentEquals(byteArrayOf(0, 1, 2, 3), frame.payload)
    }

    @Test
    fun `writes frames to the accessory stream`() {
        val connection = FakeAccessoryConnection(ByteArray(0))
        val link = UsbAaLink(connection)
        val frames = AaFraming.encode(
            channelId = AaChannel.VIDEO,
            messageType = AaMessageType.SPECIFIC,
            encryption = AaEncryption.PLAIN,
            payload = byteArrayOf(9, 8, 7),
        )
        link.writeFrames(frames)

        val reader = AaFrameReader(ByteArrayInputStream(connection.outgoing.toByteArray()))
        val written = assertNotNull(reader.readFrame())
        assertEquals(AaChannel.VIDEO, written.header.channelId)
        assertContentEquals(byteArrayOf(9, 8, 7), written.payload)
    }

    @Test
    fun `close closes the accessory connection`() {
        val connection = FakeAccessoryConnection(ByteArray(0))
        UsbAaLink(connection).close()
        assertTrue(connection.closed)
    }

    @Test
    fun `read errors report a disconnected accessory`() {
        val connection = object : LightUsbAccessoryConnection {
            override val inputStream: InputStream = object : InputStream() {
                override fun read(): Int = throw java.io.IOException("EIO")
            }
            override val outputStream: OutputStream = ByteArrayOutputStream()
            override fun close() = Unit
        }
        val error = assertFailsWith<AaProtocolException> { UsbAaLink(connection).readFrame() }
        assertEquals("USB accessory disconnected", error.message)
    }

    @Test
    fun `recognizes android auto accessory models`() {
        assertTrue(isAndroidAuto("Android Auto"))
        assertTrue(isAndroidAuto("Android Open Automotive Protocol"))
        assertFalse(isAndroidAuto("Android"))
        assertFalse(isAndroidAuto(null))
    }
}
