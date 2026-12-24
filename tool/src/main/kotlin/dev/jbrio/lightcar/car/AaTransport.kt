package dev.jbrio.lightcar.car

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A bidirectional Android Auto link: TCP for wireless, USB accessory for a
 * wired car, or an in-memory link in tests.
 */
interface AaLink {
    fun readFrame(): AaFrame?
    fun writeFrames(frames: List<AaFrame>)
    fun close()
}

/**
 * Blocking Android Auto transport over TCP.
 *
 * Wireless Android Auto adapters and head units expose the projection link on
 * TCP port 5277 (the same link OpenAuto's wireless mode uses).
 */
class AaTransport private constructor(
    private val socket: Socket,
    input: InputStream,
    private val output: OutputStream,
) : AaLink {
    private val reader = AaFrameReader(BufferedInputStream(input, 64 * 1024))
    private val bufferedOutput = BufferedOutputStream(output, 64 * 1024)
    private val writeLock = Any()

    override fun readFrame(): AaFrame? = reader.readFrame()

    override fun writeFrames(frames: List<AaFrame>) {
        synchronized(writeLock) {
            frames.forEach { AaFraming.writeFrame(bufferedOutput, it) }
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        const val DEFAULT_PORT: Int = 5277

        fun connect(host: String, port: Int = DEFAULT_PORT, timeoutMs: Int = 10_000): AaTransport {
            val socket = Socket()
            socket.tcpNoDelay = true
            socket.soTimeout = 0
            runCatching { socket.sendBufferSize = 512 * 1024 }
            runCatching { socket.receiveBufferSize = 256 * 1024 }
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            return AaTransport(socket, socket.getInputStream(), socket.getOutputStream())
        }
    }
}
