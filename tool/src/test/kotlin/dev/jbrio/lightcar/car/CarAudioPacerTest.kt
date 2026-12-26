package dev.jbrio.lightcar.car

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CarAudioPacerTest {
    private val chunkBytes = 8

    private fun chunk(value: Int): ByteArray {
        val out = ByteArray(chunkBytes)
        for (i in 0 until chunkBytes / 2) {
            out[i * 2] = (value and 0xFF).toByte()
            out[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return out
    }

    private val silent = ByteArray(chunkBytes)

    private class Recorder : (ByteArray, Int, Int) -> Unit {
        val sent = mutableListOf<ByteArray>()
        override fun invoke(buffer: ByteArray, offset: Int, length: Int) {
            sent += buffer.copyOfRange(offset, offset + length)
        }
    }

    @Test
    fun `without gating or packing every chunk is passed through`() {
        val recorder = Recorder()
        val pacer = CarAudioPacer(chunkBytes, emit = recorder)
        pacer.offer(chunk(100), 0, chunkBytes)
        pacer.offer(silent, 0, chunkBytes)
        assertEquals(2, recorder.sent.size)
    }

    @Test
    fun `packing joins two chunks into one message`() {
        val recorder = Recorder()
        val pacer = CarAudioPacer(chunkBytes, packChunks = 2, emit = recorder)
        val first = chunk(100)
        val second = chunk(200)
        pacer.offer(first, 0, chunkBytes)
        assertEquals(0, recorder.sent.size)
        pacer.offer(second, 0, chunkBytes)
        assertEquals(1, recorder.sent.size)
        assertEquals((first + second).toList(), recorder.sent[0].toList())
    }

    @Test
    fun `flush sends a partial pack`() {
        val recorder = Recorder()
        val pacer = CarAudioPacer(chunkBytes, packChunks = 2, emit = recorder)
        pacer.offer(chunk(100), 0, chunkBytes)
        pacer.flush()
        assertEquals(1, recorder.sent.size)
        assertEquals(chunkBytes, recorder.sent[0].size)
    }

    @Test
    fun `gate closes after the silent threshold and stops sending`() {
        val recorder = Recorder()
        val pacer = CarAudioPacer(chunkBytes, silentChunksBeforeGate = 2, preRollChunks = 0, emit = recorder)
        repeat(5) { pacer.offer(silent, 0, chunkBytes) }
        // Two silent chunks pass, then the gate closes.
        assertEquals(2, recorder.sent.size)
    }

    @Test
    fun `sound after silence replays the pre-roll before the new chunk`() {
        val recorder = Recorder()
        val pacer = CarAudioPacer(chunkBytes, silentChunksBeforeGate = 1, preRollChunks = 2, emit = recorder)
        pacer.offer(silent, 0, chunkBytes)
        // Quiet lead-in chunks that the gate holds back, then the first loud chunk.
        val leadInA = chunk(2)
        val leadInB = chunk(3)
        pacer.offer(leadInA, 0, chunkBytes)
        pacer.offer(leadInB, 0, chunkBytes)
        assertEquals(1, recorder.sent.size)

        val music = chunk(3000)
        pacer.offer(music, 0, chunkBytes)

        val replayed = recorder.sent.drop(1)
        assertEquals(3, replayed.size)
        assertEquals(leadInA.toList(), replayed[0].toList())
        assertEquals(leadInB.toList(), replayed[1].toList())
        assertEquals(music.toList(), replayed[2].toList())
    }

    @Test
    fun `silence detection uses the sample peak`() {
        assertTrue(CarAudioPacer.isSilent(silent, 0, chunkBytes))
        assertFalse(CarAudioPacer.isSilent(chunk(3000), 0, chunkBytes))
        // A negative peak beyond the threshold is sound too.
        assertFalse(CarAudioPacer.isSilent(chunk(-3000), 0, chunkBytes))
        assertTrue(CarAudioPacer.isSilent(chunk(CarAudioPacer.SILENT_PEAK), 0, chunkBytes))
    }
}
