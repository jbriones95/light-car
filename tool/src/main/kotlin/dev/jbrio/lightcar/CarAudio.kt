package dev.jbrio.lightcar

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Small PCM helpers for the audio channels sent to the car. */
object CarAudio {
    const val SAMPLE_RATE: Int = 48_000
    const val BIT_DEPTH: Int = 16
    const val CHANNELS: Int = 1

    /**
     * A short, quiet two-tone chime as mono 16 bit PCM. Used for connection
     * feedback and the media card's play action.
     */
    fun chime(durationMs: Int = 320): ByteArray {
        val sampleCount = SAMPLE_RATE * durationMs / 1000
        val out = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val t = i.toDouble() / SAMPLE_RATE
            val progress = i.toDouble() / sampleCount
            val attack = min(1.0, progress / 0.05)
            val release = min(1.0, (1.0 - progress) / 0.35)
            val envelope = attack * release
            val frequency = if (progress < 0.5) 660.0 else 880.0
            val sample = (sin(2 * PI * frequency * t) * envelope * 0.22 * Short.MAX_VALUE).toInt()
            out[i * 2] = (sample and 0xFF).toByte()
            out[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return out
    }
}
