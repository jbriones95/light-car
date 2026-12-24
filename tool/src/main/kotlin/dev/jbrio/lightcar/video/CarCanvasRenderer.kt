package dev.jbrio.lightcar.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import dev.jbrio.lightcar.DriveUiState
import dev.jbrio.lightcar.NavLayout
import dev.jbrio.lightcar.NavPage
import dev.jbrio.lightcar.ProjectedApp
import dev.jbrio.lightcar.ProjectedAppKind
import dev.jbrio.lightcar.ProjectedMetrics
import dev.jbrio.lightcar.car.ProjectionLayout
import dev.jbrio.lightcar.projectionMetrics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Draws the projected Light Car screen with plain Android graphics.
 *
 * The projection is an app launcher for installed tools that speak the Light
 * Car protocol, plus one calm page per app. A media app gets now-playing text,
 * progress and four transport controls; other kinds get the same simple text
 * frame with a back control. Everything is laid out inside
 * [ProjectionLayout]'s content rectangle so head-unit margins and insets never
 * clip the UI.
 */
class CarCanvasRenderer(private val layout: ProjectionLayout) {
    private val width = layout.width
    private val height = layout.height
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.US)
    private val m: ProjectedMetrics = projectionMetrics(layout)
    private var mapBitmap: Bitmap? = null
    private var mapBitmapPackage: String = ""
    private var mapBitmapRevision: Int = -1
    private var mapBitmapBytes: ByteArray? = null

    fun render(state: DriveUiState): Bitmap {
        canvas.drawColor(Color.BLACK)
        val app = state.openedApp
        if (app != null && app.kind == ProjectedAppKind.NAVIGATION) {
            when (state.navPage) {
                NavPage.Map -> drawNavMap(state, app)
                NavPage.Search -> {
                    drawHeader()
                    drawNavSearch(state, app)
                }
                NavPage.Results -> {
                    drawHeader()
                    drawNavResults(state, app)
                }
            }
            return bitmap
        }
        drawHeader()
        if (app == null) drawLauncher(state) else drawAppPage(state, app)
        return bitmap
    }

    private fun drawHeader() {
        val headerSize = m.unit * 0.027f
        val baseline = m.top + headerSize
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = headerSize
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText("LIGHT CAR", m.left, baseline, paint)

        val clock = clockFormat.format(Date())
        canvas.drawText(clock, m.right - paint.measureText(clock), baseline, paint)

        val ruleY = baseline + m.unit * 0.022f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1f, m.unit * 0.0022f)
        paint.color = Color.rgb(90, 90, 90)
        canvas.drawLine(m.left, ruleY, m.right, ruleY, paint)
        paint.style = Paint.Style.FILL
    }

    // ------------------------------------------------------------------ launcher

    private fun drawLauncher(state: DriveUiState) {
        val titleBaseline = m.contentTop + m.contentHeight * 0.235f
        drawFittedText("APPS", m.left, titleBaseline, m.unit * 0.115f, m.usableWidth, Typeface.SANS_SERIF, Typeface.BOLD)

        val statusSize = m.unit * 0.032f
        val statusBaseline = titleBaseline + m.unit * 0.085f
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = statusSize
        paint.color = Color.rgb(170, 170, 170)
        paint.textAlign = Paint.Align.LEFT
        val count = state.apps.size
        val status = buildString {
            append(state.connection.uppercase(Locale.US))
            append(" · ")
            append(if (count == 0) "NO APPS" else "$count APP" + if (count == 1) "" else "S")
        }
        canvas.drawText(status, m.left, statusBaseline, paint)

        if (state.apps.isEmpty()) {
            drawEmptyLauncher()
            return
        }

        val visible = m.launcherVisible(state.apps)
        visible.forEachIndexed { index, app ->
            val rowTop = m.launcherTop + index * m.launcherRowHeight
            val rowBottom = rowTop + m.launcherRowHeight
            val centerY = rowTop + m.launcherRowHeight / 2f
            val iconRadius = m.unit * 0.042f
            val iconCx = m.left + iconRadius + m.unit * 0.010f
            drawKindIcon(app.kind, iconCx, centerY, iconRadius, Color.WHITE)

            val textLeft = iconCx + iconRadius + m.unit * 0.032f
            val textRight = m.right - m.unit * 0.045f
            val maxTextWidth = (textRight - textLeft).coerceAtLeast(1f)

            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            paint.textSize = m.unit * 0.050f
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.LEFT
            val label = app.label.uppercase(Locale.US)
            if (paint.measureText(label) > maxTextWidth) {
                paint.textSize *= maxTextWidth / paint.measureText(label)
            }
            canvas.drawText(label, textLeft, centerY - m.unit * 0.004f, paint)

            paint.typeface = Typeface.MONOSPACE
            paint.textSize = m.unit * 0.030f
            paint.color = Color.rgb(170, 170, 170)
            drawEllipsized(app.launcherDetail, textLeft, centerY + m.unit * 0.042f, maxTextWidth)

            drawChevron(m.right - m.unit * 0.012f, centerY, m.unit * 0.020f, Color.rgb(180, 180, 180))

            if (index < visible.lastIndex) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxOf(1f, m.unit * 0.0018f)
                paint.color = Color.rgb(55, 55, 55)
                canvas.drawLine(m.left, rowBottom, m.right, rowBottom, paint)
                paint.style = Paint.Style.FILL
            }
        }
    }

    private fun drawEmptyLauncher() {
        var y = m.launcherTop + m.unit * 0.055f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = m.unit * 0.050f
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText("NO LIGHT CAR APPS", m.left, y, paint)
        y += m.unit * 0.065f
        paint.typeface = Typeface.SANS_SERIF
        paint.textSize = m.unit * 0.036f
        paint.color = Color.rgb(170, 170, 170)
        val hint = "Apps that implement the Light Car protocol appear here. Install one, such as Amp, to listen while you drive."
        wrap(hint, paint, m.usableWidth).forEach { line ->
            if (y < m.bottom - m.unit * 0.02f) {
                canvas.drawText(line, m.left, y, paint)
                y += m.unit * 0.050f
            }
        }
    }

    // ------------------------------------------------------------------ app page

    private fun drawAppPage(state: DriveUiState, app: ProjectedApp) {
        // Small app name over the page.
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.032f
        paint.color = Color.rgb(170, 170, 170)
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(app.label.uppercase(Locale.US), m.left, m.contentTop + m.contentHeight * 0.15f, paint)

        if (app.kind == ProjectedAppKind.MEDIA && state.showLibrary) {
            drawLibrary(app)
            drawTransport(app, library = true)
            return
        }

        // Large title: track title for media, app name otherwise.
        val titleSize = m.unit * 0.085f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = titleSize
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        val maxTitleLines = 2
        val wrappedTitle = wrap(app.displayTitle, paint, m.usableWidth)
        val shownTitle = when {
            wrappedTitle.isEmpty() -> emptyList()
            wrappedTitle.size <= maxTitleLines -> wrappedTitle
            else -> wrappedTitle.take(maxTitleLines - 1) +
                ellipsizedText(wrappedTitle.drop(maxTitleLines - 1).joinToString(" "), paint, m.usableWidth)
        }
        val titleStart = m.contentTop + m.contentHeight * 0.27f
        val titleLineHeight = m.unit * 0.098f
        var titleBaseline = titleStart
        shownTitle.forEachIndexed { index, line ->
            if (index > 0) titleBaseline += titleLineHeight
            canvas.drawText(line, m.left, titleBaseline, paint)
        }
        var y = titleBaseline + m.unit * 0.070f

        if (app.detailLine.isNotBlank()) {
            paint.typeface = Typeface.SANS_SERIF
            paint.textSize = m.unit * 0.040f
            paint.color = Color.rgb(225, 225, 225)
            drawEllipsized(app.detailLine, m.left, y, m.usableWidth)
            y += m.unit * 0.066f
        }

        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.031f
        paint.color = Color.rgb(175, 175, 175)
        drawEllipsized(app.statusLine.uppercase(Locale.US), m.left, y, m.usableWidth)
        y += m.unit * 0.075f

        if (app.kind == ProjectedAppKind.MEDIA) {
            if (app.hasQueue) {
                drawProgress(app, y)
            } else if (!app.ready || app.error.isNotBlank()) {
                paint.typeface = Typeface.SANS_SERIF
                paint.textSize = m.unit * 0.036f
                paint.color = Color.rgb(190, 190, 190)
                wrap(app.error.ifBlank { "Starting Amp…" }, paint, m.usableWidth).forEach { line ->
                    if (y < m.tabTop - m.unit * 0.06f) {
                        canvas.drawText(line, m.left, y, paint)
                        y += m.unit * 0.050f
                    }
                }
            } else {
                paint.typeface = Typeface.SANS_SERIF
                paint.textSize = m.unit * 0.036f
                paint.color = Color.rgb(190, 190, 190)
                wrap("Choose music in Amp on your phone; it will play and appear here.", paint, m.usableWidth)
                    .forEach { line ->
                        if (y < m.tabTop - m.unit * 0.06f) {
                            canvas.drawText(line, m.left, y, paint)
                            y += m.unit * 0.050f
                        }
                    }
            }
            drawTransport(app, library = false)
        } else if (app.kind == ProjectedAppKind.NAVIGATION) {
            drawNavigationControls(app)
        } else {
            drawSingleBack()
        }
    }

    private fun drawLibrary(app: ProjectedApp) {
        val titleBaseline = m.contentTop + m.contentHeight * 0.25f
        drawFittedText("LIBRARY", m.left, titleBaseline, m.unit * 0.085f, m.usableWidth, Typeface.SANS_SERIF, Typeface.BOLD)
        val count = app.items.size
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.030f
        paint.color = Color.rgb(175, 175, 175)
        paint.textAlign = Paint.Align.LEFT
        val summary = "$count TRACK" + (if (count == 1) "" else "S") + if (app.shuffle) " · SHUFFLE ON" else ""
        canvas.drawText(summary, m.left, titleBaseline + m.unit * 0.060f, paint)

        val visible = app.items.take(m.libraryRows)
        if (visible.isEmpty()) {
            paint.typeface = Typeface.SANS_SERIF
            paint.textSize = m.unit * 0.040f
            paint.color = Color.rgb(190, 190, 190)
            canvas.drawText("No tracks in this app", m.left, m.libraryTop + m.unit * 0.06f, paint)
            return
        }
        val textLeft = m.left + m.unit * 0.055f
        val maxTextWidth = (m.right - textLeft).coerceAtLeast(1f)
        visible.forEachIndexed { index, item ->
            val rowTop = m.libraryTop + index * m.libraryRowHeight
            val rowBottom = rowTop + m.libraryRowHeight
            val centerY = rowTop + m.libraryRowHeight / 2f
            val active = index == app.activeItem
            if (active) {
                drawPlayPauseIcon(m.left + m.unit * 0.018f, centerY, m.unit * 0.018f, Color.WHITE, pause = false)
            }
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            paint.textSize = m.unit * 0.042f
            paint.color = if (active) Color.WHITE else Color.rgb(225, 225, 225)
            paint.textAlign = Paint.Align.LEFT
            drawEllipsized(item.title, textLeft, centerY - m.unit * 0.002f, maxTextWidth)
            if (item.subtitle.isNotBlank()) {
                paint.typeface = Typeface.MONOSPACE
                paint.textSize = m.unit * 0.028f
                paint.color = Color.rgb(165, 165, 165)
                drawEllipsized(item.subtitle, textLeft, centerY + m.unit * 0.036f, maxTextWidth)
            }
            if (index < visible.lastIndex) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxOf(1f, m.unit * 0.0018f)
                paint.color = Color.rgb(55, 55, 55)
                canvas.drawLine(m.left, rowBottom, m.right, rowBottom, paint)
                paint.style = Paint.Style.FILL
            }
        }
    }

    private fun drawProgress(app: ProjectedApp, y: Float) {
        val progressY = y + m.unit * 0.015f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(2f, m.unit * 0.006f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.rgb(65, 65, 65)
        canvas.drawLine(m.left, progressY, m.right, progressY, paint)

        val fraction = if (app.durationMs > 0L) {
            (app.positionMs.toFloat() / app.durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        if (fraction > 0f) {
            paint.color = Color.WHITE
            canvas.drawLine(m.left, progressY, m.left + m.usableWidth * fraction, progressY, paint)
        }
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL

        val timeSize = m.unit * 0.030f
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = timeSize
        paint.color = Color.rgb(200, 200, 200)
        val timeBaseline = progressY + m.unit * 0.050f
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(formatTime(app.positionMs), m.left, timeBaseline, paint)
        val total = if (app.durationMs > 0) formatTime(app.durationMs) else "--:--"
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(total, m.right, timeBaseline, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawTransport(app: ProjectedApp, library: Boolean) {
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.34f
        val radius = m.unit * 0.036f
        val labelSize = m.unit * 0.032f
        val labelBaseline = m.tabBottom - m.unit * 0.024f
        val enabled = app.ready && app.hasQueue
        val pauseIcon = app.playing || app.buffering

        val controls = listOf(
            Control("BACK", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
            Control("PREV", enabled) { cx, cy, r, color -> drawPrevIcon(cx, cy, r, color) },
            Control(if (pauseIcon) "PAUSE" else "PLAY", enabled) { cx, cy, r, color ->
                drawPlayPauseIcon(cx, cy, r, color, pause = pauseIcon)
            },
            Control("NEXT", enabled) { cx, cy, r, color -> drawNextIcon(cx, cy, r, color) },
            Control(if (library) "PLAYER" else "LIBRARY", true) { cx, cy, r, color ->
                if (library) drawMusicNote(cx, cy, r * 0.8f, color) else drawListIcon(cx, cy, r * 0.75f, color)
            },
        )

        controls.forEachIndexed { index, control ->
            val centerX = m.left + m.tabWidth * (index + 0.5f)
            val color = if (control.enabled) Color.WHITE else Color.rgb(110, 110, 110)
            control.draw(centerX, iconCy, radius, color)

            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            paint.textSize = labelSize
            paint.textAlign = Paint.Align.CENTER
            paint.color = if (control.enabled) Color.WHITE else Color.rgb(125, 125, 125)
            canvas.drawText(control.label, centerX, labelBaseline, paint)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    /**
     * Navigation apps use the same calm bottom bar as media apps: BACK, a
     * START/STOP toggle, and NEXT to step through the app's recent routes.
     */
    private fun drawNavigationControls(app: ProjectedApp) {
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.34f
        val radius = m.unit * 0.036f
        val labelSize = m.unit * 0.032f
        val labelBaseline = m.tabBottom - m.unit * 0.024f
        val enabled = app.ready
        val controls = listOf(
            Control("BACK", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
            Control(app.navigationActionLabel, enabled) { cx, cy, r, color ->
                drawPlayPauseIcon(cx, cy, r, color, pause = app.playing)
            },
            Control("NEXT", enabled) { cx, cy, r, color -> drawNextIcon(cx, cy, r, color) },
        )
        val zoneWidth = m.usableWidth / controls.size
        controls.forEachIndexed { index, control ->
            val centerX = m.left + zoneWidth * (index + 0.5f)
            val color = if (control.enabled) Color.WHITE else Color.rgb(110, 110, 110)
            control.draw(centerX, iconCy, radius, color)
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            paint.textSize = labelSize
            paint.textAlign = Paint.Align.CENTER
            paint.color = if (control.enabled) Color.WHITE else Color.rgb(125, 125, 125)
            canvas.drawText(control.label, centerX, labelBaseline, paint)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    // ------------------------------------------------------ projected map app

    private fun mapBitmapFor(app: ProjectedApp): Bitmap? {
        val bytes = app.mapImage
        if (app.packageName != mapBitmapPackage) {
            mapBitmap?.recycle()
            mapBitmap = null
            mapBitmapRevision = -1
            mapBitmapBytes = null
            mapBitmapPackage = app.packageName
        }
        if (bytes != null && (app.mapRevision != mapBitmapRevision || bytes !== mapBitmapBytes)) {
            val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            if (decoded != null) {
                mapBitmap?.recycle()
                mapBitmap = decoded
                mapBitmapRevision = app.mapRevision
                mapBitmapBytes = bytes
            }
        }
        return mapBitmap
    }

    private fun drawNavMap(state: DriveUiState, app: ProjectedApp) {
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
        val mapTop = m.contentTop
        val mapBottom = m.tabBottom
        val image = mapBitmapFor(app)
        if (image != null) {
            val dstW = m.usableWidth
            val dstH = mapBottom - mapTop
            val scale = maxOf(dstW / image.width, dstH / image.height)
            val srcW = dstW / scale
            val srcH = dstH / scale
            val src = Rect(
                ((image.width - srcW) / 2f).toInt(),
                ((image.height - srcH) / 2f).toInt(),
                ((image.width + srcW) / 2f).toInt(),
                ((image.height + srcH) / 2f).toInt(),
            )
            val dst = Rect(
                m.left.toInt(),
                mapTop.toInt(),
                m.right.toInt(),
                mapBottom.toInt(),
            )
            paint.alpha = 255
            canvas.drawBitmap(image, src, dst, paint)
        }

        // Title band. Two lines of guidance get a taller scrim.
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = m.unit * 0.060f
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        val wrapped = wrap(app.displayTitle, paint, m.usableWidth)
        val titleLines = when {
            wrapped.isEmpty() -> listOf(app.displayTitle)
            wrapped.size <= 2 -> wrapped
            else -> listOf(wrapped[0], ellipsizedText(wrapped.drop(1).joinToString(" "), paint, m.usableWidth))
        }
        val twoLines = titleLines.size >= 2
        val infoBand = m.contentHeight * if (twoLines) 0.405f else 0.335f
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(218, 0, 0, 0)
        canvas.drawRect(m.left, mapTop, m.right, mapTop + infoBand, paint)
        drawHeader()

        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.028f
        paint.color = Color.rgb(210, 210, 210)
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(app.label.uppercase(Locale.US), m.left, mapTop + m.contentHeight * 0.145f, paint)
        paint.textAlign = Paint.Align.RIGHT
        paint.color = Color.rgb(180, 180, 180)
        canvas.drawText(
            ellipsizedText(app.statusLine.uppercase(Locale.US), paint, m.usableWidth * 0.45f),
            m.right,
            mapTop + m.contentHeight * 0.145f,
            paint,
        )
        paint.textAlign = Paint.Align.LEFT

        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = m.unit * 0.060f
        paint.color = Color.WHITE
        var titleBaseline = mapTop + m.contentHeight * 0.215f
        titleLines.forEachIndexed { index, line ->
            if (index > 0) titleBaseline += m.unit * 0.070f
            canvas.drawText(line, m.left, titleBaseline, paint)
        }
        if (app.detailLine.isNotBlank()) {
            paint.typeface = Typeface.SANS_SERIF
            paint.textSize = m.unit * 0.032f
            paint.color = Color.rgb(230, 230, 230)
            val detailBaseline = mapTop + m.contentHeight * if (twoLines) 0.368f else 0.300f
            drawEllipsized(app.detailLine, m.left, detailBaseline, m.usableWidth)
        }

        if (image == null) {
            paint.typeface = Typeface.MONOSPACE
            paint.textSize = m.unit * 0.036f
            paint.color = Color.rgb(190, 190, 190)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(
                if (app.ready) "STARTING MAP..." else "MAP NOT READY",
                (m.left + m.right) / 2f,
                mapTop + infoBand + (m.tabTop - infoBand - mapTop) * 0.45f,
                paint,
            )
            paint.textAlign = Paint.Align.LEFT
        }

        // Required map attribution stays visible over the last map row.
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.022f
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(175, 0, 0, 0)
        val attribution = "© OpenStreetMap · Organic Maps"
        val attrBaseline = m.tabTop - m.unit * 0.016f
        val attrWidth = paint.measureText(attribution)
        canvas.drawRect(
            m.left,
            attrBaseline - m.unit * 0.026f,
            m.left + attrWidth + m.unit * 0.026f,
            attrBaseline + m.unit * 0.012f,
            paint,
        )
        paint.color = Color.WHITE
        canvas.drawText(attribution, m.left + m.unit * 0.012f, attrBaseline, paint)

        drawSpeedPill(app)

        drawFourControls(
            listOf(
                Control("BACK", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
                Control("SEARCH", true) { cx, cy, r, color -> drawSearchIcon(cx, cy, r, color) },
                Control(app.navigationActionLabel, app.ready) { cx, cy, r, color ->
                    drawPlayPauseIcon(cx, cy, r, color, pause = app.playing)
                },
                Control("NEXT", app.ready) { cx, cy, r, color -> drawNextIcon(cx, cy, r, color) },
            ),
        )
    }

    /**
     * Speed-limit sign + current-speed pill in the map's bottom-right corner,
     * modelled on CoMaps' Android Auto SurfaceCallback speed pill. Hidden when
     * stationary and without a known limit, like CoMaps' 2 m/s threshold.
     */
    private fun drawSpeedPill(app: ProjectedApp) {
        val speedVisible = app.speedMps >= MIN_VISIBLE_SPEED_MPS
        val limitMps = app.speedLimitMps.takeIf { it > 0.05f }
        if (!speedVisible && limitMps == null) return
        val imperial = Locale.getDefault().country.uppercase(Locale.US) in setOf("US", "LR", "MM", "GB")
        val factor = if (imperial) 2.23694f else 3.6f
        val limitText = limitMps?.let { (it * factor).roundToInt().toString() }.orEmpty()
        val speedText = if (speedVisible) (app.speedMps * factor).roundToInt().toString() else ""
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

        paint.style = Paint.Style.FILL
        paint.color = Color.argb(215, 18, 18, 18)
        canvas.drawRoundRect(RectF(pillLeft, pillTop, right, bottom), radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1.5f, m.unit * 0.0025f)
        paint.color = Color.argb(170, 235, 235, 235)
        canvas.drawRoundRect(RectF(pillLeft, pillTop, right, bottom), radius, radius, paint)
        paint.style = Paint.Style.FILL

        var x = pillLeft + padding
        if (limitMps != null) {
            val signLeft = x
            val signTop = pillTop + padding
            val signRect = RectF(signLeft, signTop, signLeft + signSize, signTop + signSize)
            paint.color = Color.WHITE
            canvas.drawRoundRect(signRect, signSize * 0.13f, signSize * 0.13f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(2f, signSize * 0.07f)
            paint.color = Color.BLACK
            canvas.drawRoundRect(
                RectF(
                    signRect.left + signRect.width() * 0.12f,
                    signRect.top + signRect.height() * 0.12f,
                    signRect.right - signRect.width() * 0.12f,
                    signRect.bottom - signRect.height() * 0.12f,
                ),
                signSize * 0.08f,
                signSize * 0.08f,
                paint,
            )
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            var size = signSize * 0.46f
            paint.textSize = size
            val maxTextWidth = signSize * 0.72f
            val measured = paint.measureText(limitText)
            if (measured > maxTextWidth && measured > 0f) {
                size *= maxTextWidth / measured
                paint.textSize = size
            }
            val baseline = signRect.centerY() - (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f
            canvas.drawText(limitText, signRect.centerX(), baseline, paint)
            x += signSize + if (speedVisible) gap else 0f
        }
        if (speedVisible) {
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = signSize * 0.46f
            paint.color = if (exceeded) Color.rgb(255, 82, 82) else Color.WHITE
            val centerX = x + cellWidth / 2f
            val centerY = pillTop + pillHeight / 2f
            val baseline = centerY - (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f
            canvas.drawText(speedText, centerX, baseline, paint)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawNavSearch(state: DriveUiState, app: ProjectedApp) {
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.028f
        paint.color = Color.rgb(185, 185, 185)
        canvas.drawText("SEARCH ADDRESS", m.left, m.contentTop + m.contentHeight * 0.145f, paint)

        val empty = state.navQuery.isEmpty()
        val queryText = if (empty) "Type an address" else state.navQuery + "|"
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        paint.textSize = m.unit * 0.068f
        paint.color = if (empty) Color.rgb(120, 120, 120) else Color.WHITE
        val measured = paint.measureText(queryText)
        if (measured > m.usableWidth && measured > 0f) {
            paint.textSize *= m.usableWidth / measured
        }
        canvas.drawText(queryText, m.left, m.contentTop + m.contentHeight * 0.238f, paint)

        val ruleY = m.contentTop + m.contentHeight * 0.270f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1f, m.unit * 0.0024f)
        paint.color = Color.rgb(110, 110, 110)
        canvas.drawLine(m.left, ruleY, m.right, ruleY, paint)
        paint.style = Paint.Style.FILL

        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.024f
        paint.color = Color.rgb(160, 160, 160)
        canvas.drawText("LETTERS AND NUMBERS  ·  SEARCH WHEN READY", m.left, m.contentTop + m.contentHeight * 0.312f, paint)

        val top = NavLayout.keyboardTop(m)
        val rowH = NavLayout.keyRowHeight(m)
        val keyW = NavLayout.keyWidth(m)
        NavLayout.KEY_ROWS.forEachIndexed { row, keys ->
            val rowTop = top + row * rowH
            val rowLeft = NavLayout.rowLeft(m, row)
            keys.forEachIndexed { col, ch ->
                val left = rowLeft + col * keyW + keyW * 0.07f
                val right = rowLeft + (col + 1) * keyW - keyW * 0.07f
                val kTop = rowTop + rowH * 0.10f + m.unit * 0.007f
                val kBottom = rowTop + rowH - rowH * 0.10f
                val corner = keyW * 0.12f
                val rect = RectF(left, kTop, right, kBottom)
                paint.style = Paint.Style.FILL
                paint.color = Color.rgb(28, 28, 28)
                canvas.drawRoundRect(rect, corner, corner, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxOf(1f, m.unit * 0.002f)
                paint.color = Color.rgb(92, 92, 92)
                canvas.drawRoundRect(rect, corner, corner, paint)
                paint.style = Paint.Style.FILL
                paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                paint.textSize = m.unit * 0.042f
                paint.color = Color.WHITE
                paint.textAlign = Paint.Align.CENTER
                val metrics = paint.fontMetrics
                val baseline = (kTop + kBottom) / 2f - (metrics.ascent + metrics.descent) / 2f
                canvas.drawText(ch.toString(), (left + right) / 2f, baseline, paint)
            }
        }
        paint.textAlign = Paint.Align.LEFT
        drawFourControls(
            listOf(
                Control("CANCEL", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
                Control("SPACE", true) { cx, cy, r, color -> drawSpaceIcon(cx, cy, r, color) },
                Control("DEL", true) { cx, cy, r, color -> drawDeleteIcon(cx, cy, r, color) },
                Control("SEARCH", true) { cx, cy, r, color -> drawSearchIcon(cx, cy, r, color) },
            ),
        )
    }

    private fun drawNavResults(state: DriveUiState, app: ProjectedApp) {
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.028f
        paint.color = Color.rgb(185, 185, 185)
        canvas.drawText(app.label.uppercase(Locale.US), m.left, m.contentTop + m.contentHeight * 0.145f, paint)
        drawFittedText(
            "“${state.navQuery}”",
            m.left,
            m.contentTop + m.contentHeight * 0.235f,
            m.unit * 0.066f,
            m.usableWidth,
            Typeface.SANS_SERIF,
            Typeface.BOLD,
        )
        val status = app.statusLine.ifBlank { "Search results" }.uppercase(Locale.US)
        paint.typeface = Typeface.MONOSPACE
        paint.textSize = m.unit * 0.028f
        paint.color = Color.rgb(180, 180, 180)
        canvas.drawText(ellipsizedText(status, paint, m.usableWidth), m.left, m.contentTop + m.contentHeight * 0.292f, paint)

        val items = app.items
        val top = NavLayout.resultsTop(m)
        val rowH = NavLayout.resultRowHeight(m)
        val visible = items.take(NavLayout.resultRows(m))
        if (visible.isEmpty()) {
            paint.typeface = Typeface.SANS_SERIF
            paint.textSize = m.unit * 0.040f
            paint.color = Color.rgb(200, 200, 200)
            val message = when {
                status.contains("SEARCHING") -> "Searching offline maps..."
                status.contains("NO PLACES") -> "No places found. Tap BACK and try another address."
                else -> "Waiting for results..."
            }
            wrap(message, paint, m.usableWidth).forEachIndexed { index, line ->
                canvas.drawText(line, m.left, top + m.unit * 0.070f + index * m.unit * 0.052f, paint)
            }
        } else {
            visible.forEachIndexed { index, item ->
                val rowTop = top + index * rowH
                paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                paint.textSize = m.unit * 0.042f
                paint.color = Color.WHITE
                paint.textAlign = Paint.Align.LEFT
                drawEllipsized(item.title, m.left, rowTop + rowH * 0.44f, m.usableWidth)
                if (item.subtitle.isNotBlank()) {
                    paint.typeface = Typeface.MONOSPACE
                    paint.textSize = m.unit * 0.026f
                    paint.color = Color.rgb(175, 175, 175)
                    drawEllipsized("${index + 1}  ${item.subtitle}", m.left, rowTop + rowH * 0.78f, m.usableWidth)
                }
                if (index < visible.lastIndex) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = maxOf(1f, m.unit * 0.0018f)
                    paint.color = Color.rgb(55, 55, 55)
                    canvas.drawLine(m.left, rowTop + rowH, m.right, rowTop + rowH, paint)
                    paint.style = Paint.Style.FILL
                }
            }
        }
        drawSingleBack()
    }

    private fun drawFourControls(controls: List<Control>) {
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        canvas.drawRect(m.left, m.tabTop - m.unit * 0.012f, m.right, m.tabBottom, paint)
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.34f
        val radius = m.unit * 0.036f
        val labelSize = m.unit * 0.030f
        val labelBaseline = m.tabBottom - m.unit * 0.024f
        val zoneWidth = m.usableWidth / controls.size
        controls.forEachIndexed { index, control ->
            val centerX = m.left + zoneWidth * (index + 0.5f)
            val color = if (control.enabled) Color.WHITE else Color.rgb(110, 110, 110)
            control.draw(centerX, iconCy, radius, color)
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            paint.textSize = labelSize
            paint.textAlign = Paint.Align.CENTER
            paint.color = if (control.enabled) Color.WHITE else Color.rgb(125, 125, 125)
            canvas.drawText(control.label, centerX, labelBaseline, paint)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawSearchIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(2f, r * 0.22f)
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawCircle(cx - r * 0.16f, cy - r * 0.16f, r * 0.54f, paint)
        canvas.drawLine(cx + r * 0.24f, cy + r * 0.24f, cx + r * 0.76f, cy + r * 0.76f, paint)
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
    }

    private fun drawSpaceIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(2f, r * 0.32f)
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(cx - r * 0.8f, cy + r * 0.12f, cx + r * 0.8f, cy + r * 0.12f, paint)
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
    }

    private fun drawDeleteIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(2f, r * 0.20f)
        paint.strokeJoin = Paint.Join.ROUND
        val path = Path().apply {
            moveTo(cx - r * 0.10f, cy)
            lineTo(cx + r * 0.25f, cy - r * 0.48f)
            lineTo(cx + r * 0.78f, cy - r * 0.48f)
            lineTo(cx + r * 0.78f, cy + r * 0.48f)
            lineTo(cx + r * 0.25f, cy + r * 0.48f)
            close()
        }
        canvas.drawPath(path, paint)
        canvas.drawLine(cx + r * 0.02f, cy - r * 0.20f, cx + r * 0.42f, cy + r * 0.20f, paint)
        canvas.drawLine(cx + r * 0.42f, cy - r * 0.20f, cx + r * 0.02f, cy + r * 0.20f, paint)
        paint.strokeJoin = Paint.Join.MITER
        paint.style = Paint.Style.FILL
    }

    private fun drawSingleBack() {
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.34f
        val radius = m.unit * 0.036f
        val labelSize = m.unit * 0.032f
        val labelBaseline = m.tabBottom - m.unit * 0.024f
        val centerX = m.left + m.usableWidth / 2f
        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        paint.textSize = labelSize
        paint.textAlign = Paint.Align.CENTER
        paint.color = Color.WHITE
        val label = "BACK"
        val textWidth = paint.measureText(label)
        val totalWidth = radius * 1.4f + m.unit * 0.03f + textWidth
        val startX = centerX - totalWidth / 2f
        drawBackIcon(startX + radius * 0.6f, iconCy, radius, Color.WHITE)
        canvas.drawText(label, startX + radius * 1.4f + m.unit * 0.03f, labelBaseline, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private class Control(
        val label: String,
        val enabled: Boolean,
        val draw: (cx: Float, cy: Float, r: Float, color: Int) -> Unit,
    )

    // ------------------------------------------------------------------ helpers

    private fun drawFittedText(
        text: String,
        x: Float,
        baseline: Float,
        size: Float,
        maxWidth: Float,
        family: Typeface,
        style: Int,
    ) {
        paint.typeface = Typeface.create(family, style)
        paint.textSize = size
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        val measured = paint.measureText(text)
        if (measured > maxWidth && measured > 0f) {
            paint.textSize = size * maxWidth / measured
        }
        canvas.drawText(text, x, baseline, paint)
    }

    private fun drawEllipsized(text: String, x: Float, baseline: Float, maxWidth: Float) {
        val line = ellipsizedText(text, paint, maxWidth)
        canvas.drawText(line, x, baseline, paint)
    }

    private fun ellipsizedText(text: String, textPaint: Paint, maxWidth: Float): String {
        if (textPaint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && textPaint.measureText(text.substring(0, end).trimEnd() + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end).trimEnd() + "…"
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return "%d:%02d".format(minutes, seconds)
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

    // ------------------------------------------------------------------ icons

    private fun drawKindIcon(kind: ProjectedAppKind, cx: Float, cy: Float, r: Float, color: Int) {
        when (kind) {
            ProjectedAppKind.MEDIA -> drawMusicNote(cx, cy, r, color)
            ProjectedAppKind.NAVIGATION -> drawMapIcon(cx, cy, r, color)
            ProjectedAppKind.OTHER -> drawListIcon(cx, cy, r, color)
        }
    }

    private fun drawMusicNote(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1.5f, r * 0.16f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val leftX = cx - r * 0.28f
        val rightX = cx + r * 0.42f
        val topY = cy - r * 0.75f
        val leftHeadY = cy + r * 0.38f
        val rightHeadY = cy + r * 0.22f
        canvas.drawLine(leftX, leftHeadY - r * 0.1f, leftX, topY, paint)
        canvas.drawLine(rightX, rightHeadY - r * 0.1f, rightX, topY + r * 0.16f, paint)
        canvas.drawLine(leftX, topY, rightX, topY + r * 0.16f, paint)
        canvas.drawLine(leftX, topY + r * 0.30f, rightX, topY + r * 0.46f, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(leftX - r * 0.14f, leftHeadY + r * 0.08f, r * 0.22f, paint)
        canvas.drawCircle(rightX - r * 0.14f, rightHeadY + r * 0.08f, r * 0.22f, paint)
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
    }

    private fun drawMapIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1.5f, r * 0.15f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val l = cx - r * 0.85f
        val rt = cx + r * 0.85f
        val t = cy - r * 0.62f
        val b = cy + r * 0.62f
        val third = (rt - l) / 3f
        val fold = r * 0.14f
        val path = Path().apply {
            moveTo(l, t + fold)
            lineTo(l + third, t)
            lineTo(l + 2 * third, t + fold)
            lineTo(rt, t)
            lineTo(rt, b - fold)
            lineTo(l + 2 * third, b)
            lineTo(l + third, b - fold)
            lineTo(l, b)
            close()
        }
        canvas.drawPath(path, paint)
        canvas.drawLine(l + third, t, l + third, b - fold, paint)
        canvas.drawLine(l + 2 * third, t + fold, l + 2 * third, b, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawListIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1.5f, r * 0.16f)
        paint.strokeCap = Paint.Cap.ROUND
        val ys = listOf(cy - r * 0.5f, cy, cy + r * 0.5f)
        for (y in ys) {
            canvas.drawLine(cx - r * 0.45f, y, cx + r * 0.85f, y, paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx - r * 0.82f, y, r * 0.13f, paint)
            paint.style = Paint.Style.STROKE
        }
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun drawChevron(x: Float, cy: Float, half: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1.5f, half * 0.26f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawLine(x - half * 0.45f, cy - half, x + half * 0.35f, cy, paint)
        canvas.drawLine(x + half * 0.35f, cy, x - half * 0.45f, cy + half, paint)
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
    }

    private fun drawBackIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1.5f, r * 0.22f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val path = Path().apply {
            moveTo(cx + r * 0.18f, cy - r * 0.5f)
            lineTo(cx - r * 0.28f, cy)
            lineTo(cx + r * 0.18f, cy + r * 0.5f)
        }
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
    }

    private fun drawPrevIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.FILL
        val triangle = Path().apply {
            moveTo(cx + r * 0.42f, cy - r * 0.5f)
            lineTo(cx - r * 0.28f, cy)
            lineTo(cx + r * 0.42f, cy + r * 0.5f)
            close()
        }
        canvas.drawPath(triangle, paint)
        canvas.drawRoundRect(
            RectF(cx - r * 0.56f, cy - r * 0.5f, cx - r * 0.38f, cy + r * 0.5f),
            r * 0.06f,
            r * 0.06f,
            paint,
        )
    }

    private fun drawNextIcon(cx: Float, cy: Float, r: Float, color: Int) {
        paint.color = color
        paint.style = Paint.Style.FILL
        val triangle = Path().apply {
            moveTo(cx - r * 0.42f, cy - r * 0.5f)
            lineTo(cx + r * 0.28f, cy)
            lineTo(cx - r * 0.42f, cy + r * 0.5f)
            close()
        }
        canvas.drawPath(triangle, paint)
        canvas.drawRoundRect(
            RectF(cx + r * 0.38f, cy - r * 0.5f, cx + r * 0.56f, cy + r * 0.5f),
            r * 0.06f,
            r * 0.06f,
            paint,
        )
    }

    private fun drawPlayPauseIcon(cx: Float, cy: Float, r: Float, color: Int, pause: Boolean) {
        paint.color = color
        paint.style = Paint.Style.FILL
        if (pause) {
            canvas.drawRoundRect(
                RectF(cx - r * 0.44f, cy - r * 0.52f, cx - r * 0.10f, cy + r * 0.52f),
                r * 0.08f,
                r * 0.08f,
                paint,
            )
            canvas.drawRoundRect(
                RectF(cx + r * 0.10f, cy - r * 0.52f, cx + r * 0.44f, cy + r * 0.52f),
                r * 0.08f,
                r * 0.08f,
                paint,
            )
        } else {
            val triangle = Path().apply {
                moveTo(cx - r * 0.34f, cy - r * 0.55f)
                lineTo(cx + r * 0.52f, cy)
                lineTo(cx - r * 0.34f, cy + r * 0.55f)
                close()
            }
            canvas.drawPath(triangle, paint)
        }
    }

    private companion object {
        const val MIN_VISIBLE_SPEED_MPS = 2.0f
    }
}
