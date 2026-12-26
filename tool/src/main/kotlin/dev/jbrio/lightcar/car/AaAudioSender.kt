package dev.jbrio.lightcar.car

import dev.jbrio.lightcar.CarAudio

/**
 * Media-audio capture path: paces 20 ms capture chunks (optional silence gate
 * and packing), converts them when the head unit's media stream differs from
 * 48 kHz stereo, and sends 20 ms Android Auto audio DATA messages.
 */
internal class AaAudioSender(
    private val table: AaChannelTable,
    private val sendPayload: (
        channelId: Int,
        messageType: AaMessageType,
        encrypted: Boolean,
        payload: ByteArray,
    ) -> Unit,
    private val log: (CarLogLevel, String) -> Unit,
) {
    @Volatile
    private var audioStreamLogged = false
    private var audioConverter: CarPcmConverter? = null
    private var audioConverterRate = -1
    private var audioConverterChannels = -1
    private val audioConvertLock = Any()
    private val mediaPacer = CarAudioPacer(
        chunkBytes = CarPcm.CAPTURE_SAMPLE_RATE / 50 * CarPcm.CAPTURE_CHANNELS * 2,
        packChunks = CarAudioTuning.PACK_CHUNKS,
        silentChunksBeforeGate = CarAudioTuning.SILENCE_GATE_CHUNKS,
    ) { pcm, offset, length -> deliverMediaAudio(pcm, offset, length) }

    fun sendMediaAudio(pcm: ByteArray) = sendMediaAudioPcm(pcm, pcm.size)

    /** Sends a captured PCM chunk on the car's media-audio channel. */
    fun sendMediaAudioPcm(pcm: ByteArray, length: Int) {
        if (length <= 0) return
        synchronized(audioConvertLock) { mediaPacer.offer(pcm, 0, length) }
    }

    /** Delivers paced media PCM in the head unit's format. Called with [audioConvertLock] held. */
    private fun deliverMediaAudio(pcm: ByteArray, offset: Int, length: Int) {
        val channel = table.ensureMediaAudioChannel() ?: return
        val config = table.mediaAudioConfig ?: synchronized(table.mediaLock) {
            table.mediaChannels[channel]?.let { it.audioConfigs.getOrNull(it.chosenIndex) }
        }
        if (config == null ||
            (config.sampleRate == CarPcm.CAPTURE_SAMPLE_RATE && config.channelCount == CarPcm.CAPTURE_CHANNELS)
        ) {
            sendAudioData(channel, pcm, offset, length)
        } else {
            val converter = audioConverter?.takeIf {
                audioConverterRate == config.sampleRate && audioConverterChannels == config.channelCount
            } ?: CarPcmConverter(
                CarPcm.CAPTURE_SAMPLE_RATE,
                CarPcm.CAPTURE_CHANNELS,
                config.sampleRate,
                config.channelCount,
            ).also {
                audioConverter = it
                audioConverterRate = config.sampleRate
                audioConverterChannels = config.channelCount
            }
            val converted = converter.convert(pcm, offset, length)
            sendPcmChunks(channel, converter.buffer, 0, converted, config.sampleRate, config.channelCount)
        }
    }

    /**
     * Sends a 48 kHz mono short sound (connection chime) using whichever audio
     * stream the head unit offers, converting to that stream's PCM format.
     */
    fun sendSystemAudio(pcm: ByteArray): Boolean {
        if (pcm.isEmpty()) return false
        val channel = table.audioChannel(AaEnums.AUDIO_SYSTEM)
            ?: table.audioChannel(AaEnums.AUDIO_GUIDANCE)
            ?: table.audioChannel(AaEnums.AUDIO_MEDIA)
            ?: return false
        val config = synchronized(table.mediaLock) {
            val media = table.mediaChannels[channel] ?: return false
            if (!media.started) return false
            media.audioConfigs.getOrNull(media.chosenIndex)
        }
        val rate = config?.sampleRate ?: CarAudio.SAMPLE_RATE
        val channels = config?.channelCount ?: CarAudio.CHANNELS
        val converted = CarPcm.convert16(pcm, CarAudio.SAMPLE_RATE, CarAudio.CHANNELS, rate, channels)
        sendPcmChunks(channel, converted, 0, converted.size, rate, channels)
        return true
    }

    private fun sendPcmChunks(
        channel: Int,
        pcm: ByteArray,
        offset: Int,
        length: Int,
        sampleRate: Int,
        channels: Int,
    ) {
        if (length <= 0) return
        val bytesPerFrame = channels * 2
        val bytesPerChunk = ((sampleRate * 20 / 1000).coerceAtLeast(1) * bytesPerFrame)
        var position = offset
        val end = offset + length
        while (position + bytesPerFrame <= end) {
            val available = end - position
            val chunkLength = minOf(bytesPerChunk, available)
            val aligned = (chunkLength / bytesPerFrame) * bytesPerFrame
            if (aligned <= 0) break
            sendAudioData(channel, pcm, position, aligned)
            position += aligned
        }
    }

    /**
     * Android Auto audio DATA: 2-byte message id, 8-byte big-endian timestamp
     * (microseconds) and 16-bit PCM. Paced by the head unit's ACK window.
     */
    private fun sendAudioData(channelId: Int, pcm: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        var media: AaChannelTable.MediaChannel? = null
        var firstChunk = false
        synchronized(table.mediaLock) {
            media = table.mediaChannels[channelId] ?: return
            if (!media.started) return
            if (media.unacked >= media.maxUnacked + 4) return
            media.unacked++
            if (!audioStreamLogged) {
                audioStreamLogged = true
                firstChunk = true
            }
        }
        if (firstChunk) {
            val audio = media ?: return
            val config = audio.audioConfigs.getOrNull(audio.chosenIndex)
            log(
                CarLogLevel.Info,
                "Sending audio PCM on channel $channelId" +
                    (config?.let { " (${it.sampleRate} Hz, ${it.channelCount} ch, ${it.bitDepth}-bit)" } ?: ""),
            )
        }
        val timestamp = System.nanoTime() / 1_000L
        val payload = ByteArray(2 + 8 + length)
        payload[0] = (AaMediaId.DATA ushr 8).toByte()
        payload[1] = AaMediaId.DATA.toByte()
        for (i in 0 until 8) {
            payload[2 + i] = ((timestamp ushr ((7 - i) * 8)) and 0xFF).toByte()
        }
        pcm.copyInto(payload, 10, offset, offset + length)
        sendPayload(channelId, AaMessageType.SPECIFIC, true, payload)
    }
}
