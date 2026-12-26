package dev.jbrio.lightcar.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import dev.jbrio.lightcar.ProjectedApp
import dev.jbrio.lightcar.ProjectedMetrics
import dev.jbrio.lightcar.car.ProjectionLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Reusable drawing caches and scratch buffers shared by the renderer's text,
 * control and map layers. One renderer instance owns one cache; draw calls
 * mutate it on the render thread only.
 */
internal class CarCanvasCache(
    layout: ProjectionLayout,
    m: ProjectedMetrics,
    private val boldTypeface: Typeface,
) {
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.US)
    private var clockMinute = Long.MIN_VALUE
    private var clockText = ""

    fun clockText(nowMs: Long): String {
        val minute = nowMs / 60_000L
        if (minute != clockMinute) {
            clockMinute = minute
            clockText = clockFormat.format(Date(nowMs))
        }
        return clockText
    }

    var mapBitmap: Bitmap? = null
    var mapBitmapPackage: String = ""
    var mapBitmapRevision: Int = -1
    var mapBitmapBytes: ByteArray? = null
    val mapDecodeOptions = BitmapFactory.Options().apply {
        inMutable = true
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val mapSrcRect = Rect()
    val mapDstRect = Rect(
        layout.contentLeft,
        m.contentTop.toInt(),
        layout.contentLeft + layout.contentWidth,
        m.tabBottom.toInt(),
    )
    var mapSrcWidth = -1
    var mapSrcHeight = -1

    var scrimBand = Float.NaN
    var scrimShader: LinearGradient? = null

    val workRect = RectF()
    val workRect2 = RectF()
    val timeBuilder = StringBuilder(8)
    val numberBuilder = StringBuilder(8)
    val singleChar = CharArray(1)
    val icons = HashMap<Int, Drawable?>()

    private val wrapTexts = arrayOfNulls<String>(4)
    private val wrapWidths = FloatArray(4)
    private val wrapSizes = FloatArray(4)
    private val wrapBolds = BooleanArray(4)
    private val wrapLines = arrayOfNulls<List<String>>(4)
    private var wrapNext = 0
    private val ellipsisTexts = arrayOfNulls<String>(4)
    private val ellipsisWidths = FloatArray(4)
    private val ellipsisSizes = FloatArray(4)
    private val ellipsisBolds = BooleanArray(4)
    private val ellipsisResults = arrayOfNulls<String>(4)
    private var ellipsisNext = 0
    private var speedLocale: Locale? = null
    private var cachedSpeedFactor = 3.6f
    private var metaSubtitle: String? = null
    private var metaAlbum: String? = null
    private var cachedMetaLines: List<String> = emptyList()

    fun ellipsizedText(text: String, textPaint: Paint, maxWidth: Float): String {
        val size = textPaint.textSize
        val bold = textPaint.typeface == boldTypeface
        for (i in ellipsisTexts.indices) {
            if (ellipsisTexts[i] == text && ellipsisWidths[i] == maxWidth &&
                ellipsisSizes[i] == size && ellipsisBolds[i] == bold
            ) {
                return ellipsisResults[i]!!
            }
        }
        val result = if (textPaint.measureText(text) <= maxWidth) {
            text
        } else {
            var low = 1
            var high = text.length
            var best = 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val candidate = text.substring(0, mid).trimEnd() + "..."
                if (textPaint.measureText(candidate) <= maxWidth) {
                    best = mid
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            text.substring(0, best).trimEnd() + "..."
        }
        val slot = ellipsisNext
        ellipsisNext = (slot + 1) % ellipsisTexts.size
        ellipsisTexts[slot] = text
        ellipsisWidths[slot] = maxWidth
        ellipsisSizes[slot] = size
        ellipsisBolds[slot] = bold
        ellipsisResults[slot] = result
        return result
    }

    fun wrapCached(text: String, textPaint: Paint, maxWidth: Float): List<String> {
        val size = textPaint.textSize
        val bold = textPaint.typeface == boldTypeface
        for (i in wrapTexts.indices) {
            if (wrapTexts[i] == text && wrapWidths[i] == maxWidth &&
                wrapSizes[i] == size && wrapBolds[i] == bold
            ) {
                return wrapLines[i]!!
            }
        }
        val lines = wrap(text, textPaint, maxWidth)
        val slot = wrapNext
        wrapNext = (slot + 1) % wrapTexts.size
        wrapTexts[slot] = text
        wrapWidths[slot] = maxWidth
        wrapSizes[slot] = size
        wrapBolds[slot] = bold
        wrapLines[slot] = lines
        return lines
    }

    private fun wrap(text: String, textPaint: Paint, maxWidth: Float): List<String> {
        if (text.isEmpty()) return emptyList()
        val words = text.split(' ')
        val lines = mutableListOf<String>()
        var current = ""
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (textPaint.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                if (current.isNotEmpty()) lines += current
                current = word
            }
        }
        if (current.isNotEmpty()) lines += current
        return lines
    }

    fun speedFactor(): Float {
        val locale = Locale.getDefault()
        if (locale != speedLocale) {
            speedLocale = locale
            cachedSpeedFactor = when (locale.country.uppercase(Locale.US)) {
                "US", "LR", "MM", "GB" -> 2.23694f
                else -> 3.6f
            }
        }
        return cachedSpeedFactor
    }

    fun metaLinesFor(app: ProjectedApp): List<String> {
        if (app.subtitle == metaSubtitle && app.album == metaAlbum) return cachedMetaLines
        val lines = app.metaLines
        metaSubtitle = app.subtitle
        metaAlbum = app.album
        cachedMetaLines = lines
        return lines
    }
}
