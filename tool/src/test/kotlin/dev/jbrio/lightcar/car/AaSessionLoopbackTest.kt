package dev.jbrio.lightcar.car

import com.thelightphone.sdk.LightUsbAccessoryConnection
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * End-to-end tests of the phone-side session against a fake head unit that
 * speaks the head-unit side of the protocol (the same role OpenAuto plays),
 * over both TCP and the USB accessory link.
 */
class AaSessionLoopbackTest {

    private fun keyManager(): KeyManager {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        return AaTls.keyManagerFromPkcs12(stream.use { it.readBytes() })
    }

    private class Link(val input: InputStream, val output: OutputStream, val close: () -> Unit)

    private class FakeHeadUnit(
        name: String,
        private val forbidPhonePings: Boolean = false,
        private val clientKeyManager: KeyManager? = null,
        private val linkProvider: () -> Link,
    ) : Thread(name) {
        val videoFrame = CompletableFuture<CarVideoFrame>()
        val failure = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(1)

        override fun run() {
            var link: Link? = null
            try {
                link = linkProvider()
                serve(link.input, link.output)
            } catch (e: Throwable) {
                failure.set(e)
                videoFrame.completeExceptionally(e)
            } finally {
                runCatching { link?.close?.invoke() }
                done.countDown()
            }
        }

        private fun serve(input: InputStream, outputStream: OutputStream) {
            val reader = AaFrameReader(BufferedInputStream(input))
            val output = BufferedOutputStream(outputStream)
            val assembler = AaMessageAssembler()
            val tls = AaTls.client(AaTls.trustAllManager(), clientKeyManager)
            var postAuth = false

            fun send(channel: Int, type: AaMessageType, encrypted: Boolean, id: Int, body: ByteArray) {
                val payload = byteArrayOf((id ushr 8).toByte(), id.toByte()) + body
                val frames = AaFraming.encode(
                    channel,
                    type,
                    if (encrypted) AaEncryption.ENCRYPTED else AaEncryption.PLAIN,
                    payload,
                ) { chunk -> tls.encrypt(chunk) }
                AaFraming.writeFrames(output, frames)
            }

            fun read(): AssembledMessage {
                while (true) {
                    val frame = reader.readFrame() ?: error("unexpected EOF from the phone")
                    // Everything the phone sends after AUTH_COMPLETE must be encrypted.
                    if (postAuth && frame.header.encryption != AaEncryption.ENCRYPTED) {
                        throw AssertionError("phone sent a plaintext frame after authentication")
                    }
                    val payload = if (frame.header.encryption == AaEncryption.ENCRYPTED) {
                        tls.decrypt(frame.payload)
                    } else {
                        frame.payload
                    }
                    val message = assembler.append(frame.header, payload, frame.totalSize) ?: continue
                    if (forbidPhonePings && message.messageId() == AaControlId.PING_REQUEST) {
                        throw AssertionError("phone originated a ping on USB")
                    }
                    return message
                }
            }

            // Post-handshake records (TLS 1.3 session tickets) can still arrive
            // after the client considers its handshake done. Consume them until
            // the next real AA message shows up.
            fun readSkippingHandshake(): AssembledMessage {
                while (true) {
                    val message = read()
                    if (message.messageId() != AaControlId.SSL_HANDSHAKE) return message
                    val reply = tls.handshakeStep(message.body())
                    if (reply.isNotEmpty()) {
                        send(AaChannel.CONTROL, AaMessageType.SPECIFIC, false, AaControlId.SSL_HANDSHAKE, reply)
                    }
                }
            }

            send(AaChannel.CONTROL, AaMessageType.SPECIFIC, false, AaControlId.VERSION_REQUEST, byteArrayOf(0, 1, 0, 1))
            val versionResponse = read()
            assertEquals(AaControlId.VERSION_RESPONSE, versionResponse.messageId())
            assertEquals(1, ((versionResponse.body()[0].toInt() and 0xFF) shl 8) or (versionResponse.body()[1].toInt() and 0xFF))
            assertEquals(7, ((versionResponse.body()[2].toInt() and 0xFF) shl 8) or (versionResponse.body()[3].toInt() and 0xFF))

            var guard = 0
            var handshakeBytes = tls.handshakeStep(ByteArray(0))
            if (handshakeBytes.isNotEmpty()) {
                send(AaChannel.CONTROL, AaMessageType.SPECIFIC, false, AaControlId.SSL_HANDSHAKE, handshakeBytes)
            }
            while (!tls.handshakeComplete && guard++ < 50) {
                val message = read()
                assertEquals(AaControlId.SSL_HANDSHAKE, message.messageId())
                handshakeBytes = tls.handshakeStep(message.body())
                if (handshakeBytes.isNotEmpty()) {
                    send(AaChannel.CONTROL, AaMessageType.SPECIFIC, false, AaControlId.SSL_HANDSHAKE, handshakeBytes)
                }
            }
            check(tls.handshakeComplete) { "TLS handshake did not complete" }

            send(AaChannel.CONTROL, AaMessageType.SPECIFIC, false, AaControlId.AUTH_COMPLETE, AaMessages.authResponse(0))
            postAuth = true
            val discoveryRequest = readSkippingHandshake()
            assertEquals(AaControlId.SERVICE_DISCOVERY_REQUEST, discoveryRequest.messageId())
            assertEquals("Light Car", parseStringField(discoveryRequest.body(), 4))
            assertEquals("Light Phone 3", parseStringField(discoveryRequest.body(), 5))
            send(AaChannel.CONTROL, AaMessageType.SPECIFIC, true, AaControlId.SERVICE_DISCOVERY_RESPONSE, discoveryResponse())

            var dataSeen = false
            while (!dataSeen) {
                val message = readSkippingHandshake()
                when (message.messageId()) {
                    AaControlId.CHANNEL_OPEN_REQUEST -> {
                        val requestReader = ProtoReader(message.body())
                        var requestedChannel = -1
                        while (requestReader.hasNext()) {
                            val tag = requestReader.readTag()
                            if (requestReader.fieldNumber(tag) == 2) {
                                requestedChannel = requestReader.readUInt32()
                            } else {
                                requestReader.skipField(tag)
                            }
                        }
                        assertEquals(message.channelId, requestedChannel)
                        val response = ProtoWriter().apply { int32(1, AaEnums.STATUS_SUCCESS) }.toByteArray()
                        send(message.channelId, AaMessageType.CONTROL, true, AaControlId.CHANNEL_OPEN_RESPONSE, response)
                    }

                    AaMediaId.SETUP -> {
                        assertEquals(AaChannel.VIDEO, message.channelId)
                        val config = ProtoWriter().apply {
                            int32(1, AaEnums.CONFIG_READY)
                            uint32(2, 1)
                            int32(3, 0)
                        }.toByteArray()
                        send(message.channelId, AaMessageType.SPECIFIC, true, AaMediaId.CONFIG, config)
                    }

                    AaMediaId.VIDEO_FOCUS_REQUEST -> {
                        send(
                            message.channelId,
                            AaMessageType.SPECIFIC,
                            true,
                            AaMediaId.VIDEO_FOCUS_NOTIFICATION,
                            AaMessages.videoFocusNotification(AaEnums.FOCUS_PROJECTED),
                        )
                    }

                    AaControlId.AUDIO_FOCUS_REQUEST -> {
                        send(
                            AaChannel.CONTROL,
                            AaMessageType.SPECIFIC,
                            true,
                            AaControlId.AUDIO_FOCUS_RESPONSE,
                            AaMessages.audioFocusNotification(AaEnums.AUDIO_STATE_GAIN),
                        )
                    }

                    AaMediaId.DATA -> {
                        assertEquals(AaChannel.VIDEO, message.channelId)
                        val body = message.body()
                        var timestamp = 0L
                        for (i in 0 until 8) {
                            timestamp = (timestamp shl 8) or (body[i].toLong() and 0xFF)
                        }
                        videoFrame.complete(CarVideoFrame(timestamp, body.copyOfRange(8, body.size)))
                        dataSeen = true
                    }

                    else -> Unit
                }
            }

            // Keep reading while the session is alive so late messages (pings,
            // plaintext post-auth frames) are checked. Ends when the test closes
            // the link after its observation window.
            while (true) {
                try {
                    read()
                } catch (_: Exception) {
                    break
                }
            }
        }

        private fun parseStringField(body: ByteArray, field: Int): String? {
            val reader = ProtoReader(body)
            while (reader.hasNext()) {
                val tag = reader.readTag()
                if (reader.fieldNumber(tag) == field) return reader.readString() else reader.skipField(tag)
            }
            return null
        }

        private fun discoveryResponse(): ByteArray = ProtoWriter().apply {
            message(1) {
                uint32(1, AaChannel.VIDEO)
                message(3) {
                    int32(1, AaEnums.CODEC_VIDEO_H264_BP)
                    message(4) {
                        int32(1, AaEnums.RES_720P)
                        int32(2, AaEnums.FPS_30)
                        uint32(5, 160)
                    }
                }
            }
            message(1) {
                uint32(1, AaChannel.INPUT)
                message(4) {
                    val keycodes = ProtoWriter().apply {
                        varint(0x03)
                        varint(0x04)
                    }
                    bytes(1, keycodes.toByteArray())
                    message(2) {
                        uint32(1, 1080)
                        uint32(2, 600)
                    }
                }
            }
            message(1) {
                uint32(1, AaChannel.SENSOR)
                message(2) {
                    message(1) { int32(1, AaEnums.SENSOR_GPS) }
                    message(1) { int32(1, AaEnums.SENSOR_NIGHT_DATA) }
                }
            }
            string(2, "Fake Head Unit")
            string(3, "Test Car")
            string(4, "2026")
            string(7, "FOSS")
            string(8, "Loopback")
            string(10, "1.0")
        }.toByteArray()
    }

