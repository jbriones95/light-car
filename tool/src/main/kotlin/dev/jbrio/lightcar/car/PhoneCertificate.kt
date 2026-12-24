package dev.jbrio.lightcar.car

import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Chooses the TLS identity the phone presents.
 *
 * Most factory head units validate the phone's certificate against Google's
 * Automotive Link root (AARE, docs/certificates.md). The bundled self-signed
 * certificate works with open-source head units and some cars; a certificate
 * the car accepts can be dropped into the tool's files directory:
 *
 * ```
 * adb push phone-cert.p12 /data/local/tmp/
 * adb shell run-as dev.jbrio.lightcar cp /data/local/tmp/phone-cert.p12 files/phone-cert.p12
 * # optional, if the PKCS#12 password is not the default:
 * adb shell run-as dev.jbrio.lightcar sh -c 'echo mypassword > files/phone-cert.password'
 * ```
 *
 * AARE's wiki explains how to extract Android Auto's certificate for cars that
 * require it. Light Car does not ship Google's certificate or key.
 */
object PhoneCertificate {
    const val FILE_NAME = "phone-cert.p12"
    const val PASSWORD_FILE = "phone-cert.password"
    const val DEFAULT_PASSWORD = AaTls.KEYSTORE_PASSWORD

    fun bytes(filesDir: File, bundled: ByteArray): ByteArray {
        val custom = File(filesDir, FILE_NAME)
        return if (custom.isFile) custom.readBytes() else bundled
    }

    fun password(filesDir: File): String {
        val custom = File(filesDir, PASSWORD_FILE)
        return if (custom.isFile) custom.readText().trim() else DEFAULT_PASSWORD
    }

    fun isImported(filesDir: File): Boolean = File(filesDir, FILE_NAME).isFile

    fun label(filesDir: File): String = if (isImported(filesDir)) "Imported" else "Built-in"

    data class CertificateInfo(
        val subject: String,
        val issuer: String,
        val expiresAt: String,
        val fingerprint: String,
    )

    /** Reads the leaf certificate's identity for the UI and the connection log. */
    fun describe(pkcs12: ByteArray, password: String): CertificateInfo? = runCatching {
        val store = KeyStore.getInstance("PKCS12")
        store.load(ByteArrayInputStream(pkcs12), password.toCharArray())
        val alias = store.aliases().toList().firstOrNull { store.isKeyEntry(it) || store.isCertificateEntry(it) }
            ?: return@runCatching null
        val certificate = store.getCertificate(alias) as X509Certificate
        CertificateInfo(
            subject = certificate.subjectX500Principal.name,
            issuer = certificate.issuerX500Principal.name,
            expiresAt = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(certificate.notAfter),
            fingerprint = MessageDigest.getInstance("SHA-256")
                .digest(certificate.encoded)
                .joinToString(":") { "%02X".format(it) },
        )
    }.getOrNull()
}
