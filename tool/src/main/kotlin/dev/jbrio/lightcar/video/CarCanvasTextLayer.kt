package dev.jbrio.lightcar.video

import android.graphics.Color
import android.graphics.Paint
import dev.jbrio.lightcar.DriveUiState
import dev.jbrio.lightcar.ProjectedApp
import dev.jbrio.lightcar.ProjectedAppKind

/** Calm clock row used by every projected page (no app-name strap). */
internal fun CarCanvasRenderer.drawHeader() {
    val size = m.unit * 0.036f
    paint.style = Paint.Style.FILL
    paint.shader = null
    paint.color = Color.WHITE
    paint.typeface = normalTypeface
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = size
    canvas.drawText(cache.clockText(nowMs()), (m.left + m.right) / 2f, m.contentTop + size * 1.05f, paint)
    paint.textAlign = Paint.Align.LEFT
}

internal fun CarCanvasRenderer.hairline(y: Float) {
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = maxOf(1f, m.unit * 0.0016f)
    paint.color = Color.rgb(52, 52, 52)
    canvas.drawLine(m.left, y, m.right, y, paint)
    paint.style = Paint.Style.FILL
}

// ------------------------------------------------------------------ launcher

internal fun CarCanvasRenderer.drawLauncher(state: DriveUiState) {
    val titleBaseline = m.contentTop + m.contentHeight * 0.175f
    resetPaint()
    drawFittedText("Tools", m.left, titleBaseline, m.unit * 0.078f, m.usableWidth)

    val statusSize = m.unit * 0.029f
    val statusBaseline = titleBaseline + m.unit * 0.056f
    paint.typeface = normalTypeface
    paint.textSize = statusSize
    paint.color = Color.rgb(178, 178, 178)
    paint.textAlign = Paint.Align.LEFT
    val count = state.apps.size
    val toolsLabel = if (count == 0) "No tools" else "$count tool" + if (count == 1) "" else "s"
    canvas.drawText(state.connection, m.left, statusBaseline, paint)
    paint.textAlign = Paint.Align.RIGHT
    canvas.drawText(toolsLabel, m.right, statusBaseline, paint)
    paint.textAlign = Paint.Align.LEFT

    if (state.apps.isEmpty()) {
        drawEmptyLauncher()
        return
    }

    val visibleCount = minOf(state.apps.size, m.launcherRows)
    for (index in 0 until visibleCount) {
        val app = state.apps[index]
        val rowTop = m.launcherTop + index * m.launcherRowHeight
        val rowBottom = rowTop + m.launcherRowHeight
        val centerY = rowTop + m.launcherRowHeight / 2f
        val iconRadius = m.unit * 0.037f
        val iconCx = m.left + iconRadius + m.unit * 0.004f
        drawLauncherIcon(app, iconCx, centerY, iconRadius, Color.WHITE)

        val textLeft = iconCx + iconRadius + m.unit * 0.036f
        val textRight = m.right - m.unit * 0.045f
        val maxTextWidth = (textRight - textLeft).coerceAtLeast(1f)

        paint.typeface = normalTypeface
        paint.textSize = m.unit * 0.050f
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        val label = app.label
        if (paint.measureText(label) > maxTextWidth && paint.measureText(label) > 0f) {
            paint.textSize *= maxTextWidth / paint.measureText(label)
        }
        canvas.drawText(label, textLeft, centerY - m.unit * 0.004f, paint)

        paint.typeface = normalTypeface
        paint.textSize = m.unit * 0.028f
        paint.color = Color.rgb(178, 178, 178)
        drawEllipsized(app.launcherDetail, textLeft, centerY + m.unit * 0.042f, maxTextWidth)

        drawChevron(m.right - m.unit * 0.012f, centerY, m.unit * 0.018f, Color.rgb(165, 165, 165))

        if (index < visibleCount - 1) {
            hairline(rowBottom)
        }
    }
}

private fun CarCanvasRenderer.drawEmptyLauncher() {
    var y = m.launcherTop + m.unit * 0.070f
    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.052f
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.LEFT
    canvas.drawText("No tools yet", m.left, y, paint)
    y += m.unit * 0.058f
    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.033f
    paint.color = Color.rgb(178, 178, 178)
    val hint = "Install a Light Car tool, such as Amp or CompactCast, to see it here."
    wrapCached(hint, paint, m.usableWidth).forEach { line ->
        if (y < m.bottom - m.unit * 0.02f) {
            canvas.drawText(line, m.left, y, paint)
            y += m.unit * 0.048f
        }
    }
}

// ------------------------------------------------------------------ app page

