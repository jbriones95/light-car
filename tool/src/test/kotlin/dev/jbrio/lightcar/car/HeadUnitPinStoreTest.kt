package dev.jbrio.lightcar.car

import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeadUnitPinStoreTest {

    private fun testIdentity(): X509Certificate {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        val store = KeyStore.getInstance("PKCS12")
        store.load(stream, "lightcar-dev".toCharArray())
        return store.getCertificate(store.aliases().nextElement()) as X509Certificate
    }

    private fun testKeyManager(): KeyManager {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        return AaTls.keyManagerFromPkcs12(stream.use { it.readBytes() })
    }

    private fun tempStore(): Pair<File, HeadUnitPinStore> {
        val file = Files.createTempFile("lightcar-pins", ".txt").toFile()
        file.delete()
        return file to HeadUnitPinStore(file)
    }

    @Test
    fun `first certificate is remembered and a different one is refused`() {
        val (file, store) = tempStore()
        try {
            val first = "aa:bb:cc"
            val second = "dd:ee:ff"
            assertNull(store.fingerprint("192.168.43.1:5277"))
            assertTrue(store.remember("192.168.43.1:5277", first))
            assertEquals("AA:BB:CC", store.fingerprint("192.168.43.1:5277"))
            assertTrue(store.remember("192.168.43.1:5277", first))
            assertFalse(store.remember("192.168.43.1:5277", second))
            assertEquals(1, store.count())
            assertEquals("AA:BB:CC", HeadUnitPinStore(file).fingerprint("192.168.43.1:5277"))
            store.forgetAll()
            assertEquals(0, store.count())
            assertNull(store.fingerprint("192.168.43.1:5277"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a pin that cannot be written is reported as not saved`() {
        val blocker = Files.createTempDirectory("lightcar-pins-dir").toFile()
        try {
            val store = HeadUnitPinStore(blocker)
            assertFalse(store.remember("192.168.43.1:5277", "aa"))
            assertNull(store.fingerprint("192.168.43.1:5277"))
        } finally {
            File(blocker.parentFile, "${blocker.name}.tmp").delete()
            blocker.delete()
        }
    }

    @Test
    fun `pins are separate per address`() {
        val (file, store) = tempStore()
        try {
            assertTrue(store.remember("192.168.43.1:5277", "aa"))
            assertTrue(store.remember("192.168.43.2:5277", "bb"))
            assertEquals("AA", store.fingerprint("192.168.43.1:5277"))
            assertEquals("BB", store.fingerprint("192.168.43.2:5277"))
            assertEquals(2, store.count())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `trust manager accepts matching certificate and rejects changed one`() {
        val certificate = testIdentity()
        val fingerprint = HeadUnitPinStore.fingerprint(certificate)

        PinnedHeadUnitTrustManager(fingerprint).checkClientTrusted(arrayOf(certificate), "UNKNOWN")
        PinnedHeadUnitTrustManager(null).checkClientTrusted(arrayOf(certificate), "UNKNOWN")

        val error = assertFailsWith<CertificateException> {
            PinnedHeadUnitTrustManager("00:11").checkClientTrusted(arrayOf(certificate), "UNKNOWN")
        }
        assertTrue(error.message.orEmpty().contains("does not match its saved pin"))

        assertFailsWith<CertificateException> {
            PinnedHeadUnitTrustManager(fingerprint).checkClientTrusted(null, "UNKNOWN")
        }
    }

    @Test
    fun `pinned handshake succeeds when the head unit presents the saved certificate`() {
        val certificate = testIdentity()
        val server = AaTls.server(
            testKeyManager(),
            PinnedHeadUnitTrustManager(HeadUnitPinStore.fingerprint(certificate)),
        )
        val client = AaTls.client(AaTls.trustAllManager(), testKeyManager())
        exchangeHandshake(server, client)
        assertTrue(server.handshakeComplete)
        assertTrue(client.handshakeComplete)
        assertEquals(HeadUnitPinStore.fingerprint(certificate), server.peerCertificateFingerprint)
    }

    @Test
    fun `pinned handshake rejects a different head unit certificate`() {
        val server = AaTls.server(
            testKeyManager(),
            PinnedHeadUnitTrustManager("00:11:22"),
        )
        val client = AaTls.client(AaTls.trustAllManager(), testKeyManager())
        assertFailsWith<Throwable> {
            exchangeHandshake(server, client)
        }
    }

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
}