    private fun verifyProjection(session: AaSession, fake: FakeHeadUnit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            session.start(scope)
            val projecting = try {
                withTimeout(15_000) { session.state.first { it is CarSessionState.Projecting } }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError(
                    "timed out; state=${session.state.value}\nfake=${fake.failure.get()?.stackTraceToString()}\nlog:\n" +
                        session.log.value.joinToString("\n") { "  ${it.level} ${it.text}" },
                    e,
                )
            }
            assertIs<CarSessionState.Projecting>(projecting)
            assertEquals(0, projecting.videoSession)
            assertEquals("FOSS Loopback", projecting.headUnit)

            session.offerVideoFrame(123_456, byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22))
            val frame = fake.videoFrame.get(15, TimeUnit.SECONDS)
            assertEquals(123_456L, frame.timestampMicros)
            assertContentEquals(byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22), frame.h264)

            // Let at least one keepalive interval pass so the fake verifies
            // that TCP pings are encrypted and USB sends none.
            Thread.sleep(1_400)

            assertNull(fake.failure.get())
        } finally {
            session.stop("test finished")
            fake.done.await(15, TimeUnit.SECONDS)
            scope.cancel()
        }
    }

    @Test
    fun `projects a video frame over tcp`() {
        val serverSocket = ServerSocket(0)
        val fake = FakeHeadUnit(
            "fake-head-unit-tcp",
            clientKeyManager = keyManager(),
        ) {
            val socket = serverSocket.accept()
            Link(socket.getInputStream(), socket.getOutputStream()) {
                socket.close()
                serverSocket.close()
            }
        }
        fake.start()
        val reportedFingerprint = AtomicReference<String?>(null)
        val session = AaSession.tcp(
            host = "127.0.0.1",
            port = serverSocket.localPort,
            keyManager = keyManager(),
            onTlsEstablished = { reportedFingerprint.set(it) },
        )
        verifyProjection(session, fake)
        assertNotNull(reportedFingerprint.get(), "TLS-established callback did not report the head unit certificate")
    }

    @Test
    fun `projects a video frame over usb accessory`() {
        val phoneToCar = PipedOutputStream()
        val carInput = PipedInputStream(phoneToCar, 64 * 1024)
        val carToPhone = PipedOutputStream()
        val phoneInput = PipedInputStream(carToPhone, 64 * 1024)

        val fake = FakeHeadUnit("fake-head-unit-usb", forbidPhonePings = true) {
            Link(carInput, carToPhone) {
                carInput.close()
                carToPhone.close()
            }
        }
        fake.start()

        val connection = object : LightUsbAccessoryConnection {
            override val inputStream: InputStream = phoneInput
            override val outputStream: OutputStream = phoneToCar
            override fun close() {
                runCatching { phoneInput.close() }
                runCatching { phoneToCar.close() }
            }
        }
        val session = AaSession.usb(connection = connection, keyManager = keyManager())
        verifyProjection(session, fake)
    }
}
