package dev.jbrio.lightcar.car

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Pre-TLS link behaviour: stale encrypted frames, silent links and TLS errors. */
class AaSessionHandshakeTest {

    private fun keyManager(): KeyManager {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        return AaTls.keyManagerFromPkcs12(stream.use { it.readBytes() })
    }

    /**
     * Returns [frames] in order, then either ends the stream (the head unit
     * closed it) or blocks until the session closes the link.
     */
    private class ScriptedLink(
        frames: List<AaFrame>,
        private val holdWhenExhausted: Boolean = false,
    ) : AaLink {
        private val queue = ArrayDeque(frames)
        private val closed = CountDownLatch(1)
        val written = CopyOnWriteArrayList<AaFrame>()

        @Volatile
        var closedBySession = false
            private set

        override fun readFrame(): AaFrame? {
            if (queue.isNotEmpty()) return queue.removeFirst()
            if (holdWhenExhausted) closed.await(5, TimeUnit.SECONDS)
            return null
        }

        override fun writeFrames(frames: List<AaFrame>) {
            written.addAll(frames)
        }

        override fun close() {
            closedBySession = true
            closed.countDown()
        }
    }

    private fun controlFrame(
        messageId: Int,
        body: ByteArray,
        encryption: AaEncryption = AaEncryption.PLAIN,
    ): AaFrame {
        val payload = byteArrayOf((messageId ushr 8).toByte(), messageId.toByte()) + body
        return AaFraming.encode(
            channelId = AaChannel.CONTROL,
            messageType = AaMessageType.SPECIFIC,
            encryption = encryption,
            payload = payload,
            encrypt = if (encryption == AaEncryption.ENCRYPTED) ({ chunk -> chunk }) else null,
        ).first()
    }

    private fun versionRequest() = controlFrame(AaControlId.VERSION_REQUEST, byteArrayOf(0, 1, 0, 1))

    private fun session(link: AaLink, policy: AaHandshakePolicy = AaHandshakePolicy()) = AaSession(
        targetLabel = "test",
        linkFactory = { link },
        keyManager = keyManager(),
        handshakePolicy = policy,
    )

    @Test
    fun `encrypted frames before TLS are skipped and the version request still answers`() = runBlocking {
        val link = ScriptedLink(
            listOf(
                controlFrame(AaControlId.VERSION_REQUEST, byteArrayOf(0, 1, 0, 1), AaEncryption.ENCRYPTED),
                controlFrame(AaControlId.VERSION_REQUEST, byteArrayOf(0, 1, 0, 1), AaEncryption.ENCRYPTED),
                versionRequest(),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val active = session(link, AaHandshakePolicy(maxStaleEncryptedFrames = 2))
            active.start(scope)
            val state = withTimeout(5_000) {
                active.state.first { it is CarSessionState.Stopped || it is CarSessionState.Failed }
            }

            assertIs<CarSessionState.Stopped>(state)
            assertFalse(active.retryableFailure)
            assertEquals(
                1,
                active.log.value.count { it.text == "Ignoring encrypted frame received before the TLS handshake" },
            )
            assertTrue(active.log.value.any { it.text == "Head unit protocol 1.1, answering 1.7" })

            val reply = link.written.single()
            assertEquals(AaEncryption.PLAIN, reply.header.encryption)
            val replyId = ((reply.payload[0].toInt() and 0xFF) shl 8) or (reply.payload[1].toInt() and 0xFF)
            assertEquals(AaControlId.VERSION_RESPONSE, replyId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `too many encrypted frames before TLS fail the link retryably`() = runBlocking {
        val link = ScriptedLink(
            listOf(
                controlFrame(AaControlId.VERSION_REQUEST, byteArrayOf(0, 1, 0, 1), AaEncryption.ENCRYPTED),
                controlFrame(AaControlId.VERSION_REQUEST, byteArrayOf(0, 1, 0, 1), AaEncryption.ENCRYPTED),
                controlFrame(AaControlId.VERSION_REQUEST, byteArrayOf(0, 1, 0, 1), AaEncryption.ENCRYPTED),
            ),
            holdWhenExhausted = true,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val active = session(link, AaHandshakePolicy(maxStaleEncryptedFrames = 2))
            active.start(scope)
            val state = withTimeout(5_000) {
                active.state.first { it is CarSessionState.Failed }
            }

            val failed = assertIs<CarSessionState.Failed>(state)
            assertEquals(AaLinkFailure.StaleEncryptedFrame.reason, failed.reason)
            assertTrue(active.retryableFailure)
            assertTrue(link.closedBySession)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a silent link fails at the pre-handshake timeout and is retryable`() = runBlocking {
        val link = ScriptedLink(emptyList(), holdWhenExhausted = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val active = session(link, AaHandshakePolicy(timeoutMs = 200))
            active.start(scope)
            val state = withTimeout(5_000) {
                active.state.first { it is CarSessionState.Failed }
            }

            val failed = assertIs<CarSessionState.Failed>(state)
            assertEquals(AaLinkFailure.PreHandshakeTimeout.reason, failed.reason)
            assertTrue(active.retryableFailure)
            assertTrue(link.closedBySession)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a TLS failure is not retryable`() = runBlocking {
        val link = object : AaLink {
            private var sentVersion = false
            override fun readFrame(): AaFrame? {
                if (!sentVersion) {
                    sentVersion = true
                    return versionRequest()
                }
                throw javax.net.ssl.SSLException("bad record")
            }
            override fun writeFrames(frames: List<AaFrame>) = Unit
            override fun close() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val active = session(link)
            active.start(scope)
            val state = withTimeout(5_000) {
                active.state.first { it is CarSessionState.Failed }
            }

            val failed = assertIs<CarSessionState.Failed>(state)
            assertEquals("TLS failed: bad record", failed.reason)
            assertFalse(active.retryableFailure)
        } finally {
            scope.cancel()
        }
    }
}
