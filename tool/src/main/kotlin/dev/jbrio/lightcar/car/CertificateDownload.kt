package dev.jbrio.lightcar.car

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * Fetches Android Auto's phone certificate and key, as extracted from the
 * Android Auto app and published by github.com/iscle/android-auto-certificates
 * (AARE documents the same approach, and `extract_key.py` does the extraction
 * from an APK).
 *
 * Nothing is bundled with Light Car and nothing is fetched unless the user
 * taps Download in the certificate screen. The repository is a third party, so
 * what it serves is only accepted when its chain ends at Google's
 * "Google Automotive Link" CA (pinned below) and the private key matches the
 * leaf certificate.
 *
 * Using Google's certificate and key is very likely against Google's terms.
 * Use it only with your own car, at your own risk.
 */
object CertificateDownload {
    const val SOURCE = "https://github.com/iscle/android-auto-certificates"
    const val BASE = "https://raw.githubusercontent.com/iscle/android-auto-certificates/main/android-auto/latest"

    /** SHA-256 of the Google Automotive Link CA certificate head units trust. */
    const val GAL_CA_SHA256 = "49e52efc13ad2ed09f204c3b10698bd84bb7105f510558aa14b8119a5c4ad17f"

    const val PASSWORD = "lightcar-downloaded"

    data class Downloaded(val version: String, val pkcs12: ByteArray, val password: String)

    /** The repository or its files are gone (404/410/451) or unreachable. */
    class Unavailable(val code: Int) : Exception("Certificate repository unavailable (HTTP $code)")

    /** The download arrived but is not a valid Google Automotive Link identity. */
    class Invalid(message: String) : Exception(message)

    /** Blocking: call it off the main thread. */
    fun fetch(baseUrl: String = BASE, caSha256: String = GAL_CA_SHA256): Downloaded {
        val version = versionOf(get("$baseUrl/metadata.json"))
        val certPem = get("$baseUrl/certificate.pem")
        val keyPem = get("$baseUrl/private-key.pem")
        val chain: List<X509Certificate>
        val key: PrivateKey
        try {
            val checked = check(certPem, keyPem, caSha256)
            chain = checked.first
            key = checked.second
        } catch (e: Invalid) {
            throw e
        } catch (e: Exception) {
            throw Invalid(e.message ?: e.toString())
        }
        return Downloaded(version, toPkcs12(chain, key, PASSWORD), PASSWORD)
    }

    fun versionOf(metadataJson: String): String =
        Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(metadataJson)?.groupValues?.get(1) ?: "latest"

    /** Verifies the chain and that [keyPem] is the leaf's key. */
    fun check(
        certPem: String,
        keyPem: String,
        caSha256: String = GAL_CA_SHA256,
    ): Pair<List<X509Certificate>, PrivateKey> {
        val chain = CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(certPem.toByteArray()))
            .map { it as X509Certificate }
        val leaf = chain.firstOrNull() ?: throw Invalid("No certificate in the download")
        val ca = chain.firstOrNull { sha256(it.encoded) == caSha256 }
            ?: throw Invalid("The downloaded certificate is not issued by Google Automotive Link")
        runCatching { leaf.verify(ca.publicKey) }
            .getOrElse { throw Invalid("The downloaded certificate is not signed by Google Automotive Link") }

        val key = parseKey(keyPem)
        val algorithm = if (key.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"
        val probe = "LightCar".toByteArray()
        val signature = Signature.getInstance(algorithm).apply {
            initSign(key)
            update(probe)
        }.sign()
        val matches = Signature.getInstance(algorithm).apply {
            initVerify(leaf.publicKey)
            update(probe)
        }.verify(signature)
        if (!matches) throw Invalid("The downloaded key does not match the certificate")
        return chain to key
    }

    fun toPkcs12(chain: List<X509Certificate>, key: PrivateKey, password: String): ByteArray {
        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry("aap", key, password.toCharArray(), chain.toTypedArray())
        val out = ByteArrayOutputStream()
        store.store(out, password.toCharArray())
        return out.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun parseKey(pem: String): PrivateKey {
        val body = pem.lines().filter { !it.startsWith("-----") }.joinToString("")
        val der = Base64.getMimeDecoder().decode(body)
        val spec = PKCS8EncodedKeySpec(der)
        return runCatching { KeyFactory.getInstance("RSA").generatePrivate(spec) }
            .getOrElse { KeyFactory.getInstance("EC").generatePrivate(spec) }
    }

    private fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("User-Agent", "LightCar")
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                if (code == HttpURLConnection.HTTP_NOT_FOUND || code == HttpURLConnection.HTTP_GONE || code == 451) {
                    throw Unavailable(code)
                }
                throw java.io.IOException("HTTP $code")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
