package dev.jbrio.lightcar.car

import javax.net.ssl.KeyManager
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AaTlsTest {

    private fun testKeyManager(): KeyManager {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        return AaTls.keyManagerFromPkcs12(stream.use { it.readBytes() })
    }

    /** Drives two [AaTls] engines until both handshakes finish and no bytes are pending. */
    private fun exchangeHandshake(server: AaTls, client: AaTls) {
        var toServer = client.handshakeStep(ByteArray(0))
        var toClient = ByteArray(0)
        var iterations = 0
        while ((!server.handshakeComplete || !client.handshakeComplete ||
                toServer.isNotEmpty() || toClient.isNotEmpty()) && iterations++ < 100
        ) {
            if (toServer.isNotEmpty()) {
                toClient = server.handshakeStep(toServer)
                toServer = ByteArray(0)
            } else if (toClient.isNotEmpty()) {
                toServer = client.handshakeStep(toClient)
                toClient = ByteArray(0)
            } else {
                break
            }
        }
    }

    @Test
    fun `handshake and application data round trip`() {
        val server = AaTls.server(testKeyManager())
        val client = AaTls.client(AaTls.trustAllManager())
        exchangeHandshake(server, client)
        assertTrue(client.handshakeComplete, "client handshake did not finish")
        assertTrue(server.handshakeComplete, "server handshake did not finish")

        val hello = "hello from the head unit".toByteArray()
        val cipher = client.encrypt(hello)
        assertContentEquals(hello, server.decrypt(cipher))

        val world = "hello from the phone".toByteArray()
        val back = server.encrypt(world)
        assertContentEquals(world, client.decrypt(back))
    }

    @Test
    fun `records split across frames are buffered`() {
        val server = AaTls.server(testKeyManager())
        val client = AaTls.client(AaTls.trustAllManager())
        exchangeHandshake(server, client)

        val plain = "a record that arrives in pieces".toByteArray()
        val cipher = client.encrypt(plain)
        val out = java.io.ByteArrayOutputStream()
        cipher.forEach { byte ->
            out.write(server.decrypt(byteArrayOf(byte)))
        }
        assertContentEquals(plain, out.toByteArray())
    }

    @Test
    fun `encrypt before handshake is refused`() {
        val server = AaTls.server(testKeyManager())
        val result = runCatching { server.encrypt(byteArrayOf(1, 2, 3)) }
        assertEquals(true, result.isFailure)
    }

    @Test
    fun `handshake accepts a head unit certificate the system does not trust`() {
        // A car's certificate chains to Google's automotive CA, which is not in
        // Android's system trust store. The server must still accept it.
        val server = AaTls.server(testKeyManager())
        val client = AaTls.client(AaTls.trustAllManager(), testKeyManager())
        exchangeHandshake(server, client)
        assertTrue(server.handshakeComplete, "server handshake did not finish")
        assertTrue(client.handshakeComplete, "client handshake did not finish")
        assertTrue(server.peerCertificate != null, "head unit certificate was not received")
    }
}
