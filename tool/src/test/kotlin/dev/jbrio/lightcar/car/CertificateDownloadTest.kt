package dev.jbrio.lightcar.car

import java.net.ServerSocket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class CertificateDownloadTest {

    private fun testIdentity(): Pair<X509Certificate, PrivateKey> {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        val password = "lightcar-dev".toCharArray()
        val store = KeyStore.getInstance("PKCS12")
        store.load(stream, password)
        val alias = store.aliases().nextElement()
        return (store.getCertificate(alias) as X509Certificate) to
            (store.getKey(alias, password) as PrivateKey)
    }

    private fun certPem(cert: X509Certificate): String =
        "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(cert.encoded) +
            "\n-----END CERTIFICATE-----\n"

    private fun keyPem(key: PrivateKey): String =
        "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(key.encoded) +
            "\n-----END PRIVATE KEY-----\n"

    /** Tiny HTTP server so the test never depends on Google's files or the network. */
    private class MiniHttpServer(responses: Map<String, Pair<Int, String>>) : AutoCloseable {
        private val socket = ServerSocket(0)
        private val thread = Thread({
            while (!socket.isClosed) {
                try {
                    socket.accept().use { client ->
                        val reader = client.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val (code, body) = responses[path] ?: (404 to "")
                        val bytes = body.toByteArray()
                        val status = if (code == 200) "200 OK" else "404 Not Found"
                        client.getOutputStream().write(
                            "HTTP/1.1 $status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                .toByteArray() + bytes,
                        )
                        client.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                    // closed
                }
            }
        }, "mini-http").apply { isDaemon = true; start() }

        val port: Int get() = socket.localPort

        override fun close() {
            socket.close()
            thread.join(1_000)
        }
    }

    @Test
    fun `check accepts a matching identity`() {
        val (cert, key) = testIdentity()
        val (chain, parsedKey) = CertificateDownload.check(
            certPem(cert),
            keyPem(key),
            CertificateDownload.sha256(cert.encoded),
        )
        assertEquals(1, chain.size)
        assertEquals(key.algorithm, parsedKey.algorithm)
    }

    @Test
    fun `check rejects a wrong ca pin`() {
        val (cert, key) = testIdentity()
        assertFailsWith<CertificateDownload.Invalid> {
            CertificateDownload.check(certPem(cert), keyPem(key), "00".repeat(32))
        }
    }

    @Test
    fun `check rejects a key that does not match`() {
        val (cert, _) = testIdentity()
        val otherKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            .generateKeyPair().private
        assertFailsWith<CertificateDownload.Invalid> {
            CertificateDownload.check(certPem(cert), keyPem(otherKey), CertificateDownload.sha256(cert.encoded))
        }
    }

    @Test
    fun `fetch verifies and builds a usable pkcs12`() {
        val (cert, key) = testIdentity()
        MiniHttpServer(
            mapOf(
                "/android-auto/latest/metadata.json" to (200 to """{"version":"17.7.0"}"""),
                "/android-auto/latest/certificate.pem" to (200 to certPem(cert)),
                "/android-auto/latest/private-key.pem" to (200 to keyPem(key)),
            ),
        ).use { server ->
            val downloaded = CertificateDownload.fetch(
                "http://127.0.0.1:${server.port}/android-auto/latest",
                CertificateDownload.sha256(cert.encoded),
            )
            assertEquals("17.7.0", downloaded.version)
            assertNotNull(
                AaTls.keyManagerFromPkcs12(downloaded.pkcs12, downloaded.password.toCharArray())
            )
        }
    }

    @Test
    fun `fetch reports a missing repository`() {
        MiniHttpServer(emptyMap()).use { server ->
            val error = assertFailsWith<CertificateDownload.Unavailable> {
                CertificateDownload.fetch("http://127.0.0.1:${server.port}/android-auto/latest")
            }
            assertEquals(404, error.code)
        }
    }

    @Test
    fun `version is read from metadata`() {
        assertEquals("17.7.0", CertificateDownload.versionOf("""{"version":"17.7.0"}"""))
        assertEquals("latest", CertificateDownload.versionOf("{}"))
    }
}
