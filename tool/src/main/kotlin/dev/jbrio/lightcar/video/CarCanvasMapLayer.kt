package dev.jbrio.lightcar.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import dev.jbrio.lightcar.DriveUiState
import dev.jbrio.lightcar.NavKey
import dev.jbrio.lightcar.NavLayout
import dev.jbrio.lightcar.ProjectedApp
import kotlin.math.roundToInt

private val guidanceWords = arrayOf(
    "turn", "slight", "sharp", "keep", "exit", "continue", "head", "merge",
    "roundabout", "u-turn", "u turn", "arrive", "follow",
)

private const val MIN_VISIBLE_SPEED_MPS = 2.0f

private val scrimColors = intArrayOf(
    Color.argb(248, 0, 0, 0),
    Color.argb(228, 0, 0, 0),
    Color.argb(0, 0, 0, 0),
)
private val scrimStops = floatArrayOf(0f, 0.72f, 1f)

private fun CarCanvasRenderer.clearMapBitmap() {
    cache.mapBitmap?.recycle()
    cache.mapBitmap = null
    cache.mapBitmapRevision = -1
    cache.mapBitmapBytes = null
}

private fun CarCanvasRenderer.decodeMapBitmap(bytes: ByteArray): Bitmap? {
    val existing = cache.mapBitmap?.takeUnless { it.isRecycled }
    if (existing != null && existing.config == Bitmap.Config.ARGB_8888) {
        cache.mapDecodeOptions.inBitmap = existing
        val reused = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, cache.mapDecodeOptions)
        }.getOrNull()
        cache.mapDecodeOptions.inBitmap = null
        if (reused != null && !reused.isRecycled) return reused
    }
    cache.mapDecodeOptions.inBitmap = null
    val fresh = runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, cache.mapDecodeOptions)
    }.getOrNull()
    return fresh?.takeUnless { it.isRecycled }
}

private fun CarCanvasRenderer.mapBitmapFor(app: ProjectedApp): Bitmap? {
    if (app.packageName != cache.mapBitmapPackage) {
        clearMapBitmap()
        cache.mapBitmapPackage = app.packageName
    }
    val bytes = app.mapImage
    // A stopped, reset or not-yet-ready app must not leave its last map
    // frame frozen on the car screen.
    if (!app.ready || app.mapRevision <= 0 || bytes == null || bytes.isEmpty()) {
        clearMapBitmap()
        return null
    }
    if (app.mapRevision != cache.mapBitmapRevision || bytes !== cache.mapBitmapBytes) {
        val decoded = decodeMapBitmap(bytes)
        if (decoded != null) {
            if (decoded !== cache.mapBitmap) {
                cache.mapBitmap?.recycle()
                cache.mapBitmap = decoded
            }
            cache.mapBitmapRevision = app.mapRevision
            cache.mapBitmapBytes = bytes
        }
    }
    return cache.mapBitmap?.takeUnless { it.isRecycled }
}

