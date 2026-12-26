package dev.jbrio.lightcar.car

/**
 * Queues H.264 access units and drains them in the head unit's ACK window.
 * The queue and codec config share [AaChannelTable.mediaLock] with the
 * channel state they are checked against.
 */
internal class AaVideoPump(
    private val table: AaChannelTable,
    private val canSend: () -> Boolean,
    private val stopped: () -> Boolean,
    private val sendData: (channelId: Int, body: ByteArray) -> Unit,
    private val sendConfig: (channelId: Int, data: ByteArray) -> Unit,
) {
    private val queue = ArrayDeque<CarVideoFrame>()
    private var codecConfig: ByteArray? = null

    fun offer(timestampMicros: Long, h264: ByteArray) {
        if (h264.isEmpty()) return
        synchronized(table.mediaLock) {
            if (queue.size >= 12) queue.removeFirst()
            queue.addLast(CarVideoFrame(timestampMicros, h264))
        }
        pump()
    }

    fun updateCodecConfig(data: ByteArray) {
        if (data.isEmpty()) return
        val channel = synchronized(table.mediaLock) {
            codecConfig = data
            val media = table.videoChannel ?: return
            if (!media.started) return
            media.id
        }
        sendConfig(channel, data)
    }

    /** Sends a previously stored SPS/PPS when the video channel starts. */
    fun sendStoredCodecConfig(channelId: Int) {
        val config = synchronized(table.mediaLock) { codecConfig } ?: return
        sendConfig(channelId, config)
    }

    fun pump() {
        while (true) {
            val media: AaChannelTable.MediaChannel
            val frame: CarVideoFrame
            synchronized(table.mediaLock) {
                val current = table.videoChannel ?: return
                if (!current.started || !current.focused) return
                if (!canSend()) return
                if (current.unacked >= current.maxUnacked || queue.isEmpty()) return
                frame = queue.removeFirst()
                current.unacked++
                media = current
            }
            val body = ByteArray(8 + frame.h264.size)
            for (i in 0 until 8) {
                body[i] = ((frame.timestampMicros ushr ((7 - i) * 8)) and 0xFF).toByte()
            }
            frame.h264.copyInto(body, 8)
            sendData(media.id, body)
            if (stopped()) return
        }
    }
}
