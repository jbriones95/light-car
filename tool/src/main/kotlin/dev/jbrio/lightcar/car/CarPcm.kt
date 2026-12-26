package dev.jbrio.lightcar.car

/**
 * Converts 16-bit PCM between the head unit's and the phone capture's channel
 * layouts.
 *
 * The hot path uses a reusable [CarPcmConverter] so 20 ms capture chunks do
 * not allocate new arrays on every send.
 */
internal object CarPcm {
    const val CAPTURE_SAMPLE_RATE = 48_000
    const val CAPTURE_CHANNELS = 2

    fun convert16(
        pcm: ByteArray,
        sourceRate: Int,
        sourceChannels: Int,
        targetRate: Int,
        targetChannels: Int,
    ): ByteArray {
        require(sourceRate > 0 && targetRate > 0 && sourceChannels > 0 && targetChannels > 0)
        val sourceFrames = pcm.size / (2 * sourceChannels)
        if (sourceFrames <= 0) return ByteArray(0)
        if (sourceRate == targetRate && sourceChannels == targetChannels) return pcm
        val converter = CarPcmConverter(sourceRate, sourceChannels, targetRate, targetChannels)
        val length = converter.convert(pcm, 0, pcm.size)
        return converter.buffer.copyOf(length)
    }
}

/**
 * Reusable 16-bit PCM converter. [buffer] is overwritten by each [convert]
 * call and is valid until the next call.
 */
internal class CarPcmConverter(
    private val sourceRate: Int,
    private val sourceChannels: Int,
    private val targetRate: Int,
    private val targetChannels: Int,
) {
    private var mono = ShortArray(0)
    private var out = ByteArray(0)
    private val step: Long

    init {
        require(sourceRate > 0 && targetRate > 0 && sourceChannels > 0 && targetChannels > 0)
        step = (sourceRate.toLong() shl 16) / targetRate
    }

    val buffer: ByteArray get() = out

    /** Converts [length] bytes from [pcm] starting at [offset]. Returns bytes written to [buffer]. */
    fun convert(pcm: ByteArray, offset: Int, length: Int): Int {
        val end = (offset + length).coerceAtMost(pcm.size)
        val sourceFrames = ((end - offset) / (2 * sourceChannels)).coerceAtLeast(0)
        if (sourceFrames == 0) return 0
        if (mono.size < sourceFrames) mono = ShortArray(sourceFrames)
        val monoBuffer = mono

        var position = offset
        for (frame in 0 until sourceFrames) {
            var sum = 0
            for (channel in 0 until sourceChannels) {
                val low = pcm[position].toInt() and 0xFF
                val high = pcm[position + 1].toInt()
                sum += (low or (high shl 8)).toShort().toInt()
                position += 2
            }
            monoBuffer[frame] = (sum / sourceChannels).toShort()
        }

        val outFrames = ((sourceFrames.toLong() * targetRate) / sourceRate).toInt().coerceAtLeast(1)
        val outBytes = outFrames * targetChannels * 2
        if (out.size < outBytes) out = ByteArray(outBytes)
        val outBuffer = out
        var dst = 0
        var pos = 0L
        for (frame in 0 until outFrames) {
            val first = (pos ushr 16).toInt().let { if (it >= sourceFrames) sourceFrames - 1 else it }
            val second = if (first + 1 < sourceFrames) first + 1 else first
            val fraction = (pos and 0xFFFFL).toInt()
            val a = monoBuffer[first].toInt()
            val b = monoBuffer[second].toInt()
            val interpolated = a + (((b - a).toLong() * fraction) shr 16).toInt()
            val value = interpolated.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            val low = (value and 0xFF).toByte()
            val high = ((value shr 8) and 0xFF).toByte()
            outBuffer[dst++] = low
            outBuffer[dst++] = high
            for (channel in 1 until targetChannels) {
                outBuffer[dst++] = low
                outBuffer[dst++] = high
            }
            pos += step
        }
        return outBytes
    }
}
