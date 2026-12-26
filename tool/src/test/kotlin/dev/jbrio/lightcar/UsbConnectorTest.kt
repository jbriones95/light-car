package dev.jbrio.lightcar

import com.thelightphone.sdk.LightUsbAccessoryConnection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsbConnectorTest {

    private class FakeConnection : LightUsbAccessoryConnection {
        override val inputStream: InputStream = ByteArrayInputStream(ByteArray(0))
        override val outputStream: OutputStream = ByteArrayOutputStream()

        @Volatile
        var closed = false
            private set

        override fun close() {
            closed = true
        }
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun `a second connect is rejected while the first is opening`() = runBlocking {
        val mutex = Mutex()
        val enteredOpen = CompletableDeferred<Unit>()
        val releaseOpen = CompletableDeferred<Unit>()
        val opened = AtomicInteger(0)
        val busy = CopyOnWriteArrayList<Boolean>()
        val scope = scope()
        try {
            val connector = UsbConnector(
                mutex = mutex,
                isActive = { false },
                awaitPreviousLinkReleased = {},
                openAccessory = {
                    opened.incrementAndGet()
                    enteredOpen.complete(Unit)
                    releaseOpen.await()
                    FakeConnection()
                },
                startSession = { _, _ -> Result.success(Unit) },
                setBusy = { busy += it },
                retryScope = scope,
                retryDelayMs = 0,
            )
            val first = async(Dispatchers.Default) { connector.connect() }
            withTimeout(2_000) { enteredOpen.await() }
            assertEquals(listOf(true), busy.toList())

            assertFalse(connector.connect())

            releaseOpen.complete(Unit)
            assertTrue(withTimeout(2_000) { first.await() })
            assertEquals(1, opened.get())
            assertEquals(listOf(true, false), busy.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a retryable callback reopens the accessory once and attempt two arms no retry`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val opened = AtomicInteger(0)
        val retries = mutableListOf<(() -> Unit)?>()
        try {
            val connector = UsbConnector(
                mutex = Mutex(),
                isActive = { false },
                awaitPreviousLinkReleased = {},
                openAccessory = {
                    opened.incrementAndGet()
                    FakeConnection()
                },
                startSession = { _, onRetryable ->
                    retries += onRetryable
                    Result.success(Unit)
                },
                setBusy = {},
                retryScope = scope,
                retryDelayMs = 0,
            )

            assertTrue(connector.connect())
            assertEquals(1, opened.get())
            assertEquals(1, retries.size)
            val firstRetry = retries[0]
            assertNotNull(firstRetry)

            firstRetry()

            assertEquals(2, opened.get())
            assertEquals(2, retries.size)
            assertNull(retries[1])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a failed start closes the accessory and clears busy`() = runBlocking {
        val connection = FakeConnection()
        val busy = CopyOnWriteArrayList<Boolean>()
        val connector = UsbConnector(
            mutex = Mutex(),
            isActive = { false },
            awaitPreviousLinkReleased = {},
            openAccessory = { connection },
            startSession = { _, _ -> Result.failure(IllegalStateException("no certificate")) },
            setBusy = { busy += it },
            retryScope = scope(),
            retryDelayMs = 0,
        )

        assertFalse(connector.connect())

        assertTrue(connection.closed)
        assertEquals(listOf(true, false), busy.toList())
    }

    @Test
    fun `an active session blocks opening the accessory`() = runBlocking {
        val opened = AtomicInteger(0)
        val busy = CopyOnWriteArrayList<Boolean>()
        val connector = UsbConnector(
            mutex = Mutex(),
            isActive = { true },
            awaitPreviousLinkReleased = {},
            openAccessory = {
                opened.incrementAndGet()
                FakeConnection()
            },
            startSession = { _, _ -> Result.success(Unit) },
            setBusy = { busy += it },
            retryScope = scope(),
            retryDelayMs = 0,
        )

        assertFalse(connector.connect())

        assertEquals(0, opened.get())
        assertTrue(busy.isEmpty())
    }

    @Test
    fun `the accessory is closed when a session appears during the open`() = runBlocking {
        val connection = FakeConnection()
        var active = false
        val connector = UsbConnector(
            mutex = Mutex(),
            isActive = { active },
            awaitPreviousLinkReleased = {},
            openAccessory = {
                active = true
                connection
            },
            startSession = { _, _ -> error("must not start a session while one is active") },
            setBusy = {},
            retryScope = scope(),
            retryDelayMs = 0,
        )

        assertFalse(connector.connect())

        assertTrue(connection.closed)
    }
}
