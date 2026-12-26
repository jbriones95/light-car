package dev.jbrio.lightcar.video

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer

/** Output metadata copied out of MediaCodec.BufferInfo. */
internal class AvcCodecOutput {
    var offset: Int = 0
    var size: Int = 0
    var presentationTimeUs: Long = 0
    var flags: Int = 0
}

internal class AvcCodecConfig(
    val csd0: ByteArray?,
    val csd1: ByteArray?,
)

/** Narrow MediaCodec surface, so H264Encoder can be tested on the host. */
internal interface AvcCodec {
    fun colorFormats(): IntArray
    fun configure(width: Int, height: Int, colorFormat: Int, bitrate: Int, fps: Int)
    fun start()
    fun dequeueInputBuffer(timeoutUs: Long): Int
    fun getInputBuffer(index: Int): ByteBuffer?
    fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int)
    fun dequeueOutputBuffer(info: AvcCodecOutput, timeoutUs: Long): Int
    fun outputConfig(): AvcCodecConfig?
    fun getOutputBuffer(index: Int): ByteBuffer?
    fun releaseOutputBuffer(index: Int, render: Boolean)
    fun stop()
    fun release()
}

/** Production [AvcCodec] backed by Android's MediaCodec AVC encoder. */
internal class MediaCodecAvcCodec : AvcCodec {
    private val mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val bufferInfo = MediaCodec.BufferInfo()

    override fun colorFormats(): IntArray =
        mediaCodec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).colorFormats

    override fun configure(width: Int, height: Int, colorFormat: Int, bitrate: Int, fps: Int) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    override fun start() = mediaCodec.start()

    override fun dequeueInputBuffer(timeoutUs: Long): Int = mediaCodec.dequeueInputBuffer(timeoutUs)

    override fun getInputBuffer(index: Int): ByteBuffer? = mediaCodec.getInputBuffer(index)

    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
        mediaCodec.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
    }

    override fun dequeueOutputBuffer(info: AvcCodecOutput, timeoutUs: Long): Int {
        val index = mediaCodec.dequeueOutputBuffer(bufferInfo, timeoutUs)
        info.offset = bufferInfo.offset
        info.size = bufferInfo.size
        info.presentationTimeUs = bufferInfo.presentationTimeUs
        info.flags = bufferInfo.flags
        return index
    }

    override fun outputConfig(): AvcCodecConfig? {
        val format = mediaCodec.outputFormat
        val csd0 = format.getByteBuffer("csd-0")?.let { buffer ->
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        }
        val csd1 = format.getByteBuffer("csd-1")?.let { buffer ->
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        }
        return AvcCodecConfig(csd0, csd1)
    }

    override fun getOutputBuffer(index: Int): ByteBuffer? = mediaCodec.getOutputBuffer(index)

    override fun releaseOutputBuffer(index: Int, render: Boolean) = mediaCodec.releaseOutputBuffer(index, render)

    override fun stop() = mediaCodec.stop()

    override fun release() = mediaCodec.release()
}
