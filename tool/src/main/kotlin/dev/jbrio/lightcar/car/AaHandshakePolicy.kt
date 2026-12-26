package dev.jbrio.lightcar.car

/** What a pre-TLS encrypted frame means for the current link. */
internal enum class PreTlsEncryptedFrame {
    /** Leftover from an earlier accessory session; skip it and keep reading. */
    Skip,

    /** Too many stayed; the link is stale and the session should fail. */
    Fail,
}

/** Failures a fresh link may resolve, and whether they are worth one retry. */
internal enum class AaLinkFailure(val reason: String, val retryable: Boolean) {
    PreHandshakeTimeout(
        "The head unit did not start the Android Auto handshake",
        retryable = true,
    ),
    StaleEncryptedFrame(
        "Encrypted frame before the TLS handshake",
        retryable = true,
    ),
}

/**
 * Rules for the stretch between opening a link and the head unit's TLS
 * handshake.
 *
 * A newly opened USB accessory can still deliver encrypted frames left over
 * from the previous session. Those are skipped until [maxStaleEncryptedFrames]
 * is exceeded, at which point the link is treated as stale. If no version
 * request arrives within [timeoutMs], the link is treated as silent. Both are
 * retryable failures; a TLS error is not.
 */
internal class AaHandshakePolicy(
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxStaleEncryptedFrames: Int = DEFAULT_MAX_STALE_ENCRYPTED_FRAMES,
) {
    @Volatile
    var versionSeen: Boolean = false
        private set

    var staleEncryptedFrames: Int = 0
        private set

    fun onVersionRequest() {
        versionSeen = true
    }

    /** Registers an encrypted frame read before this link's TLS started. */
    fun onEncryptedBeforeTls(): PreTlsEncryptedFrame {
        staleEncryptedFrames++
        return if (staleEncryptedFrames > maxStaleEncryptedFrames) {
            PreTlsEncryptedFrame.Fail
        } else {
            PreTlsEncryptedFrame.Skip
        }
    }

    /** True when the pre-handshake timeout should fail an otherwise running link. */
    fun preHandshakeTimedOut(): Boolean = !versionSeen

    fun reset() {
        versionSeen = false
        staleEncryptedFrames = 0
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = AaTimeouts.PRE_HANDSHAKE_MS
        const val DEFAULT_MAX_STALE_ENCRYPTED_FRAMES: Int = 16
    }
}
