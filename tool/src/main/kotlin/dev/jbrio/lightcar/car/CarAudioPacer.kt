package dev.jbrio.lightcar.car

/**
 * Switches for the media audio path. They stay off until a head unit has
 * confirmed the behaviour: the gate stops sending after a silent spell, and
 * packing sends two 20 ms captures as one 40 ms DATA message.
 */
internal object CarAudioTuning {
    /** Silent 20 ms chunks sent before the gate closes. 0 keeps the gate off. */
    const val SILENCE_GATE_CHUNKS = 0

    /** Captured chunks combined into one DATA message. 1 keeps 20 ms messages. */
    const val PACK_CHUNKS = 1
}

/**
 * Paces captured 16-bit PCM before it is sent to the head unit.
 *
 * - With the gate on, chunks stop going out after [silentChunksBeforeGate]
 *   silent chunks in a row. The last [preRollChunks] chunks are replayed when
 *   sound returns, so the start of a song or a spoken word is not clipped.
 * - With [packChunks] above 1, chunks are joined before [emit] is called.
 *
 * [emit] receives `(buffer, offset, length)`; the buffer is only valid for the
 * duration of the call.
 */
internal class CarAudioPacer(
    private val chunkBytes: Int,
    private val packChunks: Int = 1,
    private val silentChunksBeforeGate: Int = 0,
    private val preRollChunks: Int = 3,
    private val emit: (ByteArray, Int, Int) -> Unit,
) {
    private val ring = Array(preRollChunks) { ByteArray(chunkBytes) }
    private val ringLengths = IntArray(preRollChunks)
    private var ringNext = 0
    private var ringCount = 0

    private var pack = ByteArray(chunkBytes * packChunks.coerceAtLeast(1))
    private var packLength = 0

    private var silentRun = 0
    private var gated = false

    @Synchronized
    fun offer(pcm: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        if (silentChunksBeforeGate > 0) {
            if (isSilent(pcm, offset, length)) {
                silentRun++
                if (silentRun > silentChunksBeforeGate) {
                    if (!gated) {
                        flush()
                        gated = true
                    }
                    remember(pcm, offset, length)
                    return
                }
            } else {
                if (gated) {
                    gated = false
                    replayPreRoll()
                }
                silentRun = 0
            }
        }
        append(pcm, offset, length)
        remember(pcm, offset, length)
    }

    /** Sends whatever is waiting in the pack buffer. */
    @Synchronized
    fun flush() {
        if (packLength > 0) {
            val length = packLength
            packLength = 0
            emit(pack, 0, length)
        }
    }

    private fun append(pcm: ByteArray, offset: Int, length: Int) {
        if (packChunks <= 1) {
            emit(pcm, offset, length)
            return
        }
        if (packLength + length > pack.size) flush()
        if (length > pack.size) {
            emit(pcm, offset, length)
            return
        }
        pcm.copyInto(pack, packLength, offset, offset + length)
        packLength += length
        if (packLength >= pack.size) flush()
    }

    private fun replayPreRoll() {
        val oldest = (ringNext - ringCount + ring.size) % ring.size
        for (i in 0 until ringCount) {
            val slot = (oldest + i) % ring.size
            append(ring[slot], 0, ringLengths[slot])
        }
    }

    private fun remember(pcm: ByteArray, offset: Int, length: Int) {
        if (preRollChunks == 0) return
        if (length > ring[ringNext].size) ring[ringNext] = ByteArray(length)
        pcm.copyInto(ring[ringNext], 0, offset, offset + length)
        ringLengths[ringNext] = length
        ringNext = (ringNext + 1) % ring.size
        if (ringCount < ring.size) ringCount++
    }

    companion object {
        /** Peak amplitude (of 32768) at or below which a chunk counts as silence. */
        const val SILENT_PEAK = 16

        fun isSilent(pcm: ByteArray, offset: Int, length: Int): Boolean {
            var i = offset
            val end = offset + length
            while (i + 1 < end) {
                val sample = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
                if (sample > SILENT_PEAK || sample < -SILENT_PEAK) return false
                i += 2
            }
            return true
        }
    }
}
