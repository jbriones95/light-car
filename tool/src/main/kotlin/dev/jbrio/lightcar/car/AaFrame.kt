package dev.jbrio.lightcar.car

import java.io.EOFException
import java.io.InputStream

/**
 * Android Auto wire framing.
 *
 * Every AA message is carried in one or more frames. A frame starts with a
 * two byte header:
 *
 * ```
 * byte 0: channel id
 * byte 1: frame type (bits 0-1) | message type (bit 2) | encryption (bit 3)
 * ```
 *
 * followed by a 2 byte payload size. The first frame of a split message also
 * carries the 4 byte total (plain) message size, making its size field 6 bytes.
 *
 * This codec is intentionally transport agnostic: it works on already
 * (de)crypted payloads so [AaSession] can run each frame through TLS exactly
 * like the reference AASDK implementation does.
 */
enum class AaFrameType(val bits: Int) {
    MIDDLE(0x00),
    FIRST(0x01),
    LAST(0x02),
    BULK(0x03),
}

enum class AaMessageType(val bit: Int) {
    SPECIFIC(0x00),
    CONTROL(0x04),
}

enum class AaEncryption(val bit: Int) {
    PLAIN(0x00),
    ENCRYPTED(0x08),
}

data class AaFrameHeader(
    val channelId: Int,
    val frameType: AaFrameType,
    val messageType: AaMessageType,
    val encryption: AaEncryption,
) {
    fun flags(): Int = frameType.bits or messageType.bit or encryption.bit

    fun toBytes(): ByteArray =
        byteArrayOf((channelId and 0xFF).toByte(), flags().toByte())

    companion object {
        const val SIZE: Int = 2

        fun parse(channelId: Int, flags: Int): AaFrameHeader {
            val frameType = AaFrameType.entries.firstOrNull { it.bits == (flags and 0x03) }
                ?: throw AaProtocolException("Unknown frame type bits: ${flags and 0x03}")
            val messageType = if (flags and AaMessageType.CONTROL.bit != 0) {
                AaMessageType.CONTROL
            } else {
                AaMessageType.SPECIFIC
            }
            val encryption = if (flags and AaEncryption.ENCRYPTED.bit != 0) {
                AaEncryption.ENCRYPTED
            } else {
                AaEncryption.PLAIN
            }
            return AaFrameHeader(channelId, frameType, messageType, encryption)
        }
    }
}

/** A single frame read from, or written to, the transport. */
data class AaFrame(
    val header: AaFrameHeader,
    val payload: ByteArray,
    /** Only set on the first frame of a split message. */
    val totalSize: Int? = null,
)

class AaProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

object AaFraming {
    /**
     * Largest whole frame (header included) the official phone sends; some
     * head units size their receive buffer to it (AARE `Frame.MAX_FRAME`).
     */
    const val MAX_FRAME: Int = 16128

    /** Bytes a TLS 1.2 AES-GCM record adds: 5 header + 8 explicit nonce + 16 tag. */
    const val TLS_OVERHEAD: Int = 5 + 8 + 16

    /**
     * Largest plaintext chunk per frame, so an encrypted frame (8 bytes of
     * framing + TLS record) never exceeds [MAX_FRAME].
     */
    const val MAX_FRAME_PAYLOAD: Int = MAX_FRAME - 8 - TLS_OVERHEAD

