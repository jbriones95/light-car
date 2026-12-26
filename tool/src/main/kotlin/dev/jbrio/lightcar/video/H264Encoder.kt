package dev.jbrio.lightcar.video

import android.media.MediaCodec
import android.media.MediaCodecInfo

/** One encoder surface used by [VideoPipeline]. */
internal interface VideoPipelineEncoder {
    fun start()
    fun encodeArgb(
        pixels: IntArray,
        presentationTimeUs: Long,
        onAccessUnit: (Long, ByteArray) -> Unit,
    ): Boolean
    fun drainOutput(onAccessUnit: (Long, ByteArray) -> Unit)
    fun stop()
}

/**
 * H.264 encoder for the Android Auto video channel.
 *
 * The encoder is fed ARGB frames and converts them directly into the layout
 * chosen for MediaCodec, reusing one conversion buffer for the whole stream.
 * SPS/PPS are cached from the encoder and re-attached to every IDR so a head
 * unit that joins late can still decode.
 */
internal class H264Encoder internal constructor(
    private val width: Int,
    private val height: Int,
    private val bitrate: Int = 2_000_000,
    private val fps: Int = 15,
    /** Called with SPS/PPS in Annex B form, to send as the CODEC_CONFIG message. */
    private val onCodecConfig: (ByteArray) -> Unit = {},
    private val codecFactory: () -> AvcCodec,
) : VideoPipelineEncoder {
    constructor(
        width: Int,
        height: Int,
        bitrate: Int = 2_000_000,
        fps: Int = 15,
        onCodecConfig: (ByteArray) -> Unit = {},
    ) : this(
        width = width,
        height = height,
        bitrate = bitrate,
        fps = fps,
        onCodecConfig = onCodecConfig,
        codecFactory = { MediaCodecAvcCodec() },
    )

    private enum class InputLayout { I420, NV12 }

    private var codec: AvcCodec? = null
    private val bufferInfo = AvcCodecOutput()
    private var config: ByteArray? = null
    private var colorFormat: Int = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
    private var inputLayout: InputLayout = InputLayout.NV12
    private var yuvBuffer: ByteArray = ByteArray(0)
    private var yuvSize: Int = 0

    override fun start() {
        val newCodec = codecFactory()
        try {
            colorFormat = pickColorFormat(newCodec.colorFormats())
            inputLayout = when (colorFormat) {
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar -> InputLayout.I420
                else -> InputLayout.NV12
            }
            yuvSize = YuvConverter.frameSize(width, height)
            if (yuvBuffer.size < yuvSize) yuvBuffer = ByteArray(yuvSize)

            newCodec.configure(width, height, colorFormat, bitrate, fps)
            newCodec.start()
            codec = newCodec
        } catch (error: Throwable) {
            runCatching { newCodec.release() }
            throw error
        }
    }

    /**
     * Encodes one ARGB frame. [onAccessUnit] receives the presentation time and
     * Annex B bytes of every finished access unit. Returns false when no input
     * buffer was available and the caller should retry later.
     */
    override fun encodeArgb(
        pixels: IntArray,
        presentationTimeUs: Long,
        onAccessUnit: (Long, ByteArray) -> Unit,
    ): Boolean {
        val active = codec ?: return false
        drain(active, onAccessUnit)

        val inputIndex = active.dequeueInputBuffer(10_000)
        if (inputIndex < 0) return false
        val input = active.getInputBuffer(inputIndex) ?: return false
        when (inputLayout) {
            InputLayout.I420 -> YuvConverter.argbToI420(pixels, width, height, yuvBuffer)
            InputLayout.NV12 -> YuvConverter.argbToNv12(pixels, width, height, yuvBuffer)
        }
        input.clear()
        input.put(yuvBuffer, 0, yuvSize)
        active.queueInputBuffer(inputIndex, 0, yuvSize, presentationTimeUs, 0)
        drain(active, onAccessUnit)
        return true
    }

    /** Drains delayed encoder output without submitting a new frame. */
    override fun drainOutput(onAccessUnit: (Long, ByteArray) -> Unit) {
        val active = codec ?: return
        drain(active, onAccessUnit)
    }

    override fun stop() {
        val active = codec ?: return
        codec = null
        runCatching { active.stop() }
        runCatching { active.release() }
    }

    private fun drain(active: AvcCodec, onAccessUnit: (Long, ByteArray) -> Unit) {
        while (true) {
            val index = active.dequeueOutputBuffer(bufferInfo, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return

                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val output = active.outputConfig()
                    H264AnnexB.config(output?.csd0, output?.csd1)?.let { storeConfig(it) }
                }

                index >= 0 -> {
                    val output = active.getOutputBuffer(index)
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
                    active.releaseOutputBuffer(index, false)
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
