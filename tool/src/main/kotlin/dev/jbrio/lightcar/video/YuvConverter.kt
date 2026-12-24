package dev.jbrio.lightcar.video

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Colour-space conversions used by the projection pipeline.
 *
 * MediaCodec encoders accept one of several YUV layouts, and the Light Car
 * frame renderer produces ARGB pixels, so the conversions live here as pure
 * functions that can be unit tested on the host.
 */
object YuvConverter {

    /** BT.601 limited-range ARGB to planar I420 (Y, then U, then V). */
    fun argbToI420(pixels: IntArray, width: Int, height: Int): ByteArray {
        require(width > 0 && height > 0) { "invalid frame size ${width}x$height" }
        require(pixels.size == width * height) { "expected ${width * height} pixels, got ${pixels.size}" }

        val ySize = width * height
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        val out = ByteArray(ySize + uvWidth * uvHeight * 2)
        val uOffset = ySize
        val vOffset = ySize + uvWidth * uvHeight

        for (row in 0 until height) {
            for (col in 0 until width) {
                val color = pixels[row * width + col]
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                val y = 16 + (65.481 * r + 128.553 * g + 24.966 * b) / 255.0
                out[row * width + col] = y.roundToInt().coerceIn(0, 255).toByte()
            }
        }

        for (uvRow in 0 until uvHeight) {
            for (uvCol in 0 until uvWidth) {
                var sumR = 0
                var sumG = 0
                var sumB = 0
                var count = 0
                for (dy in 0..1) {
                    for (dx in 0..1) {
                        val x = uvCol * 2 + dx
                        val y = uvRow * 2 + dy
                        if (x < width && y < height) {
                            val color = pixels[y * width + x]
                            sumR += (color shr 16) and 0xFF
                            sumG += (color shr 8) and 0xFF
                            sumB += color and 0xFF
                            count++
                        }
                    }
                }
                val r = sumR.toDouble() / count
                val g = sumG.toDouble() / count
                val b = sumB.toDouble() / count
                val u = 128 + (-37.797 * r - 74.203 * g + 112.0 * b) / 255.0
                val v = 128 + (112.0 * r - 93.786 * g - 18.214 * b) / 255.0
                val index = uvRow * uvWidth + uvCol
                out[uOffset + index] = u.roundToInt().coerceIn(0, 255).toByte()
                out[vOffset + index] = v.roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /** Converts planar I420 to semi-planar NV12 (Y then interleaved UV). */
    fun i420ToNv12(i420: ByteArray, width: Int, height: Int): ByteArray {
        val ySize = width * height
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        require(i420.size == ySize + uvWidth * uvHeight * 2) { "not an I420 frame" }
        val out = ByteArray(i420.size)
        i420.copyInto(out, 0, 0, ySize)
        val uOffset = ySize
        val vOffset = ySize + uvWidth * uvHeight
        for (i in 0 until uvWidth * uvHeight) {
            out[ySize + i * 2] = i420[uOffset + i]
            out[ySize + i * 2 + 1] = i420[vOffset + i]
        }
        return out
    }

    /** Converts planar I420 to interleaved NV21 (Y then VU). */
    fun i420ToNv21(i420: ByteArray, width: Int, height: Int): ByteArray {
        val nv12 = i420ToNv12(i420, width, height)
        val ySize = width * height
        var i = ySize
        while (i + 1 < nv12.size) {
            val u = nv12[i]
            nv12[i] = nv12[i + 1]
            nv12[i + 1] = u
            i += 2
        }
        return nv12
    }

    /** Average luma, handy for tests and for choosing day/night colours. */
    fun averageLuma(i420: ByteArray, width: Int, height: Int): Int {
        val ySize = width * height
        var total = 0L
        for (i in 0 until min(ySize, i420.size)) total += i420[i].toInt() and 0xFF
        return (total / max(1, ySize)).toInt()
    }
}