    /**
     * Splits [payload] into frames. [encrypt] is applied to every chunk
     * separately, mirroring the reference implementation where each frame is
     * its own TLS record. The returned frames are ready to be written.
     */
    fun encode(
        channelId: Int,
        messageType: AaMessageType,
        encryption: AaEncryption,
        payload: ByteArray,
        encrypt: ((ByteArray) -> ByteArray)? = null,
    ): List<AaFrame> {
        require(channelId in 0..255) { "channel id out of range: $channelId" }
        if (encryption == AaEncryption.ENCRYPTED) {
            requireNotNull(encrypt) { "encrypted message needs an encrypt function" }
        }
        val chunks = if (payload.size < MAX_FRAME_PAYLOAD) {
            listOf(payload)
        } else {
            val result = mutableListOf<ByteArray>()
            var offset = 0
            while (offset < payload.size) {
                val size = minOf(MAX_FRAME_PAYLOAD, payload.size - offset)
                result += payload.copyOfRange(offset, offset + size)
                offset += size
            }
            result
        }
        return chunks.mapIndexed { index, chunk ->
            val frameType = when {
                chunks.size == 1 -> AaFrameType.BULK
                index == 0 -> AaFrameType.FIRST
                index == chunks.lastIndex -> AaFrameType.LAST
                else -> AaFrameType.MIDDLE
            }
            val wirePayload = if (encryption == AaEncryption.ENCRYPTED) {
                encrypt!!(chunk)
            } else {
                chunk
            }
            AaFrame(
                header = AaFrameHeader(channelId, frameType, messageType, encryption),
                payload = wirePayload,
                totalSize = if (frameType == AaFrameType.FIRST) payload.size else null,
            )
        }
    }

    fun encodeToBytes(
        channelId: Int,
        messageType: AaMessageType,
        encryption: AaEncryption,
        payload: ByteArray,
        encrypt: ((ByteArray) -> ByteArray)? = null,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        encode(channelId, messageType, encryption, payload, encrypt).forEach { writeFrame(out, it) }
        return out.toByteArray()
    }

    /** Writes every frame and flushes once, avoiding a flush per split frame. */
    fun writeFrames(out: java.io.OutputStream, frames: List<AaFrame>) {
        frames.forEach { writeFrame(out, it) }
        out.flush()
    }

    fun writeFrame(out: java.io.OutputStream, frame: AaFrame) {
        out.write(frame.header.toBytes())
        val size = frame.payload.size
        out.write((size ushr 8) and 0xFF)
        out.write(size and 0xFF)
        if (frame.header.frameType == AaFrameType.FIRST) {
            val total = frame.totalSize
                ?: throw AaProtocolException("FIRST frame without a total size")
            out.write((total ushr 24) and 0xFF)
            out.write((total ushr 16) and 0xFF)
            out.write((total ushr 8) and 0xFF)
            out.write(total and 0xFF)
        }
        out.write(frame.payload)
    }
}

/** Reads frames from a blocking stream, reassembling nothing. */
class AaFrameReader(private val input: InputStream) {

    /** Returns null on a clean end of stream before a header starts. */
    fun readFrame(): AaFrame? {
        val channelId = input.read()
        if (channelId == -1) return null
        val flags = input.read()
        if (flags == -1) throw EOFException("Truncated frame header")
        val header = AaFrameHeader.parse(channelId, flags)

        val sizeBytes = readFully(if (header.frameType == AaFrameType.FIRST) 6 else 2)
        val size = ((sizeBytes[0].toInt() and 0xFF) shl 8) or (sizeBytes[1].toInt() and 0xFF)
        val totalSize = if (header.frameType == AaFrameType.FIRST) {
            ((sizeBytes[2].toInt() and 0xFF) shl 24) or
                ((sizeBytes[3].toInt() and 0xFF) shl 16) or
                ((sizeBytes[4].toInt() and 0xFF) shl 8) or
                (sizeBytes[5].toInt() and 0xFF)
        } else {
            null
        }
        if (size < 0 || size > MAX_WIRE_FRAME_PAYLOAD) {
            throw AaProtocolException("Frame payload too large: $size")
        }
        return AaFrame(header, readFully(size), totalSize)
    }

    private fun readFully(size: Int): ByteArray {
        val buffer = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(buffer, read, size - read)
            if (n == -1) throw EOFException("Truncated frame: expected $size bytes, got $read")
            read += n
        }
        return buffer
    }

    companion object {
        /**
         * Encrypted frames carry a full TLS record around at most
         * [AaFraming.MAX_FRAME_PAYLOAD] plain bytes, so the wire size is
         * bounded by the official maximum frame size.
         */
        const val MAX_WIRE_FRAME_PAYLOAD: Int = AaFraming.MAX_FRAME - 8
    }
}

