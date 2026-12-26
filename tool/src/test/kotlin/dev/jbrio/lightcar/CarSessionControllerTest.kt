package dev.jbrio.lightcar

import com.thelightphone.sdk.LightUsbAccessoryConnection
import dev.jbrio.lightcar.car.CarSessionState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class CarSessionControllerTest {

    private fun testKeyStore(): ByteArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        return stream.use { it.readBytes() }
    }

    private class EofConnection : LightUsbAccessoryConnection {
        override val inputStream: InputStream = ByteArrayInputStream(ByteArray(0))
        override val outputStream: OutputStream = ByteArrayOutputStream()
        var closed = false
        override fun close() {
            closed = true
        }
    }

    @Test
    fun `invalid connect arguments fail before starting a session`() {
        val blankHost = CarSessionController.connect("   ", 5277, ByteArray(0))
        assertTrue(blankHost.isFailure)
        assertEquals("Enter the head unit's address first", blankHost.exceptionOrNull()?.message)

        val badPort = CarSessionController.connect("192.168.43.1", 0, ByteArray(0))
        assertTrue(badPort.isFailure)
        assertEquals("Port must be between 1 and 65535", badPort.exceptionOrNull()?.message)
    }

    @Test
    fun `a USB session that closes ends in stopped and runs projection cleanup`() = runBlocking {
        val ended = CountDownLatch(1)
        val endedCount = AtomicInteger(0)
        val previousHook = CarSessionController.onProjectionEnded
        CarSessionController.onProjectionEnded = {
            endedCount.incrementAndGet()
            ended.countDown()
        }
        val connection = EofConnection()
        try {
            val connected = CarSessionController.connectUsb(
                connection = connection,
                pkcs12 = testKeyStore(),
                password = "lightcar-dev",
            )
            assertTrue(connected.isSuccess, connected.exceptionOrNull()?.message)

            val state = withTimeout(5_000) {
                CarSessionController.state.first {
                    it is CarSessionState.Stopped || it is CarSessionState.Failed
                }
            }
            val stopped = assertIs<CarSessionState.Stopped>(state)
            assertEquals("The head unit closed the connection", stopped.reason)
            assertTrue(ended.await(5, TimeUnit.SECONDS), "projection cleanup hook did not run")
            assertEquals(1, endedCount.get())
            CarSessionController.awaitPreviousLinkReleased()
            assertTrue(connection.closed)
        } finally {
            CarSessionController.onProjectionEnded = previousHook
            CarSessionController.disconnect()
        }
    }
}
