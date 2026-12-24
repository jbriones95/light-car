package dev.jbrio.lightcar.car

import com.thelightphone.sdk.LightUsbAccessoryConnection
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException

/**
 * Android Auto link over an open USB accessory connection.
 *
 * In a wired car the head unit is the USB host and the phone is the Android
 * Open Accessory. Once the accessory is opened, Android Auto is just a byte
 * stream, so the same framing/session code used for Wi-Fi applies unchanged.
 */
class UsbAaLink(
    private val connection: LightUsbAccessoryConnection,
) : AaLink {
    private val reader = AaFrameReader(BufferedInputStream(connection.inputStream, 64 * 1024))
    private val output = BufferedOutputStream(connection.outputStream, 64 * 1024)
    private val writeLock = Any()

    override fun readFrame(): AaFrame? = try {
        reader.readFrame()
    } catch (e: IOException) {
        throw AaProtocolException("USB accessory disconnected", e)
    }

    override fun writeFrames(frames: List<AaFrame>) {
        try {
            synchronized(writeLock) {
                frames.forEach { AaFraming.writeFrame(output, it) }
            }
        } catch (e: IOException) {
            throw AaProtocolException("USB accessory disconnected", e)
        }
    }

    @Volatile
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        // Do not flush here: close() is also the abort path from Disconnect,
        // where a blocking flush on a dead accessory would stall the caller.
        runCatching { connection.close() }
    }
}
