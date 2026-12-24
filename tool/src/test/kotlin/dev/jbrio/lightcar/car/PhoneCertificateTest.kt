package dev.jbrio.lightcar.car

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhoneCertificateTest {

    @Test
    fun `bundled certificate is used when nothing was imported`() {
        val dir = Files.createTempDirectory("lightcar-cert").toFile()
        try {
            val bundled = byteArrayOf(1, 2, 3)
            assertContentEquals(bundled, PhoneCertificate.bytes(dir, bundled))
            assertEquals(PhoneCertificate.DEFAULT_PASSWORD, PhoneCertificate.password(dir))
            assertFalse(PhoneCertificate.isImported(dir))
            assertEquals("Built-in", PhoneCertificate.label(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `imported certificate and password win`() {
        val dir = Files.createTempDirectory("lightcar-cert").toFile()
        try {
            val imported = byteArrayOf(9, 8, 7)
            java.io.File(dir, PhoneCertificate.FILE_NAME).writeBytes(imported)
            java.io.File(dir, PhoneCertificate.PASSWORD_FILE).writeText("secret\n")
            assertContentEquals(imported, PhoneCertificate.bytes(dir, byteArrayOf(1)))
            assertEquals("secret", PhoneCertificate.password(dir))
            assertTrue(PhoneCertificate.isImported(dir))
            assertEquals("Imported", PhoneCertificate.label(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `describes the certificate in the keystore`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("lightcar-tls-test.p12")
            ?: error("missing test keystore")
        val pkcs12 = stream.use { it.readBytes() }
        val info = PhoneCertificate.describe(pkcs12, "lightcar-dev")
        assertTrue(info != null)
        assertTrue(info!!.subject.contains("CN=Light Car"))
        assertTrue(info.fingerprint.split(":").size == 32)
        assertEquals(null, PhoneCertificate.describe(pkcs12, "wrong-password"))
    }
}
