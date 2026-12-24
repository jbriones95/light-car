package dev.jbrio.lightcar.car

import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HeadUnitScannerTest {

    @Test
    fun `candidate hosts cover the whole subnet`() {
        val hosts = HeadUnitScanner.candidateHosts(listOf("192.168.4.90"))
        assertEquals(254, hosts.size)
        assertEquals("192.168.4.1", hosts.first())
        assertEquals("192.168.4.254", hosts.last())
    }

    @Test
    fun `addresses in the same subnet are deduped`() {
        val hosts = HeadUnitScanner.candidateHosts(listOf("192.168.4.90", "192.168.4.91"))
        assertEquals(254, hosts.size)
    }

    @Test
    fun `multiple subnets are scanned`() {
        val hosts = HeadUnitScanner.candidateHosts(listOf("192.168.4.90", "10.0.0.5"))
        assertEquals(508, hosts.size)
        assertTrue("10.0.0.1" in hosts)
        assertTrue("192.168.4.254" in hosts)
    }

    @Test
    fun `malformed addresses are ignored`() {
        assertEquals(emptyList(), HeadUnitScanner.candidateHosts(listOf("not-an-ip", "1.2.3")))
    }

    @Test
    fun `suggests the subnet gateway`() {
        assertEquals("192.0.0.1", HeadUnitScanner.suggestedHost(listOf("192.0.0.2")))
        assertEquals("10.173.189.1", HeadUnitScanner.suggestedHost(listOf("10.173.189.32")))
        assertEquals(null, HeadUnitScanner.suggestedHost(emptyList()))
        assertEquals(null, HeadUnitScanner.suggestedHost(listOf("not-an-ip")))
    }

    @Test
    fun `saved host is only kept on the same subnet`() {
        assertEquals(
            "192.0.0.5",
            HeadUnitScanner.preferredHost("192.0.0.5", "192.0.0.2"),
        )
        assertEquals(
            "192.0.0.1",
            HeadUnitScanner.preferredHost("10.173.189.1", "192.0.0.2"),
        )
        assertEquals("192.0.0.1", HeadUnitScanner.preferredHost(null, "192.0.0.2"))
        assertEquals("10.0.0.9", HeadUnitScanner.preferredHost("10.0.0.9", null))
        assertEquals("192.168.43.1", HeadUnitScanner.preferredHost(null, null))
        assertEquals(
            "10.173.189.50",
            HeadUnitScanner.preferredHost(" 10.173.189.50 ", "10.173.189.32"),
        )
    }

    @Test
    fun `scan finds a listening port`() = runBlocking {
        ServerSocket(0).use { server ->
            val hosts = HeadUnitScanner.scanHosts(
                hosts = listOf("127.0.0.1"),
                port = server.localPort,
                timeoutMs = 500,
            )
            assertEquals(listOf("127.0.0.1"), hosts)
        }
    }

    @Test
    fun `scan ignores closed ports`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val hosts = HeadUnitScanner.scanHosts(
            hosts = listOf("127.0.0.1"),
            port = port,
            timeoutMs = 250,
        )
        assertEquals(emptyList(), hosts)
    }
}