/**
 * Reassembles one logical message from frames. Channels are interleaved on a
 * single stream, so each channel gets its own assembler.
 */
class AaMessageAssembler {
    private class PendingMessage(
        val totalSize: Int?,
        val out: java.io.ByteArrayOutputStream,
    )

    private val pending = LinkedHashMap<Int, PendingMessage>()

    /**
     * Adds a frame payload and returns the complete message once finished.
     * [totalSize] is the declared plain message size from a FIRST frame.
     */
    fun append(
        header: AaFrameHeader,
        payload: ByteArray,
        totalSize: Int? = null,
    ): AssembledMessage? {
        if (payload.size > MAX_MESSAGE_SIZE) {
            throw AaProtocolException("Message exceeds ${MAX_MESSAGE_SIZE} bytes")
        }
        when (header.frameType) {
            AaFrameType.BULK -> {
                // A whole message replaces only any partial message on this
                // channel; other channels may still be mid-message.
                pending.remove(header.channelId)
                return AssembledMessage(header.channelId, header.messageType, payload)
            }

            AaFrameType.FIRST -> {
                if (totalSize != null) {
                    if (totalSize <= 0 || totalSize > MAX_MESSAGE_SIZE) {
                        throw AaProtocolException("Invalid message size: $totalSize")
                    }
                    if (payload.size > totalSize) {
                        throw AaProtocolException(
                            "FIRST frame is ${payload.size} bytes, larger than declared total $totalSize",
                        )
                    }
                }
                val out = java.io.ByteArrayOutputStream(
                    (totalSize ?: payload.size).coerceAtLeast(payload.size).coerceAtLeast(64),
                )
                out.write(payload)
                pending[header.channelId] = PendingMessage(totalSize, out)
                return null
            }

            AaFrameType.MIDDLE, AaFrameType.LAST -> {
                val entry = pending[header.channelId]
                    ?: throw AaProtocolException(
                        "Got a ${header.frameType} frame on channel ${header.channelId} without a FIRST frame"
                    )
                val nextSize = entry.out.size() + payload.size
                if (nextSize > MAX_MESSAGE_SIZE) {
                    throw AaProtocolException("Message exceeds ${MAX_MESSAGE_SIZE} bytes")
                }
                if (entry.totalSize != null && nextSize > entry.totalSize) {
                    throw AaProtocolException(
                        "Message exceeds its declared size ${entry.totalSize}",
                    )
                }
                entry.out.write(payload)
                if (header.frameType == AaFrameType.LAST) {
                    pending.remove(header.channelId)
                    if (entry.totalSize != null && entry.out.size() != entry.totalSize) {
                        throw AaProtocolException(
                            "Message ended at ${entry.out.size()} bytes, expected ${entry.totalSize}",
                        )
                    }
                    return AssembledMessage(header.channelId, header.messageType, entry.out.toByteArray())
                }
                if (entry.totalSize != null && entry.out.size() == entry.totalSize) {
                    throw AaProtocolException(
                        "MIDDLE frame completed a ${entry.totalSize} byte message without a LAST frame",
                    )
                }
                return null
            }
        }
    }

    fun reset() {
        pending.clear()
    }

    companion object {
        /** Upper bound for one reassembled message, across all of its frames. */
        const val MAX_MESSAGE_SIZE: Int = 4 * 1024 * 1024
    }
}

data class AssembledMessage(
    val channelId: Int,
    val messageType: AaMessageType,
    val payload: ByteArray,
) {
    /** Every AA message starts with a big-endian 16 bit message id. */
    fun messageId(): Int =
        ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)

    fun body(): ByteArray = payload.copyOfRange(2, payload.size)
}
