package dev.jbrio.lightcar.car

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.X509TrustManager

/**
 * TLS for Android Auto.
 *
 * The AA protocol does not run TLS over the raw socket. Instead the car head
 * unit is the TLS *client*, and the phone is the TLS *server*: handshake
 * records travel inside plain AA frames (control channel, message id 0x0003)
 * and, once the handshake finishes, every "encrypted" AA frame payload is a
 * TLS record of application data.
 *
 * This class wraps [SSLEngine] in that memory-to-memory shape. It is pure JVM
 * code so it can be exercised by unit tests on the host.
 */
class AaTls private constructor(private val engine: SSLEngine) {
    private var netIn: ByteBuffer
    private var netOut: ByteBuffer
    private var appIn: ByteBuffer

    var handshakeComplete: Boolean = false
        private set

    val protocol: String
        get() = engine.session.protocol

    val cipherSuite: String
        get() = engine.session.cipherSuite

    val peerCertificate: String?
        get() = runCatching {
            engine.session.peerCertificates.firstOrNull()
                ?.let { (it as java.security.cert.X509Certificate).subjectX500Principal.name }
        }.getOrNull()

    val peerCertificateFingerprint: String?
        get() = runCatching {
            val certificate = engine.session.peerCertificates.firstOrNull()
                as? java.security.cert.X509Certificate ?: return@runCatching null
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(certificate.encoded)
                .joinToString(":") { "%02X".format(it) }
        }.getOrNull()


    init {
        engine.beginHandshake()
        netIn = ByteBuffer.allocate(engine.session.packetBufferSize)
        netOut = ByteBuffer.allocate(engine.session.packetBufferSize * 2)
        appIn = ByteBuffer.allocate(engine.session.applicationBufferSize)
    }

    /**
     * Feeds TLS handshake bytes received from the head unit and returns the
     * handshake bytes we need to send back. Call repeatedly until
     * [handshakeComplete].
     */
    @Synchronized
    fun handshakeStep(peerData: ByteArray): ByteArray {
        if (peerData.isNotEmpty()) append(peerData)
        val out = ByteArrayOutputStream()
        var guard = 0
        while (guard++ < 200) {
            val consumed = unwrapInto(out)
            val produced = wrapInto(out, ByteArray(0))
            val status = engine.handshakeStatus
            if (status == SSLEngineResult.HandshakeStatus.FINISHED ||
                status == SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING
            ) {
                handshakeComplete = true
                break
            }
            if (consumed == 0 && produced == 0) break
        }
        return out.toByteArray()
    }

    /** Wraps application plaintext into one or more TLS records. */
    @Synchronized
    fun encrypt(plain: ByteArray): ByteArray {
        check(handshakeComplete) { "TLS handshake is not complete" }
        val out = ByteArrayOutputStream(plain.size + AaFraming.TLS_OVERHEAD)
        wrapInto(out, plain)
        return out.toByteArray()
    }

    /** Unwraps TLS record bytes into application plaintext. */
    @Synchronized
    fun decrypt(cipher: ByteArray): ByteArray {
        check(handshakeComplete) { "TLS handshake is not complete" }
        append(cipher)
        val out = ByteArrayOutputStream()
        unwrapInto(out)
        return out.toByteArray()
    }

    @Synchronized
    fun close() {
        runCatching { engine.closeOutbound() }
        runCatching { engine.closeInbound() }
    }

    private fun append(data: ByteArray) {
        if (netIn.remaining() < data.size) {
            val grown = ByteBuffer.allocate(netIn.position() + data.size + engine.session.packetBufferSize)
            netIn.flip()
            grown.put(netIn)
            netIn = grown
        }
        netIn.put(data)
    }