internal fun CarCanvasRenderer.drawNavMap(state: DriveUiState, app: ProjectedApp) {
    resetPaint()
    val mapTop = m.contentTop
    val mapBottom = m.tabBottom
    val image = mapBitmapFor(app)
    if (image != null) {
        if (image.width != cache.mapSrcWidth || image.height != cache.mapSrcHeight) {
            val dstW = m.usableWidth
            val dstH = mapBottom - mapTop
            val scale = maxOf(dstW / image.width, dstH / image.height)
            val srcW = dstW / scale
            val srcH = dstH / scale
            cache.mapSrcRect.set(
                ((image.width - srcW) / 2f).toInt(),
                ((image.height - srcH) / 2f).toInt(),
                ((image.width + srcW) / 2f).toInt(),
                ((image.height + srcH) / 2f).toInt(),
            )
            cache.mapSrcWidth = image.width
            cache.mapSrcHeight = image.height
        }
        paint.alpha = 255
        canvas.drawBitmap(image, cache.mapSrcRect, cache.mapDstRect, paint)
    }

    // Calm Directions-style guidance block: clock, turn arrow, large
    // instruction and a lighter detail line, over a soft top scrim.
    val rawTitle = app.title.trim()
    val title = if (rawTitle.isBlank() || rawTitle.equals(app.label, ignoreCase = true)) {
        app.label
    } else {
        rawTitle
    }
    val metaLines = cache.metaLinesFor(app).ifEmpty {
        listOfNotNull(
            app.statusLine.takeUnless { it.equals("Navigating", true) }?.takeIf { it.isNotBlank() },
        )
    }
    val showTurn = app.playing || app.maneuver.isNotBlank() || looksLikeGuidance(title)
    val titleSize = m.unit * 0.062f
    paint.typeface = normalTypeface
    paint.textSize = titleSize
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.LEFT
    val textLeft = if (showTurn) m.left + m.unit * 0.190f else m.left
    val textWidth = (m.right - textLeft).coerceAtLeast(1f)
    val wrapped = wrapCached(title, paint, textWidth)
    val titleLines = when {
        wrapped.isEmpty() -> listOf(title)
        wrapped.size <= 2 -> wrapped
        else -> listOf(wrapped[0], ellipsizedText(wrapped.drop(1).joinToString(" "), paint, textWidth))
    }
    val titleStart = mapTop + m.contentHeight * 0.135f
    val titleBaseline = titleStart + titleSize * 0.85f
    val lineHeight = m.unit * 0.072f
    val lastTitleBaseline = titleBaseline + (titleLines.size - 1) * lineHeight
    val detailBaseline = lastTitleBaseline + m.unit * 0.052f
    val metaStep = m.unit * 0.046f
    val infoBand = ((if (metaLines.isNotEmpty()) detailBaseline + (metaLines.size - 1) * metaStep else lastTitleBaseline) +
        m.unit * 0.042f - mapTop).coerceAtMost(m.contentHeight * 0.40f)

    if (infoBand > 0f) {
        paint.style = Paint.Style.FILL
        if (cache.scrimBand != infoBand) {
            cache.scrimBand = infoBand
            cache.scrimShader = LinearGradient(
                0f, mapTop, 0f, mapTop + infoBand,
                scrimColors,
                scrimStops,
                Shader.TileMode.CLAMP,
            )
        }
        paint.shader = cache.scrimShader
        paint.color = Color.WHITE
        canvas.drawRect(
            layout.contentLeft.toFloat(),
            mapTop,
            (layout.contentLeft + layout.contentWidth).toFloat(),
            mapTop + infoBand,
            paint,
        )
        paint.shader = null
    }
    drawHeader()

    titleLines.forEachIndexed { index, line ->
        paint.typeface = normalTypeface
        paint.textSize = titleSize
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(line, textLeft, titleBaseline + index * lineHeight, paint)
    }
    if (showTurn) {
        val glyphCenterY = titleStart + ((titleLines.size - 1) * lineHeight + titleSize) / 2f
        drawGuidanceGlyph(
            maneuver = app.maneuver,
            title = title,
            cx = m.left + m.unit * 0.072f,
            cy = glyphCenterY,
            r = m.unit * 0.060f,
            color = Color.WHITE,
        )
    }
    metaLines.forEachIndexed { index, line ->
        paint.typeface = normalTypeface
        paint.textSize = m.unit * (if (index == 0) 0.032f else 0.027f)
        paint.color = if (index == 0) Color.rgb(220, 220, 220) else Color.rgb(188, 188, 188)
        paint.textAlign = Paint.Align.LEFT
        drawEllipsized(line, textLeft, detailBaseline + index * metaStep, textWidth)
    }

    if (image == null) {
        paint.typeface = normalTypeface
        paint.textSize = m.unit * 0.037f
        paint.color = Color.rgb(195, 195, 195)
        paint.textAlign = Paint.Align.CENTER
        val message = when {
            app.error.isNotBlank() -> app.error
            !app.ready -> "Starting map..."
            else -> "Waiting for the map..."
        }
        val centerY = mapTop + infoBand + (m.tabTop - mapTop - infoBand) * 0.42f
        val messageLines = wrapCached(message, paint, m.usableWidth * 0.76f)
        val messageCount = minOf(messageLines.size, 3)
        for (index in 0 until messageCount) {
            canvas.drawText(messageLines[index], (m.left + m.right) / 2f, centerY + index * m.unit * 0.050f, paint)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    // Required map attribution stays visible over the last map row.
    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.021f
    paint.style = Paint.Style.FILL
    paint.shader = null
    val attributionTop = "\u00A9 OpenStreetMap contributors"
    val attributionBottom = "Organic Maps"
    val attributionBaseline = m.tabTop - m.unit * 0.054f
    val attributionLineGap = m.unit * 0.030f
    val attrWidth = maxOf(paint.measureText(attributionTop), paint.measureText(attributionBottom))
    paint.color = Color.argb(170, 0, 0, 0)
    canvas.drawRect(
        m.left,
        attributionBaseline - m.unit * 0.024f,
        m.left + attrWidth + m.unit * 0.026f,
        attributionBaseline + attributionLineGap + m.unit * 0.012f,
        paint,
    )
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.LEFT
    canvas.drawText(attributionTop, m.left + m.unit * 0.012f, attributionBaseline, paint)
    canvas.drawText(attributionBottom, m.left + m.unit * 0.012f, attributionBaseline + attributionLineGap, paint)

    drawSpeedPill(app)

    drawMapControls(app)
}

private fun CarCanvasRenderer.looksLikeGuidance(title: String): Boolean =
    guidanceWords.any { title.contains(it, ignoreCase = true) }

private fun CarCanvasRenderer.drawGuidanceGlyph(maneuver: String, title: String, cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(guidanceGlyphFor(maneuver, title).icon.drawableResource, cx, cy, r * 1.2f, color)
}

/**
 * Speed-limit sign + current-speed pill in the map's bottom-right corner,
 * modelled on CoMaps' Android Auto SurfaceCallback speed pill. Hidden when
 * stationary and without a known limit, like CoMaps' 2 m/s threshold.
 */
private fun CarCanvasRenderer.drawSpeedPill(app: ProjectedApp) {
    val speedVisible = app.speedMps >= MIN_VISIBLE_SPEED_MPS
    val limitMps = app.speedLimitMps.takeIf { it > 0.05f }
    if (!speedVisible && limitMps == null) return
    val factor = cache.speedFactor()
    val exceeded = limitMps != null && speedVisible && app.speedMps > limitMps

    val signSize = m.unit * 0.120f
    val gap = m.unit * 0.018f
    val padding = m.unit * 0.018f
    val cellWidth = signSize * 1.12f
    val margin = m.unit * 0.035f
    val right = m.right - margin
    val bottom = m.tabTop - margin
    val contentWidth = (if (limitMps != null) signSize else 0f) +
        (if (limitMps != null && speedVisible) gap else 0f) +
        (if (speedVisible) cellWidth else 0f)
    val pillWidth = contentWidth + padding * 2f
    val pillHeight = signSize + padding * 2f
    val pillLeft = right - pillWidth
    val pillTop = bottom - pillHeight
    val radius = m.unit * 0.030f

    cache.workRect.set(pillLeft, pillTop, right, bottom)
    paint.style = Paint.Style.FILL
    paint.color = Color.argb(215, 18, 18, 18)
    canvas.drawRoundRect(cache.workRect, radius, radius, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = maxOf(1.5f, m.unit * 0.0025f)
    paint.color = Color.argb(170, 235, 235, 235)
    canvas.drawRoundRect(cache.workRect, radius, radius, paint)
    paint.style = Paint.Style.FILL

    var x = pillLeft + padding
    if (limitMps != null) {
        val signLeft = x
        val signTop = pillTop + padding
        cache.workRect.set(signLeft, signTop, signLeft + signSize, signTop + signSize)
        paint.color = Color.WHITE
        canvas.drawRoundRect(cache.workRect, signSize * 0.13f, signSize * 0.13f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(2f, signSize * 0.07f)
        paint.color = Color.BLACK
        cache.workRect2.set(
            cache.workRect.left + cache.workRect.width() * 0.12f,
            cache.workRect.top + cache.workRect.height() * 0.12f,
            cache.workRect.right - cache.workRect.width() * 0.12f,
            cache.workRect.bottom - cache.workRect.height() * 0.12f,
        )
        canvas.drawRoundRect(cache.workRect2, signSize * 0.08f, signSize * 0.08f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.typeface = boldTypeface
        paint.textAlign = Paint.Align.CENTER
        var size = signSize * 0.46f
        paint.textSize = size
        val builder = cache.numberBuilder
        builder.setLength(0)
        builder.append((limitMps * factor).roundToInt())
        val maxTextWidth = signSize * 0.72f
        val measured = paint.measureText(builder, 0, builder.length)
        if (measured > maxTextWidth && measured > 0f) {
            size *= maxTextWidth / measured
            paint.textSize = size
        }
        canvas.drawText(
            builder,
            0,
            builder.length,
            cache.workRect.centerX(),
            baselineForCenter(cache.workRect.centerY()),
            paint,
        )
        x += signSize + if (speedVisible) gap else 0f
    }
    if (speedVisible) {
        paint.typeface = boldTypeface
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = signSize * 0.46f
        paint.color = if (exceeded) Color.rgb(255, 82, 82) else Color.WHITE
        val centerX = x + cellWidth / 2f
        val centerY = pillTop + pillHeight / 2f
        val builder = cache.numberBuilder
        builder.setLength(0)
        builder.append((app.speedMps * factor).roundToInt())
        canvas.drawText(
            builder,
            0,
            builder.length,
            centerX,
            baselineForCenter(centerY),
            paint,
        )
    }
    paint.textAlign = Paint.Align.LEFT
}

private fun CarCanvasRenderer.baselineForCenter(centerY: Float): Float {
    paint.getFontMetrics(fontMetrics)
    return centerY - (fontMetrics.ascent + fontMetrics.descent) / 2f
}

internal fun CarCanvasRenderer.drawNavSearch(state: DriveUiState, app: ProjectedApp) {
    resetPaint()
    paint.style = Paint.Style.FILL
    paint.textAlign = Paint.Align.LEFT
    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.060f

    val query = state.navQuery
    val empty = query.isEmpty()
    val caretGap = m.unit * 0.014f
    val caretWidth = maxOf(2f, m.unit * 0.0045f)
    val textWidth = (m.usableWidth - caretWidth - caretGap).coerceAtLeast(1f)
    val shown = if (empty) "Search for a place or address" else query
    paint.color = if (empty) Color.rgb(132, 132, 132) else Color.WHITE
    val measured = paint.measureText(shown)
    if (measured > textWidth && measured > 0f) {
        paint.textSize *= textWidth / measured
    }
    val queryBaseline = m.contentTop + m.contentHeight * 0.235f
    canvas.drawText(shown, m.left, queryBaseline, paint)
    if (!empty) {
        val caretX = m.left + paint.measureText(shown) + caretGap
        paint.getFontMetrics(fontMetrics)
        val caretHalf = caretWidth / 2f
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        cache.workRect.set(caretX, queryBaseline + fontMetrics.ascent, caretX + caretWidth, queryBaseline + fontMetrics.descent)
        canvas.drawRoundRect(
            cache.workRect,
            caretHalf,
            caretHalf,
            paint,
        )
    }

    val ruleY = queryBaseline + m.unit * 0.038f
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = maxOf(2f, m.unit * 0.0046f)
    paint.color = if (empty) Color.rgb(88, 88, 88) else Color.WHITE
    canvas.drawLine(m.left, ruleY, m.right, ruleY, paint)
    paint.style = Paint.Style.FILL

    // Projected QWERTY keyboard: rounded keycaps laid out in key-width
    // columns, matching NavLayout's hit cells.
    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.042f
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.CENTER
    val top = NavLayout.keyboardTop(m)
    val rowH = NavLayout.keyRowHeight(m)
    val keyW = NavLayout.keyWidth(m)
    val padY = m.unit * 0.008f
    val keyRadius = m.unit * 0.014f
    val strokeWidth = maxOf(1f, m.unit * 0.0022f)
    val padX = minOf(keyW * 0.06f, m.unit * 0.014f)
    paint.getFontMetrics(fontMetrics)
    val baselineOffset = (fontMetrics.ascent + fontMetrics.descent) / 2f
    NavLayout.ROWS.forEachIndexed { row, cells ->
        val rowTop = top + row * rowH
        val centerY = rowTop + rowH / 2f
        val baseline = centerY - baselineOffset
        val topInset = rowTop + padY
        val bottomInset = rowTop + rowH - padY
        cells.forEach { cell ->
            val cellLeft = NavLayout.cellLeft(m, cell)
            val cellRight = cellLeft + NavLayout.cellWidth(m, cell)
            cache.workRect.set(cellLeft + padX, topInset, cellRight - padX, bottomInset)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(32, 32, 32)
            canvas.drawRoundRect(cache.workRect, keyRadius, keyRadius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            paint.color = Color.rgb(68, 68, 68)
            canvas.drawRoundRect(cache.workRect, keyRadius, keyRadius, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            when (val key = cell.key) {
                is NavKey.Glyph -> {
                    cache.singleChar[0] = key.char
                    canvas.drawText(cache.singleChar, 0, 1, (cellLeft + cellRight) / 2f, baseline, paint)
                }
                NavKey.Delete -> drawDeleteIcon(
                    (cellLeft + cellRight) / 2f,
                    centerY,
                    m.unit * 0.023f,
                    Color.WHITE,
                )
            }
        }
    }
    paint.textAlign = Paint.Align.LEFT
    drawSearchControls(!empty)
}

internal fun CarCanvasRenderer.drawNavResults(state: DriveUiState, app: ProjectedApp) {
    resetPaint()
    paint.style = Paint.Style.FILL
    paint.textAlign = Paint.Align.LEFT
    paint.typeface = normalTypeface
    val query = state.navQuery.trim()
    val heading = query.ifBlank { "Results" }
    paint.textSize = m.unit * 0.060f
    val measured = paint.measureText(heading)
    if (measured > m.usableWidth && measured > 0f) {
        paint.textSize *= m.usableWidth / measured
    }
    paint.color = Color.WHITE
    val headingBaseline = m.contentTop + m.contentHeight * 0.235f
    canvas.drawText(heading, m.left, headingBaseline, paint)

    val items = app.items
    val top = NavLayout.resultsTop(m)
    val rowH = NavLayout.resultRowHeight(m)
    val visibleCount = minOf(items.size, NavLayout.resultRows(m))
    val searching = app.statusLine.contains("search", ignoreCase = true) &&
        app.statusLine.contains("searching", ignoreCase = true)
    val noPlaces = app.statusLine.contains("no places", ignoreCase = true) || app.subtitle.contains("no places", ignoreCase = true)
    if (visibleCount == 0) {
        val title = when {
            searching -> "Searching\u2026"
            noPlaces -> "No places found"
            else -> "Waiting for results\u2026"
        }
        val hint = when {
            searching -> "Looking through offline maps"
            noPlaces -> "Try another address."
            else -> ""
        }
        paint.typeface = normalTypeface
        paint.textSize = m.unit * 0.042f
        paint.color = Color.rgb(220, 220, 220)
        paint.textAlign = Paint.Align.CENTER
        val cx = (m.left + m.right) / 2f
        val centerY = (top + m.tabTop) / 2f - m.unit * 0.018f
        canvas.drawText(title, cx, centerY, paint)
        if (hint.isNotBlank()) {
            paint.textSize = m.unit * 0.030f
            paint.color = Color.rgb(175, 175, 175)
            canvas.drawText(hint, cx, centerY + m.unit * 0.052f, paint)
        }
        paint.textAlign = Paint.Align.LEFT
    } else {
        val status = app.subtitle.ifBlank { app.statusLine.ifBlank { "Search results" } }
        paint.typeface = normalTypeface
        paint.textSize = m.unit * 0.029f
        paint.color = Color.rgb(185, 185, 185)
        paint.textAlign = Paint.Align.LEFT
        drawEllipsized(status, m.left, headingBaseline + m.unit * 0.050f, m.usableWidth)
        for (index in 0 until visibleCount) {
            val item = items[index]
            val rowTop = top + index * rowH
            paint.typeface = normalTypeface
            paint.textSize = m.unit * 0.045f
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.LEFT
            val textRight = m.right - m.unit * 0.045f
            val textWidth = (textRight - m.left).coerceAtLeast(1f)
            drawEllipsized(item.title, m.left, rowTop + rowH * 0.44f, textWidth)
            if (item.subtitle.isNotBlank()) {
                paint.typeface = normalTypeface
                paint.textSize = m.unit * 0.026f
                paint.color = Color.rgb(178, 178, 178)
                drawEllipsized(item.subtitle, m.left, rowTop + rowH * 0.78f, textWidth)
            }
            drawChevron(m.right - m.unit * 0.012f, rowTop + rowH * 0.5f, m.unit * 0.018f, Color.rgb(160, 160, 160))
            if (index < visibleCount - 1) {
                hairline(rowTop + rowH)
            }
        }
    }
    drawSingleBack()
}