internal fun CarCanvasRenderer.drawAppPage(state: DriveUiState, app: ProjectedApp) {
    if (app.kind == ProjectedAppKind.MEDIA && state.showLibrary) {
        drawLibrary(app)
        drawTransport(app, library = true)
        return
    }

    // Large title: track title for media, app name otherwise.
    val titleSize = m.unit * 0.078f
    paint.typeface = normalTypeface
    paint.textSize = titleSize
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.LEFT
    val maxTitleLines = 2
    val wrappedTitle = wrapCached(app.displayTitle, paint, m.usableWidth)
    val shownTitle = when {
        wrappedTitle.isEmpty() -> emptyList()
        wrappedTitle.size <= maxTitleLines -> wrappedTitle
        else -> wrappedTitle.take(maxTitleLines - 1) +
            ellipsizedText(wrappedTitle.drop(maxTitleLines - 1).joinToString(" "), paint, m.usableWidth)
    }
    val titleStart = m.contentTop + m.contentHeight * 0.23f
    val titleLineHeight = m.unit * 0.095f
    var titleBaseline = titleStart
    shownTitle.forEachIndexed { index, line ->
        if (index > 0) titleBaseline += titleLineHeight
        canvas.drawText(line, m.left, titleBaseline, paint)
    }
    var y = titleBaseline + m.unit * 0.066f

    cache.metaLinesFor(app).forEachIndexed { index, line ->
        paint.typeface = normalTypeface
        paint.textSize = m.unit * (if (index == 0) 0.038f else 0.031f)
        paint.color = if (index == 0) Color.rgb(228, 228, 228) else Color.rgb(200, 200, 200)
        drawEllipsized(line, m.left, y, m.usableWidth)
        y += m.unit * (if (index == 0) 0.062f else 0.050f)
    }

    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.030f
    paint.color = Color.rgb(178, 178, 178)
    drawEllipsized(app.statusLine, m.left, y, m.usableWidth)
    y += m.unit * 0.072f

    when (app.kind) {
        ProjectedAppKind.MEDIA -> {
            if (app.hasQueue) {
                // The timeline sits just above the transport bar, in the same
                // place whether the title takes one line or two.
                drawProgress(app, m.tabTop - m.unit * 0.110f)
            } else if (app.ready && app.error.isBlank()) {
                val hint = "Open ${app.label} on your phone and press play; it will appear here."
                paint.typeface = normalTypeface
                paint.textSize = m.unit * 0.034f
                paint.color = Color.rgb(185, 185, 185)
                wrapCached(hint, paint, m.usableWidth).forEach { line ->
                    if (y < m.tabTop - m.unit * 0.06f) {
                        canvas.drawText(line, m.left, y, paint)
                        y += m.unit * 0.048f
                    }
                }
            }
            drawTransport(app, library = false)
        }
        ProjectedAppKind.NAVIGATION -> drawNavigationControls(app)
        ProjectedAppKind.OTHER -> drawSingleBack()
    }
}