    /** Drains pending network input. Returns the number of bytes consumed. */
    private fun unwrapInto(out: ByteArrayOutputStream): Int {
        var consumedTotal = 0
        netIn.flip()
        try {
            var guard = 0
            while (guard++ < 256) {
                appIn.clear()
                val result = engine.unwrap(netIn, appIn)
                consumedTotal += result.bytesConsumed()
                when (result.status) {
                    SSLEngineResult.Status.OK -> {
                        appIn.flip()
                        if (appIn.hasRemaining()) {
                            val bytes = ByteArray(appIn.remaining())
                            appIn.get(bytes)
                            out.write(bytes)
                        }
                        runTasksIfNeeded()
                        val status = engine.handshakeStatus
                        if (status == SSLEngineResult.HandshakeStatus.NEED_WRAP ||
                            status == SSLEngineResult.HandshakeStatus.NEED_TASK
                        ) {
                            return consumedTotal
                        }
                        if (result.bytesConsumed() == 0 && result.bytesProduced() == 0) {
                            return consumedTotal
                        }
                    }

                    SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                        appIn = ByteBuffer.allocate(appIn.capacity() * 2)
                    }

                    SSLEngineResult.Status.BUFFER_UNDERFLOW,
                    SSLEngineResult.Status.CLOSED,
                    -> return consumedTotal
                }
                if (!netIn.hasRemaining()) return consumedTotal
            }
        } finally {
            netIn.compact()
        }
        return consumedTotal
    }

    /** Writes pending handshake records. Returns the number of bytes produced. */
    private fun wrapInto(out: ByteArrayOutputStream, plain: ByteArray): Int {
        var offset = 0
        var producedTotal = 0
        var guard = 0
        while (guard++ < 256) {
            netOut.clear()
            val source = ByteBuffer.wrap(plain, offset, plain.size - offset)
            val result = engine.wrap(source, netOut)
            producedTotal += result.bytesProduced()
            when (result.status) {
                SSLEngineResult.Status.OK -> {
                    offset += result.bytesConsumed()
                    netOut.flip()
                    if (netOut.hasRemaining()) {
                        val bytes = ByteArray(netOut.remaining())
                        netOut.get(bytes)
                        out.write(bytes)
                    }
                    runTasksIfNeeded()
                    val status = engine.handshakeStatus
                    if (status != SSLEngineResult.HandshakeStatus.NEED_WRAP &&
                        status != SSLEngineResult.HandshakeStatus.FINISHED
                    ) {
                        return producedTotal
                    }
                    if (result.bytesProduced() == 0) return producedTotal
                }

                SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                    netOut = ByteBuffer.allocate(netOut.capacity() * 2)
                }

                SSLEngineResult.Status.BUFFER_UNDERFLOW,
                SSLEngineResult.Status.CLOSED,
                -> return producedTotal
            }
            if (offset >= plain.size &&
                engine.handshakeStatus != SSLEngineResult.HandshakeStatus.NEED_WRAP
            ) {
                return producedTotal
            }
        }
        return producedTotal
    }

    private fun runTasksIfNeeded() {
        var task = engine.delegatedTask
        while (task != null) {
            task.run()
            task = engine.delegatedTask
        }
    }

    companion object {
        const val KEYSTORE_ASSET: String = "lightcar-tls.p12"
        const val KEYSTORE_PASSWORD: String = "lightcar-dev"

        /**
         * The phone side of AA: the TLS server the head unit connects to.
         *
         * Head units present a certificate chained to Google's automotive CA,
         * which is not in Android's system trust store. Like AARE/AASDK we
         * accept it (a pin store could be added later) instead of letting the
         * platform reject every real car.
         */
        fun server(
            keyManager: KeyManager,
            trustManager: X509TrustManager = trustAllManager(),
        ): AaTls {
            val context = SSLContext.getInstance("TLS")
            context.init(arrayOf(keyManager), arrayOf(trustManager), null)
            return AaTls(configure(context.createSSLEngine().apply {
                useClientMode = false
                needClientAuth = false
            }))
        }

        /** The head unit side, used for loopback tests. */
        fun client(
            trustManager: X509TrustManager,
            keyManager: KeyManager? = null,
        ): AaTls {
            val context = SSLContext.getInstance("TLS")
            context.init(keyManager?.let { arrayOf(it) }, arrayOf(trustManager), null)
            return AaTls(configure(context.createSSLEngine().apply {
                useClientMode = true
                needClientAuth = false
            }))
        }

        /**
         * Head units speak TLS 1.2 and some choke on 1.3 extensions, so pin
         * it. Offer every non-anonymous/non-export suite, preferring
         * AEAD ones, and ask the peer for its certificate (mutual TLS).
         */
        private fun configure(engine: SSLEngine): SSLEngine {
            engine.supportedProtocols.firstOrNull { it == "TLSv1.2" }?.let {
                engine.enabledProtocols = arrayOf(it)
            }
            val suites = engine.supportedCipherSuites
                .filter { suite ->
                    suite.startsWith("TLS_") &&
                        listOf("_anon_", "_NULL_", "_EXPORT_", "_DES_", "_RC4_", "_SCSV").none { it in suite }
                }
                .sortedBy { if ("GCM" in it || "CHACHA" in it) 0 else 1 }
            if (suites.isNotEmpty()) engine.enabledCipherSuites = suites.toTypedArray()
            if (!engine.useClientMode) engine.wantClientAuth = true
            return engine
        }

        fun keyManagerFromPkcs12(pkcs12: ByteArray, password: CharArray = KEYSTORE_PASSWORD.toCharArray()): KeyManager {
            val keyStore = KeyStore.getInstance("PKCS12")
            keyStore.load(ByteArrayInputStream(pkcs12), password)
            val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            factory.init(keyStore, password)
            return factory.keyManagers.first()
        }

        /** The car's certificate is not authenticated by AA itself; mirror AASDK. */
        fun trustAllManager(): X509TrustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }
    }
}


