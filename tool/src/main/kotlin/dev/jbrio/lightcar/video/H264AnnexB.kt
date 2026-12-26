package dev.jbrio.lightcar.video

import java.io.ByteArrayOutputStream

/**
 * Normalises H.264 access units to Annex B (start-code delimited), which is
 * what Android Auto's video channel carries.
 *
 * MediaCodec encoders are inconsistent: some emit Annex B already, others emit
 * AVCC (4 byte big-endian NAL lengths). SPS/PPS arrive separately in the codec
 * config buffer, so they are kept aside and prepended to every IDR frame.
 */
object H264AnnexB {
    fun hasStartCode(data: ByteArray): Boolean =
        data.size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
            (data[2] == 1.toByte() || (data.size >= 4 && data[2] == 0.toByte() && data[3] == 1.toByte()))

    fun normalize(accessUnit: ByteArray): ByteArray {
        if (accessUnit.isEmpty() || hasStartCode(accessUnit)) return accessUnit
        // Replacing each 4-byte length prefix with a 4-byte start code keeps
        // the total size the same, so a single allocation is enough.
        val out = ByteArray(accessUnit.size)
        var position = 0
        var outPosition = 0
        while (position + 4 <= accessUnit.size) {
            val length = ((accessUnit[position].toInt() and 0xFF) shl 24) or
                ((accessUnit[position + 1].toInt() and 0xFF) shl 16) or
                ((accessUnit[position + 2].toInt() and 0xFF) shl 8) or
                (accessUnit[position + 3].toInt() and 0xFF)
            position += 4
            if (length <= 0 || position + length > accessUnit.size) return accessUnit
            out[outPosition] = 0
            out[outPosition + 1] = 0
            out[outPosition + 2] = 0
            out[outPosition + 3] = 1
            accessUnit.copyInto(out, outPosition + 4, position, position + length)
            outPosition += 4 + length
            position += length
        }
        return if (position == accessUnit.size && outPosition > 0) out else accessUnit
    }

    /** Combines csd-0 / csd-1 into one Annex B parameter-set buffer. */
    fun config(csd0: ByteArray?, csd1: ByteArray?): ByteArray? {
        val parts = listOfNotNull(csd0, csd1).filter { it.isNotEmpty() }.map(::normalize)
        if (parts.isEmpty()) return null
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    fun withConfig(config: ByteArray?, frame: ByteArray): ByteArray =
        if (config == null || config.isEmpty() || !isIdr(frame)) frame else config + frame

    /** True when the access unit contains an IDR slice (NAL type 5). */
    fun isIdr(accessUnit: ByteArray): Boolean {
        var index = 0
        while (index + 3 < accessUnit.size) {
            val start = when {
                accessUnit[index] == 0.toByte() && accessUnit[index + 1] == 0.toByte() &&
                    accessUnit[index + 2] == 1.toByte() -> index + 3

                index + 4 < accessUnit.size && accessUnit[index] == 0.toByte() &&
                    accessUnit[index + 1] == 0.toByte() && accessUnit[index + 2] == 0.toByte() &&
                    accessUnit[index + 3] == 1.toByte() -> index + 4

                else -> {
                    index++
                    continue
                }
            }
            if (start < accessUnit.size && (accessUnit[start].toInt() and 0x1F) == 5) return true
            index = start
        }
        return false
    }

}
