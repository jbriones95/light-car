package dev.jbrio.lightcar.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat

/**
 * H.264 encoder for the Android Auto video channel.
 *
 * The encoder is fed planar I420 frames and forwards Annex B access units.
 * SPS/PPS are cached from the encoder and re-attached to every IDR so a head
 * unit that joins late can still decode.
 */
class H264Encoder(
    private val width: Int,
    private val height: Int,
    private val bitrate: Int = 2_000_000,
    private val fps: Int = 15,
    /** Called with SPS/PPS in Annex B form, to send as the CODEC_CONFIG message. */
    private val onCodecConfig: (ByteArray) -> Unit = {},
) {
    private var codec: MediaCodec? = null
    private val bufferInfo = MediaCodec.BufferInfo()
    private var config: ByteArray? = null
    private var colorFormat: Int = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible

    fun start() {
        val mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val capabilities = mediaCodec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            colorFormat = pickColorFormat(capabilities.colorFormats)

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            mediaCodec.start()
            codec = mediaCodec
        } catch (error: Throwable) {
            runCatching { mediaCodec.release() }
            throw error
        }
    }

    /**
     * Encodes one I420 frame. [onAccessUnit] receives the presentation time and
     * Annex B bytes of every finished access unit.
     */
    fun encode(
        i420: ByteArray,
        presentationTimeUs: Long,
        onAccessUnit: (Long, ByteArray) -> Unit,
    ) {
        val mediaCodec = codec ?: return
        drain(mediaCodec, onAccessUnit)

        val inputIndex = mediaCodec.dequeueInputBuffer(10_000)
        if (inputIndex >= 0) {
            val input = mediaCodec.getInputBuffer(inputIndex) ?: return
            val data = when (colorFormat) {
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar ->
                    YuvConverter.i420ToNv12(i420, width, height)

                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar -> i420
                else -> YuvConverter.i420ToNv12(i420, width, height)
            }
            input.clear()
            input.put(data)
            mediaCodec.queueInputBuffer(inputIndex, 0, data.size, presentationTimeUs, 0)
        }
        drain(mediaCodec, onAccessUnit)
    }

    fun stop() {
        val mediaCodec = codec ?: return
        codec = null
        runCatching { mediaCodec.stop() }
        runCatching { mediaCodec.release() }
    }

    private fun drain(mediaCodec: MediaCodec, onAccessUnit: (Long, ByteArray) -> Unit) {
        while (true) {
            val index = mediaCodec.dequeueOutputBuffer(bufferInfo, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return

                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = mediaCodec.outputFormat
                    val csd0 = format.getByteBuffer("csd-0")?.let { buffer ->
                        ByteArray(buffer.remaining()).also { buffer.get(it) }
                    }
                    val csd1 = format.getByteBuffer("csd-1")?.let { buffer ->
                        ByteArray(buffer.remaining()).also { buffer.get(it) }
                    }
                    H264AnnexB.config(csd0, csd1)?.let { storeConfig(it) }
                }

                index >= 0 -> {
                    val output = mediaCodec.getOutputBuffer(index)
                    if (output != null && bufferInfo.size > 0) {
                        output.position(bufferInfo.offset)
                        output.limit(bufferInfo.offset + bufferInfo.size)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            val csd = ByteArray(bufferInfo.size).also { output.get(it) }
                            H264AnnexB.config(csd, null)?.let { storeConfig(it) }
                        } else {
                            val accessUnit = ByteArray(bufferInfo.size).also { output.get(it) }
                            val annexB = H264AnnexB.withConfig(config, H264AnnexB.normalize(accessUnit))
                            onAccessUnit(bufferInfo.presentationTimeUs, annexB)
                        }
                    }
                    mediaCodec.releaseOutputBuffer(index, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }

                else -> return
            }
        }
    }

    private fun storeConfig(newConfig: ByteArray) {
        if (newConfig.contentEquals(config)) return
        config = newConfig
        onCodecConfig(newConfig)
    }

    private fun pickColorFormat(available: IntArray): Int {
        val preferred = intArrayOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
        )
        return preferred.firstOrNull { it in available } ?: MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
    }
}