private fun CarCanvasRenderer.drawLibrary(app: ProjectedApp) {
    val titleBaseline = m.contentTop + m.contentHeight * 0.20f
    resetPaint()
    drawFittedText("Library", m.left, titleBaseline, m.unit * 0.078f, m.usableWidth)
    val count = app.items.size
    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.029f
    paint.color = Color.rgb(178, 178, 178)
    paint.textAlign = Paint.Align.LEFT
    val summary = "$count item" + (if (count == 1) "" else "s")
    canvas.drawText(summary, m.left, titleBaseline + m.unit * 0.055f, paint)
    if (app.shuffle) {
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Shuffle on", m.right, titleBaseline + m.unit * 0.055f, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    val visibleCount = minOf(app.items.size, m.libraryRows)
    if (visibleCount == 0) {
        paint.typeface = normalTypeface
        paint.textSize = m.unit * 0.036f
        paint.color = Color.rgb(185, 185, 185)
        canvas.drawText("Nothing in the library yet", m.left, m.libraryTop + m.unit * 0.06f, paint)
        return
    }
    val textLeft = m.left + m.unit * 0.050f
    val maxTextWidth = (m.right - textLeft).coerceAtLeast(1f)
    for (index in 0 until visibleCount) {
        val item = app.items[index]
        val rowTop = m.libraryTop + index * m.libraryRowHeight
        val rowBottom = rowTop + m.libraryRowHeight
        val centerY = rowTop + m.libraryRowHeight / 2f
        val active = index == app.activeItem
        if (active) {
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(26, 26, 26)
            cache.workRect.set(m.left, rowTop + m.unit * 0.004f, m.right, rowBottom - m.unit * 0.004f)
            canvas.drawRoundRect(
                cache.workRect,
                m.unit * 0.014f,
                m.unit * 0.014f,
                paint,
            )
            drawPlayPauseIcon(m.left + m.unit * 0.017f, centerY, m.unit * 0.015f, Color.WHITE, pause = false)
        }
        paint.typeface = if (active) boldTypeface else normalTypeface
        paint.textSize = m.unit * 0.041f
        paint.color = if (active) Color.WHITE else Color.rgb(228, 228, 228)
        paint.textAlign = Paint.Align.LEFT
        drawEllipsized(item.title, textLeft, centerY - m.unit * 0.002f, maxTextWidth)
        if (item.subtitle.isNotBlank()) {
            paint.typeface = normalTypeface
            paint.textSize = m.unit * 0.027f
            paint.color = Color.rgb(168, 168, 168)
            drawEllipsized(item.subtitle, textLeft, centerY + m.unit * 0.035f, maxTextWidth)
        }
        if (index < visibleCount - 1) {
            hairline(rowBottom)
        }
    }
}

/** [progressY] is the timeline's center, placed just above the transport bar. */
private fun CarCanvasRenderer.drawProgress(app: ProjectedApp, progressY: Float) {
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = maxOf(2f, m.unit * 0.0045f)
    paint.strokeCap = Paint.Cap.ROUND
    paint.color = Color.rgb(62, 62, 62)
    canvas.drawLine(m.left, progressY, m.right, progressY, paint)

    val fraction = if (app.durationMs > 0L) {
        (app.positionMs.toFloat() / app.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    if (fraction > 0f) {
        val playedTo = m.left + m.usableWidth * fraction
        paint.color = Color.WHITE
        canvas.drawLine(m.left, progressY, playedTo, progressY, paint)
        // A small dot at the playhead makes the position easy to read at a glance.
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
        canvas.drawCircle(playedTo, progressY, m.unit * 0.0072f, paint)
    }
    paint.strokeCap = Paint.Cap.BUTT
    paint.style = Paint.Style.FILL

    val timeSize = m.unit * 0.028f
    paint.typeface = normalTypeface
    paint.textSize = timeSize
    paint.color = Color.rgb(195, 195, 195)
    val timeBaseline = progressY + m.unit * 0.050f
    paint.textAlign = Paint.Align.LEFT
    drawFormattedTime(app.positionMs, m.left, timeBaseline)
    paint.textAlign = Paint.Align.RIGHT
    if (app.durationMs > 0) {
        drawFormattedTime(app.durationMs, m.right, timeBaseline)
    } else {
        canvas.drawText("--:--", m.right, timeBaseline, paint)
    }
    paint.textAlign = Paint.Align.LEFT
}

// ------------------------------------------------------------------ helpers

internal fun CarCanvasRenderer.drawFittedText(
    text: String,
    x: Float,
    baseline: Float,
    size: Float,
    maxWidth: Float,
) {
    paint.typeface = normalTypeface
    paint.textSize = size
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.LEFT
    val measured = paint.measureText(text)
    if (measured > maxWidth && measured > 0f) {
        paint.textSize = size * maxWidth / measured
    }
    canvas.drawText(text, x, baseline, paint)
}

internal fun CarCanvasRenderer.drawEllipsized(text: String, x: Float, baseline: Float, maxWidth: Float) {
    val line = ellipsizedText(text, paint, maxWidth)
    canvas.drawText(line, x, baseline, paint)
}

internal fun CarCanvasRenderer.ellipsizedText(text: String, textPaint: Paint, maxWidth: Float): String =
    cache.ellipsizedText(text, textPaint, maxWidth)

internal fun CarCanvasRenderer.wrapCached(text: String, textPaint: Paint, maxWidth: Float): List<String> =
    cache.wrapCached(text, textPaint, maxWidth)

internal fun CarCanvasRenderer.drawFormattedTime(ms: Long, x: Float, baseline: Float) {
    val builder = cache.timeBuilder
    builder.setLength(0)
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    if (hours > 0) {
        builder.append(hours).append(':')
        appendTwoDigits(builder, minutes)
        builder.append(':')
        appendTwoDigits(builder, seconds)
    } else {
        builder.append(minutes).append(':')
        appendTwoDigits(builder, seconds)
    }
    canvas.drawText(builder, 0, builder.length, x, baseline, paint)
}

private fun appendTwoDigits(out: StringBuilder, value: Int) {
    if (value < 10) out.append('0')
    out.append(value)
}
