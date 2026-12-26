package dev.jbrio.lightcar.car

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AaHandshakePolicyTest {
    @Test
    fun `stale encrypted frames are skipped up to the limit`() {
        val policy = AaHandshakePolicy(maxStaleEncryptedFrames = 2)

        assertEquals(PreTlsEncryptedFrame.Skip, policy.onEncryptedBeforeTls())
        assertEquals(PreTlsEncryptedFrame.Skip, policy.onEncryptedBeforeTls())
        assertEquals(PreTlsEncryptedFrame.Fail, policy.onEncryptedBeforeTls())
        assertEquals(3, policy.staleEncryptedFrames)
    }

    @Test
    fun `the default allows sixteen stale frames`() {
        val policy = AaHandshakePolicy()

        repeat(AaHandshakePolicy.DEFAULT_MAX_STALE_ENCRYPTED_FRAMES) {
            assertEquals(PreTlsEncryptedFrame.Skip, policy.onEncryptedBeforeTls())
        }
        assertEquals(PreTlsEncryptedFrame.Fail, policy.onEncryptedBeforeTls())
    }

    @Test
    fun `version request clears the pre-handshake timeout condition`() {
        val policy = AaHandshakePolicy(timeoutMs = 150)

        assertEquals(150L, policy.timeoutMs)
        assertTrue(policy.preHandshakeTimedOut())

        policy.onVersionRequest()

        assertTrue(policy.versionSeen)
        assertFalse(policy.preHandshakeTimedOut())
    }

    @Test
    fun `reset starts a fresh handshake`() {
        val policy = AaHandshakePolicy(maxStaleEncryptedFrames = 1)
        policy.onVersionRequest()
        policy.onEncryptedBeforeTls()
        policy.onEncryptedBeforeTls()

        policy.reset()

        assertFalse(policy.versionSeen)
        assertEquals(0, policy.staleEncryptedFrames)
        assertTrue(policy.preHandshakeTimedOut())
        assertEquals(PreTlsEncryptedFrame.Skip, policy.onEncryptedBeforeTls())
        assertEquals(PreTlsEncryptedFrame.Fail, policy.onEncryptedBeforeTls())
    }

    @Test
    fun `pre-handshake failures are retryable`() {
        assertTrue(AaLinkFailure.PreHandshakeTimeout.retryable)
        assertTrue(AaLinkFailure.StaleEncryptedFrame.retryable)
    }
}
