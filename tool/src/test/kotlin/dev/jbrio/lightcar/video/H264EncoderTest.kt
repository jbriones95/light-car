package dev.jbrio.lightcar.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class H264EncoderTest {

    private sealed interface OutputStep {
        data class Format(val config: AvcCodecConfig) : OutputStep
        data class Frame(val bytes: ByteArray, val presentationTimeUs: Long, val flags: Int) : OutputStep
    }

    private class FakeAvcCodec(
        private val formats: IntArray = intArrayOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
        ),
    ) : AvcCodec {
        val input: ByteBuffer = ByteBuffer.allocate(64 * 1024)
        val queued = mutableListOf<Pair<ByteArray, Long>>()
        private val steps = ArrayDeque<OutputStep>()
        private val outputBuffers = HashMap<Int, ByteBuffer>()
        var configuredColorFormat: Int = -1
        var configureFailure: Throwable? = null
        var inputAvailable: Boolean = true
        var outputConfig: AvcCodecConfig? = null
        var started: Boolean = false
        var stopped: Boolean = false
        var released: Boolean = false
        var releasedOutputs: Int = 0
        private var nextOutputIndex = 10

        fun queueConfig(config: AvcCodecConfig) {
            steps.addLast(OutputStep.Format(config))
        }

        fun queueFrame(bytes: ByteArray, presentationTimeUs: Long, flags: Int = 0) {
            steps.addLast(OutputStep.Frame(bytes, presentationTimeUs, flags))
        }

        override fun colorFormats(): IntArray = formats

        override fun configure(width: Int, height: Int, colorFormat: Int, bitrate: Int, fps: Int) {
            configureFailure?.let { throw it }
            configuredColorFormat = colorFormat
        }

        override fun start() {
            started = true
        }

        override fun dequeueInputBuffer(timeoutUs: Long): Int =
            if (inputAvailable) 0 else MediaCodec.INFO_TRY_AGAIN_LATER

        override fun getInputBuffer(index: Int): ByteBuffer? = if (inputAvailable) input else null

        override fun queueInputBuffer(
            index: Int,
            offset: Int,
            size: Int,
            presentationTimeUs: Long,
            flags: Int,
        ) {
            val bytes = ByteArray(size)
            val copy = input.duplicate()
            copy.position(offset)
            copy.get(bytes)
            queued += bytes to presentationTimeUs
        }

        override fun dequeueOutputBuffer(info: AvcCodecOutput, timeoutUs: Long): Int {
            val step = steps.removeFirstOrNull() ?: return MediaCodec.INFO_TRY_AGAIN_LATER
            return when (step) {
                is OutputStep.Format -> {
                    outputConfig = step.config
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                }

                is OutputStep.Frame -> {
                    info.offset = 0
                    info.size = step.bytes.size
                    info.presentationTimeUs = step.presentationTimeUs
                    info.flags = step.flags
                    val index = nextOutputIndex++
                    outputBuffers[index] = ByteBuffer.wrap(step.bytes)
                    index
                }
            }
        }

        override fun outputConfig(): AvcCodecConfig? = outputConfig

        override fun getOutputBuffer(index: Int): ByteBuffer? = outputBuffers[index]

        override fun releaseOutputBuffer(index: Int, render: Boolean) {
            outputBuffers.remove(index)
            releasedOutputs++
        }

        override fun stop() {
            stopped = true
        }

        override fun release() {
            released = true
        }
    }

    @Test
    fun `planar codec receives I420 pixels and the presentation timestamp`() {
        val codec = FakeAvcCodec()
        val encoder = H264Encoder(2, 2, codecFactory = { codec })
        encoder.start()

        assertEquals(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar, codec.configuredColorFormat)
        assertTrue(codec.started)

        val pixels = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFFFF.toInt())
        assertTrue(encoder.encodeArgb(pixels, 123_456L) { _, _ -> })

        val (bytes, timestamp) = codec.queued.single()
        assertEquals(123_456L, timestamp)
        assertContentEquals(YuvConverter.argbToI420(pixels, 2, 2), bytes)
    }

    @Test
    fun `semi-planar codec receives NV12 pixels`() {
        val codec = FakeAvcCodec(
            intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar),
        )
        val encoder = H264Encoder(2, 2, codecFactory = { codec })
        encoder.start()

        val pixels = intArrayOf(0xFF102030.toInt(), 0xFF405060.toInt(), 0xFF708090.toInt(), 0xFFA0B0C0.toInt())
        assertTrue(encoder.encodeArgb(pixels, 7L) { _, _ -> })

        assertContentEquals(YuvConverter.argbToNv12(pixels, 2, 2), codec.queued.single().first)
    }

    @Test
    fun `codec config is emitted once and attached to IDR frames`() {
        val codec = FakeAvcCodec()
        val configs = mutableListOf<ByteArray>()
        val encoder = H264Encoder(2, 2, onCodecConfig = { configs += it }, codecFactory = { codec })
        encoder.start()

        val csd0 = byteArrayOf(0, 0, 0, 1, 0x67, 0x11)
        val csd1 = byteArrayOf(0, 0, 0, 1, 0x68, 0x22)
        val config = csd0 + csd1
        codec.queueConfig(AvcCodecConfig(csd0, csd1))
        codec.queueFrame(byteArrayOf(0, 0, 0, 3, 0x65, 0x01, 0x02), 50L)

        val frames = mutableListOf<Pair<Long, ByteArray>>()
        encoder.drainOutput { timestamp, bytes -> frames += timestamp to bytes }

        assertContentEquals(config, configs.single())
        assertEquals(50L, frames.single().first)
        assertContentEquals(config + byteArrayOf(0, 0, 0, 1, 0x65, 0x01, 0x02), frames.single().second)

        // A second format notification with the same parameter sets is ignored,
        // and a non-IDR frame does not receive the config again.
        codec.queueConfig(AvcCodecConfig(csd0, csd1))
        codec.queueFrame(byteArrayOf(0, 0, 0, 2, 0x41, 0x03), 100L)
        encoder.drainOutput { timestamp, bytes -> frames += timestamp to bytes }

        assertEquals(1, configs.size)
        assertContentEquals(byteArrayOf(0, 0, 0, 1, 0x41, 0x03), frames.last().second)
        assertEquals(2, codec.releasedOutputs)
    }

    @Test
    fun `codec config buffers are stored instead of delivered as a frame`() {
        val codec = FakeAvcCodec()
        val configs = mutableListOf<ByteArray>()
        val encoder = H264Encoder(2, 2, onCodecConfig = { configs += it }, codecFactory = { codec })
        encoder.start()

        val parameterSets = byteArrayOf(0, 0, 0, 1, 0x67, 0x42)
        codec.queueFrame(parameterSets, 1L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
        val frames = mutableListOf<Pair<Long, ByteArray>>()
        encoder.drainOutput { timestamp, bytes -> frames += timestamp to bytes }
        assertContentEquals(parameterSets, configs.single())
        assertTrue(frames.isEmpty())

        codec.queueFrame(byteArrayOf(0, 0, 0, 1, 0x65, 0x44), 2L)
        encoder.drainOutput { timestamp, bytes -> frames += timestamp to bytes }
        assertContentEquals(parameterSets + byteArrayOf(0, 0, 0, 1, 0x65, 0x44), frames.single().second)
    }

    @Test
    fun `no input buffer leaves the frame queued for a retry`() {
        val codec = FakeAvcCodec()
        codec.inputAvailable = false
        val encoder = H264Encoder(2, 2, codecFactory = { codec })
        encoder.start()

        assertFalse(encoder.encodeArgb(IntArray(4), 10L) { _, _ -> })
        assertTrue(codec.queued.isEmpty())
    }

    @Test
    fun `failed configure releases the codec and surfaces the error`() {
        val codec = FakeAvcCodec()
        codec.configureFailure = IllegalStateException("encoder unavailable")
        val encoder = H264Encoder(2, 2, codecFactory = { codec })

        val error = assertFailsWith<IllegalStateException> { encoder.start() }
        assertEquals("encoder unavailable", error.message)
        assertTrue(codec.released)
    }

    @Test
    fun `stop releases the active codec and ignores a second stop`() {
        val codec = FakeAvcCodec()
        val encoder = H264Encoder(2, 2, codecFactory = { codec })
        encoder.start()
        encoder.stop()
        encoder.stop()

        assertTrue(codec.stopped)
        assertTrue(codec.released)
    }
}
