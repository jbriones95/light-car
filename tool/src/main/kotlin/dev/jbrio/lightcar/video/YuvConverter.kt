package dev.jbrio.lightcar.video

import kotlin.math.max
import kotlin.math.min

/**
 * Colour-space conversions used by the projection pipeline.
 *
 * MediaCodec encoders accept one of several YUV layouts, and the Light Car
 * frame renderer produces ARGB pixels, so the conversions live here as pure
 * functions that can be unit tested on the host.
 *
 * The ARGB conversions use BT.601 limited-range integer coefficients. They
 * write into caller-supplied arrays for the projection hot path so frames can
 * reuse a single buffer instead of allocating on every tick.
 */
object YuvConverter {

    /** Byte count of one I420 or NV12 frame at [width] x [height]. */
    fun frameSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0) { "invalid frame size ${width}x$height" }
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        return width * height + uvWidth * uvHeight * 2
    }

    /** BT.601 limited-range ARGB to planar I420 (Y, then U, then V). */
    fun argbToI420(pixels: IntArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(frameSize(width, height))
        argbToI420(pixels, width, height, out)
        return out
    }

    /** Writes BT.601 limited-range I420 into [out] without allocating. */
    fun argbToI420(pixels: IntArray, width: Int, height: Int, out: ByteArray) {
        require(width > 0 && height > 0) { "invalid frame size ${width}x$height" }
        require(pixels.size == width * height) { "expected ${width * height} pixels, got ${pixels.size}" }
        val ySize = width * height
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        val uvSize = uvWidth * uvHeight
        require(out.size >= ySize + uvSize * 2) {
            "output buffer too small: expected ${ySize + uvSize * 2}, got ${out.size}"
        }

        var outIndex = 0
        for (row in 0 until height) {
            val rowStart = row * width
            val rowEnd = rowStart + width
            var pixelIndex = rowStart
            while (pixelIndex < rowEnd) {
                val color = pixels[pixelIndex++]
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                out[outIndex++] = (16 + ((66 * r + 129 * g + 25 * b + 128) shr 8)).toByte()
            }
        }

        val uOffset = ySize
        val vOffset = ySize + uvSize
        var uvIndex = 0
        for (uvRow in 0 until uvHeight) {
            val y0 = uvRow * 2
            val row0 = y0 * width
            val row1 = row0 + width
            val hasRow1 = y0 + 1 < height
            for (uvCol in 0 until uvWidth) {
                val x0 = uvCol * 2
                val x1 = x0 + 1
                val hasX1 = x1 < width
                val c00 = pixels[row0 + x0]
                var sumR = (c00 shr 16) and 0xFF
                var sumG = (c00 shr 8) and 0xFF
                var sumB = c00 and 0xFF
                var count = 1
                if (hasX1) {
                    val c01 = pixels[row0 + x1]
                    sumR += (c01 shr 16) and 0xFF
                    sumG += (c01 shr 8) and 0xFF
                    sumB += c01 and 0xFF
                    count++
                }
                if (hasRow1) {
                    val c10 = pixels[row1 + x0]
                    sumR += (c10 shr 16) and 0xFF
                    sumG += (c10 shr 8) and 0xFF
                    sumB += c10 and 0xFF
                    count++
                    if (hasX1) {
                        val c11 = pixels[row1 + x1]
                        sumR += (c11 shr 16) and 0xFF
                        sumG += (c11 shr 8) and 0xFF
                        sumB += c11 and 0xFF
                        count++
                    }
                }
                val half = count / 2
                val r = (sumR + half) / count
                val g = (sumG + half) / count
                val b = (sumB + half) / count
                out[uOffset + uvIndex] = (128 + ((-38 * r - 74 * g + 112 * b + 128) shr 8)).toByte()
                out[vOffset + uvIndex] = (128 + ((112 * r - 94 * g - 18 * b + 128) shr 8)).toByte()
                uvIndex++
            }
        }
    }

    /** BT.601 limited-range ARGB to semi-planar NV12 (Y, then interleaved UV). */
    fun argbToNv12(pixels: IntArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(frameSize(width, height))
        argbToNv12(pixels, width, height, out)
        return out
    }

    /** Writes BT.601 limited-range NV12 into [out] without allocating. */
    fun argbToNv12(pixels: IntArray, width: Int, height: Int, out: ByteArray) {
        require(width > 0 && height > 0) { "invalid frame size ${width}x$height" }
        require(pixels.size == width * height) { "expected ${width * height} pixels, got ${pixels.size}" }
        val ySize = width * height
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        val uvSize = uvWidth * uvHeight
        require(out.size >= ySize + uvSize * 2) {
            "output buffer too small: expected ${ySize + uvSize * 2}, got ${out.size}"
        }

        var outIndex = 0
        for (row in 0 until height) {
            val rowStart = row * width
            val rowEnd = rowStart + width
            var pixelIndex = rowStart
            while (pixelIndex < rowEnd) {
                val color = pixels[pixelIndex++]
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                out[outIndex++] = (16 + ((66 * r + 129 * g + 25 * b + 128) shr 8)).toByte()
            }
        }

        var uvIndex = ySize
        for (uvRow in 0 until uvHeight) {
            val y0 = uvRow * 2
            val row0 = y0 * width
            val row1 = row0 + width
            val hasRow1 = y0 + 1 < height
            for (uvCol in 0 until uvWidth) {
                val x0 = uvCol * 2
                val x1 = x0 + 1
                val hasX1 = x1 < width
                val c00 = pixels[row0 + x0]
                var sumR = (c00 shr 16) and 0xFF
                var sumG = (c00 shr 8) and 0xFF
                var sumB = c00 and 0xFF
                var count = 1
                if (hasX1) {
                    val c01 = pixels[row0 + x1]
                    sumR += (c01 shr 16) and 0xFF
                    sumG += (c01 shr 8) and 0xFF
                    sumB += c01 and 0xFF
                    count++
                }
                if (hasRow1) {
                    val c10 = pixels[row1 + x0]
                    sumR += (c10 shr 16) and 0xFF
                    sumG += (c10 shr 8) and 0xFF
                    sumB += c10 and 0xFF
                    count++
                    if (hasX1) {
                        val c11 = pixels[row1 + x1]
                        sumR += (c11 shr 16) and 0xFF
                        sumG += (c11 shr 8) and 0xFF
                        sumB += c11 and 0xFF
                        count++
                    }
                }
                val half = count / 2
                val r = (sumR + half) / count
                val g = (sumG + half) / count
                val b = (sumB + half) / count
                out[uvIndex++] = (128 + ((-38 * r - 74 * g + 112 * b + 128) shr 8)).toByte()
                out[uvIndex++] = (128 + ((112 * r - 94 * g - 18 * b + 128) shr 8)).toByte()
            }
        }
    }

    /** Converts planar I420 to semi-planar NV12 (Y then interleaved UV). */
    fun i420ToNv12(i420: ByteArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(frameSize(width, height))
        i420ToNv12(i420, width, height, out)
        return out
    }

    /** Writes NV12 into [out] without allocating. [out] must be a different array. */
    fun i420ToNv12(i420: ByteArray, width: Int, height: Int, out: ByteArray) {
        require(out !== i420) { "NV12 output must use a separate buffer" }
        val ySize = width * height
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        require(i420.size == ySize + uvWidth * uvHeight * 2) { "not an I420 frame" }
        require(out.size >= i420.size) {
            "output buffer too small: expected ${i420.size}, got ${out.size}"
        }
        i420.copyInto(out, 0, 0, ySize)
        val uOffset = ySize
        val vOffset = ySize + uvWidth * uvHeight
        var dst = ySize
        for (i in 0 until uvWidth * uvHeight) {
            out[dst++] = i420[uOffset + i]
            out[dst++] = i420[vOffset + i]
        }
    }

    /** Converts planar I420 to interleaved NV21 (Y then VU). */
    fun i420ToNv21(i420: ByteArray, width: Int, height: Int): ByteArray {
        val nv21 = i420ToNv12(i420, width, height)
        val ySize = width * height
        var i = ySize
        while (i + 1 < nv21.size) {
            val u = nv21[i]
            nv21[i] = nv21[i + 1]
            nv21[i + 1] = u
            i += 2
        }
        return nv21
    }

    /** Average luma, handy for tests and for choosing day/night colours. */
    fun averageLuma(i420: ByteArray, width: Int, height: Int): Int {
        val ySize = width * height
        var total = 0L
        for (i in 0 until min(ySize, i420.size)) total += i420[i].toInt() and 0xFF
        return (total / max(1, ySize)).toInt()
    }
}
