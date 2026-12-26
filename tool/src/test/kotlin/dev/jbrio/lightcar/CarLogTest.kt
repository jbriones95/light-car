package dev.jbrio.lightcar

import dev.jbrio.lightcar.car.CarLogLevel
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CarLogTest {
    @Test
    fun `report appends to the live ring and the log file`() {
        val dir = Files.createTempDirectory("lightcar-log-test").toFile()
        val file = java.io.File(dir, "connection.log")
        try {
            CarLog.clear()
            CarLog.awaitWrites()
            CarLog.setFile(file)
            CarLog.report(CarLogLevel.Warn, "USB accessory could not be opened")
            CarLog.report(CarLogLevel.Info, "Retrying the USB connection once")
            CarLog.awaitWrites()

            val live = CarLog.lines.value
            assertEquals(
                listOf("USB accessory could not be opened", "Retrying the USB connection once"),
                live.map { it.text },
            )
            val persisted = CarLog.persisted()
            assertEquals(2, persisted.size)
            assertTrue(persisted[0].contains("Warn USB accessory could not be opened"))
            assertTrue(persisted[1].contains("Info Retrying the USB connection once"))
        } finally {
            CarLog.clear()
            CarLog.awaitWrites()
            CarLog.setFile(null)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `live ring is bounded to two hundred lines`() {
        val dir = Files.createTempDirectory("lightcar-log-test").toFile()
        try {
            CarLog.clear()
            CarLog.awaitWrites()
            CarLog.setFile(null)
            repeat(250) { CarLog.report(CarLogLevel.Info, "line $it") }

            val live = CarLog.lines.value
            assertEquals(200, live.size)
            assertEquals("line 50", live.first().text)
            assertEquals("line 249", live.last().text)
        } finally {
            CarLog.clear()
            CarLog.awaitWrites()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `clear removes the persisted log file`() {
        val dir = Files.createTempDirectory("lightcar-log-test").toFile()
        val file = java.io.File(dir, "connection.log")
        try {
            CarLog.clear()
            CarLog.awaitWrites()
            CarLog.setFile(file)
            CarLog.report(CarLogLevel.Info, "before clear")
            CarLog.awaitWrites()
            assertTrue(file.isFile)

            CarLog.clear()
            CarLog.awaitWrites()

            assertTrue(CarLog.lines.value.isEmpty())
            assertFalse(file.exists() && file.length() > 0)
        } finally {
            CarLog.clear()
            CarLog.awaitWrites()
            CarLog.setFile(null)
            dir.deleteRecursively()
        }
    }
}
