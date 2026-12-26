package dev.jbrio.lightcar.car

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Races around ending a session while connect or read loops are still running. */
class AaSessionDisconnectTest {

    private fun keyManager(): KeyManager {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        return AaTls.keyManagerFromPkcs12(stream.use { it.readBytes() })
    }

    private class ClosingLink : AaLink {
        val closed = AtomicBoolean(false)
        private val closedLatch = CountDownLatch(1)
        private val reading = CountDownLatch(1)

        override fun readFrame(): AaFrame? {
            reading.countDown()
            closedLatch.await(5, TimeUnit.SECONDS)
            return null
        }

        override fun writeFrames(frames: List<AaFrame>) = Unit

        override fun close() {
            closed.set(true)
            closedLatch.countDown()
        }

        fun awaitReading() {
            assertTrue(reading.await(5, TimeUnit.SECONDS), "session never started reading")
        }
    }

    @Test
    fun `disconnect while the link is still connecting is not overwritten by the connect loop`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val link = ClosingLink()
        val calls = AtomicInteger(0)
        val session = AaSession(
            targetLabel = "test",
            linkFactory = {
                calls.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                link
            },
            keyManager = keyManager(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val job = session.start(scope)
            assertTrue(entered.await(5, TimeUnit.SECONDS), "link factory was not called")
            session.stop("cancelled")

            release.countDown()
            runBlocking { withTimeout(5_000) { job.join() } }

            assertEquals(1, calls.get())
            val state = assertIs<CarSessionState.Stopped>(session.state.value)
            assertEquals("cancelled", state.reason)
            assertTrue(link.closed.get(), "link opened after stop must be closed")
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `stop before start never launches the link`() {
        val calls = AtomicInteger(0)
        val session = AaSession(
            targetLabel = "test",
            linkFactory = {
                calls.incrementAndGet()
                error("link must not be opened after stop")
            },
            keyManager = keyManager(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            session.stop("stopped before start")
            val job = session.start(scope)
            runBlocking { withTimeout(5_000) { job.join() } }

            assertEquals(0, calls.get())
            val state = assertIs<CarSessionState.Stopped>(session.state.value)
            assertEquals("stopped before start", state.reason)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `disconnecting a reading session closes the link and reports stopped`() {
        val link = ClosingLink()
        val session = AaSession(
            targetLabel = "test",
            linkFactory = { link },
            keyManager = keyManager(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val job = session.start(scope)
            link.awaitReading()
            session.stop("Disconnected")
            runBlocking { withTimeout(5_000) { job.join() } }

            val state = assertIs<CarSessionState.Stopped>(session.state.value)
            assertEquals("Disconnected", state.reason)
            assertTrue(link.closed.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rapid connect and disconnect cycles leave no running sessions`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            repeat(200) { cycle ->
                val link = ClosingLink()
                val session = AaSession(
                    targetLabel = "cycle-$cycle",
                    linkFactory = { link },
                    keyManager = keyManager(),
                )
                val job = session.start(scope)
                link.awaitReading()
                session.stop("cycle $cycle")
                withTimeout(5_000) { job.join() }
                assertTrue(link.closed.get())
                val state = assertIs<CarSessionState.Stopped>(session.state.value)
                assertEquals("cycle $cycle", state.reason)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `stopping after a failed session keeps the failure state and closes the link`() {
        val closed = AtomicBoolean(false)
        val link = object : AaLink {
            override fun readFrame(): AaFrame = throw AaProtocolException("USB accessory disconnected")
            override fun writeFrames(frames: List<AaFrame>) = Unit
            override fun close() {
                closed.set(true)
            }
        }
        val session = AaSession(
            targetLabel = "test",
            linkFactory = { link },
            keyManager = keyManager(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            session.start(scope)
            val failed = runBlocking {
                withTimeout(5_000) { session.state.first { it is CarSessionState.Failed } }
            }
            assertIs<CarSessionState.Failed>(failed)
            assertTrue(closed.get())

            session.stop("Disconnected")
            val state = assertIs<CarSessionState.Failed>(session.state.value)
            assertEquals("USB accessory disconnected", state.reason)
            assertTrue(closed.get())
        } finally {
            scope.cancel()
        }
    }
}
