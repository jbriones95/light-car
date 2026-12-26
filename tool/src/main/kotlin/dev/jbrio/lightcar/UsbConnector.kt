package dev.jbrio.lightcar

import com.thelightphone.sdk.LightUsbAccessoryConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * Serialized open/start/retry flow for a USB accessory.
 *
 * Only one connect may run at a time. Each call waits for the previous link's
 * reader to exit before opening a new accessory. Attempt 1 arms a one-shot
 * retry for a failure before the head unit starts its handshake; the retry
 * (attempt 2) opens a fresh accessory and never arms another.
 */
internal class UsbConnector(
    private val mutex: Mutex,
    private val isActive: () -> Boolean,
    private val awaitPreviousLinkReleased: suspend () -> Unit,
    private val openAccessory: suspend () -> LightUsbAccessoryConnection?,
    private val startSession: (LightUsbAccessoryConnection, (() -> Unit)?) -> Result<Unit>,
    private val setBusy: (Boolean) -> Unit,
    private val retryScope: CoroutineScope,
    private val retryDelayMs: Long,
) {
    suspend fun connect(attempt: Int = 1): Boolean {
        if (isActive() || !mutex.tryLock()) return false
        setBusy(true)
        try {
            awaitPreviousLinkReleased()
            val connection = openAccessory() ?: return false
            if (isActive()) {
                runCatching { connection.close() }
                return false
            }
            val onRetryable: (() -> Unit)? = if (attempt == 1) {
                {
                    retryScope.launch {
                        delay(retryDelayMs)
                        connect(attempt = 2)
                    }
                }
            } else {
                null
            }
            val result = startSession(connection, onRetryable)
            if (result.isFailure) runCatching { connection.close() }
            return result.isSuccess
        } finally {
            setBusy(false)
            mutex.unlock()
        }
    }
}
