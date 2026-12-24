package dev.jbrio.lightcar.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.Log
import dev.jbrio.lightcar.DriveUiState
import dev.jbrio.lightcar.NavKey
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

private const val TAG = "LightCarVideo"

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
        resetPaint()
        try {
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
            } else {
                drawHeader()
                if (app == null) drawLauncher(state) else drawAppPage(state, app)
            }
        } catch (error: Throwable) {
            // One bad frame must not kill the video pipeline and leave the
            // head unit black for the rest of the drive.
            Log.e(TAG, "Projected frame render failed", error)
            drawFallbackFrame()
        }
        return bitmap
    }

    private fun resetPaint() {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.alpha = 255
        paint.shader = null
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private fun drawFallbackFrame() {
        canvas.drawColor(Color.BLACK)
        resetPaint()
        drawHeader()
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = m.unit * 0.045f
        paint.color = Color.WHITE
        val cx = (m.left + m.right) / 2f
        val cy = m.contentTop + m.contentHeight * 0.46f
        canvas.drawText("Display unavailable", cx, cy, paint)
        paint.textSize = m.unit * 0.028f
        paint.color = Color.rgb(180, 180, 180)
        canvas.drawText("Recovering the projected screen", cx, cy + m.unit * 0.055f, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    /** Calm clock row used by every projected page (no app-name strap). */
    private fun drawHeader() {
        val size = m.unit * 0.036f
        val clock = clockFormat.format(Date())
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.WHITE
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = size
        canvas.drawText(clock, (m.left + m.right) / 2f, m.contentTop + size * 1.05f, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun hairline(y: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1f, m.unit * 0.0016f)
        paint.color = Color.rgb(52, 52, 52)
        canvas.drawLine(m.left, y, m.right, y, paint)
        paint.style = Paint.Style.FILL
    }

    // ------------------------------------------------------------------ launcher

    private fun drawLauncher(state: DriveUiState) {
        val titleBaseline = m.contentTop + m.contentHeight * 0.175f
        resetPaint()
        drawFittedText("Apps", m.left, titleBaseline, m.unit * 0.078f, m.usableWidth, Typeface.SANS_SERIF, Typeface.NORMAL)

        val statusSize = m.unit * 0.029f
        val statusBaseline = titleBaseline + m.unit * 0.056f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = statusSize
        paint.color = Color.rgb(178, 178, 178)
        paint.textAlign = Paint.Align.LEFT
        val count = state.apps.size
        val appsLabel = if (count == 0) "No apps" else "$count app" + if (count == 1) "" else "s"
        canvas.drawText(state.connection, m.left, statusBaseline, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(appsLabel, m.right, statusBaseline, paint)
        paint.textAlign = Paint.Align.LEFT

        if (state.apps.isEmpty()) {
            drawEmptyLauncher()
            return
        }

        val visible = m.launcherVisible(state.apps)
        visible.forEachIndexed { index, app ->
            val rowTop = m.launcherTop + index * m.launcherRowHeight
            val rowBottom = rowTop + m.launcherRowHeight
            val centerY = rowTop + m.launcherRowHeight / 2f
            val iconRadius = m.unit * 0.037f
            val iconCx = m.left + iconRadius + m.unit * 0.004f
            drawKindIcon(app.kind, iconCx, centerY, iconRadius, Color.WHITE)

            val textLeft = iconCx + iconRadius + m.unit * 0.036f
            val textRight = m.right - m.unit * 0.045f
            val maxTextWidth = (textRight - textLeft).coerceAtLeast(1f)

            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = m.unit * 0.050f
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.LEFT
            val label = app.label
            if (paint.measureText(label) > maxTextWidth && paint.measureText(label) > 0f) {
                paint.textSize *= maxTextWidth / paint.measureText(label)
            }
            canvas.drawText(label, textLeft, centerY - m.unit * 0.004f, paint)

            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = m.unit * 0.028f
            paint.color = Color.rgb(178, 178, 178)
            drawEllipsized(app.launcherDetail, textLeft, centerY + m.unit * 0.042f, maxTextWidth)

            drawChevron(m.right - m.unit * 0.012f, centerY, m.unit * 0.018f, Color.rgb(165, 165, 165))

            if (index < visible.lastIndex) {
                hairline(rowBottom)
            }
        }
    }

    private fun drawEmptyLauncher() {
        var y = m.launcherTop + m.unit * 0.070f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = m.unit * 0.052f
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText("No apps yet", m.left, y, paint)
        y += m.unit * 0.058f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = m.unit * 0.033f
        paint.color = Color.rgb(178, 178, 178)
        val hint = "Install a Light Car app, such as Amp or CompactCast, to see it here."
        wrap(hint, paint, m.usableWidth).forEach { line ->
            if (y < m.bottom - m.unit * 0.02f) {
                canvas.drawText(line, m.left, y, paint)
                y += m.unit * 0.048f
            }
        }
    }

    // ------------------------------------------------------------------ app page

    private fun drawAppPage(state: DriveUiState, app: ProjectedApp) {
        if (app.kind == ProjectedAppKind.MEDIA && state.showLibrary) {
            drawLibrary(app)
            drawTransport(app, library = true)
            return
        }

        // Large title: track title for media, app name otherwise.
        val titleSize = m.unit * 0.078f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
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
        val titleStart = m.contentTop + m.contentHeight * 0.23f
        val titleLineHeight = m.unit * 0.095f
        var titleBaseline = titleStart
        shownTitle.forEachIndexed { index, line ->
            if (index > 0) titleBaseline += titleLineHeight
            canvas.drawText(line, m.left, titleBaseline, paint)
        }
        var y = titleBaseline + m.unit * 0.066f

        app.metaLines.forEachIndexed { index, line ->
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = m.unit * (if (index == 0) 0.038f else 0.031f)
            paint.color = if (index == 0) Color.rgb(228, 228, 228) else Color.rgb(200, 200, 200)
            drawEllipsized(line, m.left, y, m.usableWidth)
            y += m.unit * (if (index == 0) 0.062f else 0.050f)
        }

        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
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
                    paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                    paint.textSize = m.unit * 0.034f
                    paint.color = Color.rgb(185, 185, 185)
                    wrap(hint, paint, m.usableWidth).forEach { line ->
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

    private fun drawLibrary(app: ProjectedApp) {
        val titleBaseline = m.contentTop + m.contentHeight * 0.20f
        resetPaint()
        drawFittedText("Library", m.left, titleBaseline, m.unit * 0.078f, m.usableWidth, Typeface.SANS_SERIF, Typeface.NORMAL)
        val count = app.items.size
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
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

        val visible = app.items.take(m.libraryRows)
        if (visible.isEmpty()) {
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = m.unit * 0.036f
            paint.color = Color.rgb(185, 185, 185)
            canvas.drawText("Nothing in the library yet", m.left, m.libraryTop + m.unit * 0.06f, paint)
            return
        }
        val textLeft = m.left + m.unit * 0.050f
        val maxTextWidth = (m.right - textLeft).coerceAtLeast(1f)
        visible.forEachIndexed { index, item ->
            val rowTop = m.libraryTop + index * m.libraryRowHeight
            val rowBottom = rowTop + m.libraryRowHeight
            val centerY = rowTop + m.libraryRowHeight / 2f
            val active = index == app.activeItem
            if (active) {
                paint.style = Paint.Style.FILL
                paint.color = Color.rgb(26, 26, 26)
                canvas.drawRoundRect(
                    RectF(m.left, rowTop + m.unit * 0.004f, m.right, rowBottom - m.unit * 0.004f),
                    m.unit * 0.014f,
                    m.unit * 0.014f,
                    paint,
                )
                drawPlayPauseIcon(m.left + m.unit * 0.017f, centerY, m.unit * 0.015f, Color.WHITE, pause = false)
            }
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, if (active) Typeface.BOLD else Typeface.NORMAL)
            paint.textSize = m.unit * 0.041f
            paint.color = if (active) Color.WHITE else Color.rgb(228, 228, 228)
            paint.textAlign = Paint.Align.LEFT
            drawEllipsized(item.title, textLeft, centerY - m.unit * 0.002f, maxTextWidth)
            if (item.subtitle.isNotBlank()) {
                paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                paint.textSize = m.unit * 0.027f
                paint.color = Color.rgb(168, 168, 168)
                drawEllipsized(item.subtitle, textLeft, centerY + m.unit * 0.035f, maxTextWidth)
            }
            if (index < visible.lastIndex) {
                hairline(rowBottom)
            }
        }
    }

    /** [progressY] is the timeline's center, placed just above the transport bar. */
    private fun drawProgress(app: ProjectedApp, progressY: Float) {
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
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = timeSize
        paint.color = Color.rgb(195, 195, 195)
        val timeBaseline = progressY + m.unit * 0.050f
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(formatTime(app.positionMs), m.left, timeBaseline, paint)
        val total = if (app.durationMs > 0) formatTime(app.durationMs) else "--:--"
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(total, m.right, timeBaseline, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    private fun drawBarBackdrop() {
        val top = m.tabTop - m.unit * 0.012f
        val left = layout.contentLeft.toFloat()
        val right = (layout.contentLeft + layout.contentWidth).toFloat()
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.BLACK
        canvas.drawRect(left, top, right, m.tabBottom, paint)
        hairline(top)
    }

    private fun drawControlLabel(label: String, centerX: Float, baseline: Float, enabled: Boolean) {
        paint.style = Paint.Style.FILL
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = m.unit * 0.027f
        paint.textAlign = Paint.Align.CENTER
        paint.color = if (enabled) Color.rgb(235, 235, 235) else Color.rgb(112, 112, 112)
        canvas.drawText(label, centerX, baseline, paint)
    }

    /** One bottom-bar control: plain line art, or a filled chip for the primary play/pause action. */
    private fun drawControl(control: Control, centerX: Float, iconCy: Float, labelBaseline: Float, radius: Float) {
        if (control.primary) {
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = if (control.enabled) Color.WHITE else Color.rgb(38, 38, 38)
            canvas.drawCircle(centerX, iconCy, radius * 1.24f, paint)
            control.draw(
                centerX,
                iconCy,
                radius * 0.88f,
                if (control.enabled) Color.BLACK else Color.rgb(116, 116, 116),
            )
        } else {
            control.draw(centerX, iconCy, radius, if (control.enabled) Color.WHITE else Color.rgb(108, 108, 108))
        }
        drawControlLabel(control.label, centerX, labelBaseline, control.enabled)
    }

    private fun drawTransport(app: ProjectedApp, library: Boolean) {
        drawBarBackdrop()
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.30f
        val radius = m.unit * 0.034f
        val labelBaseline = m.tabBottom - m.unit * 0.025f
        val enabled = app.ready && app.hasQueue
        val pauseIcon = app.playing || app.buffering

        val controls = listOf(
            Control("BACK", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
            Control("PREV", enabled) { cx, cy, r, color -> drawPrevIcon(cx, cy, r, color) },
            Control(if (pauseIcon) "PAUSE" else "PLAY", enabled, primary = true) { cx, cy, r, color ->
                drawPlayPauseIcon(cx, cy, r, color, pause = pauseIcon)
            },
            Control("NEXT", enabled) { cx, cy, r, color -> drawNextIcon(cx, cy, r, color) },
            Control(if (library) "PLAYER" else "LIBRARY", true) { cx, cy, r, color ->
                if (library) drawMusicNote(cx, cy, r * 0.8f, color) else drawListIcon(cx, cy, r * 0.75f, color)
            },
        )

        controls.forEachIndexed { index, control ->
            drawControl(control, m.left + m.tabWidth * (index + 0.5f), iconCy, labelBaseline, radius)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    /**
     * Navigation apps use the same calm bottom bar as media apps: BACK, a
     * START/STOP toggle, and NEXT to step through the app's recent routes.
     */
    private fun drawNavigationControls(app: ProjectedApp) {
        drawBarBackdrop()
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.30f
        val radius = m.unit * 0.034f
        val labelBaseline = m.tabBottom - m.unit * 0.025f
        val enabled = app.ready
        val controls = listOf(
            Control("BACK", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
            Control(app.navigationActionLabel, enabled, primary = true) { cx, cy, r, color ->
                drawPlayPauseIcon(cx, cy, r, color, pause = app.playing)
            },
            Control("NEXT", enabled) { cx, cy, r, color -> drawNextIcon(cx, cy, r, color) },
        )
        val zoneWidth = m.usableWidth / controls.size
        controls.forEachIndexed { index, control ->
            drawControl(control, m.left + zoneWidth * (index + 0.5f), iconCy, labelBaseline, radius)
        }
        paint.textAlign = Paint.Align.LEFT
    }

    // ------------------------------------------------------ projected map app

    private fun clearMapBitmap() {
        mapBitmap?.recycle()
        mapBitmap = null
        mapBitmapRevision = -1
        mapBitmapBytes = null
    }

    private fun mapBitmapFor(app: ProjectedApp): Bitmap? {
        if (app.packageName != mapBitmapPackage) {
            clearMapBitmap()
            mapBitmapPackage = app.packageName
        }
        val bytes = app.mapImage
        // A stopped, reset or not-yet-ready app must not leave its last map
        // frame frozen on the car screen.
        if (!app.ready || app.mapRevision <= 0 || bytes == null || bytes.isEmpty()) {
            clearMapBitmap()
            return null
        }
        if (app.mapRevision != mapBitmapRevision || bytes !== mapBitmapBytes) {
            val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            if (decoded != null && !decoded.isRecycled) {
                mapBitmap?.recycle()
                mapBitmap = decoded
                mapBitmapRevision = app.mapRevision
                mapBitmapBytes = bytes
            }
        }
        return mapBitmap?.takeUnless { it.isRecycled }
    }

    private fun drawNavMap(state: DriveUiState, app: ProjectedApp) {
        resetPaint()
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
                layout.contentLeft,
                mapTop.toInt(),
                layout.contentLeft + layout.contentWidth,
                mapBottom.toInt(),
            )
            paint.alpha = 255
            canvas.drawBitmap(image, src, dst, paint)
        }

        // Calm Directions-style guidance block: clock, turn arrow, large
        // instruction and a lighter detail line, over a soft top scrim.
        val rawTitle = app.title.trim()
        val title = if (rawTitle.isBlank() || rawTitle.equals(app.label, ignoreCase = true)) {
            app.label
        } else {
            rawTitle
        }
        val metaLines = app.metaLines.ifEmpty {
            listOfNotNull(
                app.statusLine.takeUnless { it.equals("Navigating", true) }?.takeIf { it.isNotBlank() },
            )
        }
        val showTurn = app.playing || looksLikeGuidance(title)
        val titleSize = m.unit * 0.062f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = titleSize
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        val textLeft = if (showTurn) m.left + m.unit * 0.190f else m.left
        val textWidth = (m.right - textLeft).coerceAtLeast(1f)
        val wrapped = wrap(title, paint, textWidth)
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
            paint.shader = LinearGradient(
                0f, mapTop, 0f, mapTop + infoBand,
                intArrayOf(
                    Color.argb(248, 0, 0, 0),
                    Color.argb(228, 0, 0, 0),
                    Color.argb(0, 0, 0, 0),
                ),
                floatArrayOf(0f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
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
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = titleSize
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText(line, textLeft, titleBaseline + index * lineHeight, paint)
        }
        if (showTurn) {
            val glyphCenterY = titleStart + ((titleLines.size - 1) * lineHeight + titleSize) / 2f
            drawGuidanceGlyph(
                title = title,
                cx = m.left + m.unit * 0.072f,
                cy = glyphCenterY,
                r = m.unit * 0.060f,
                color = Color.WHITE,
            )
        }
        metaLines.forEachIndexed { index, line ->
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = m.unit * (if (index == 0) 0.032f else 0.027f)
            paint.color = if (index == 0) Color.rgb(220, 220, 220) else Color.rgb(188, 188, 188)
            paint.textAlign = Paint.Align.LEFT
            drawEllipsized(line, textLeft, detailBaseline + index * metaStep, textWidth)
        }

        if (image == null) {
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = m.unit * 0.037f
            paint.color = Color.rgb(195, 195, 195)
            paint.textAlign = Paint.Align.CENTER
            val message = when {
                app.error.isNotBlank() -> app.error
                !app.ready -> "Starting map..."
                else -> "Waiting for the map..."
            }
            val centerY = mapTop + infoBand + (m.tabTop - mapTop - infoBand) * 0.42f
            wrap(message, paint, m.usableWidth * 0.76f).take(3).forEachIndexed { index, line ->
                canvas.drawText(line, (m.left + m.right) / 2f, centerY + index * m.unit * 0.050f, paint)
            }
            paint.textAlign = Paint.Align.LEFT
        }

        // Required map attribution stays visible over the last map row.
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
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

        drawControls(
            listOf(
                Control("BACK", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
                Control("SEARCH", true) { cx, cy, r, color -> drawSearchIcon(cx, cy, r, color) },
                Control(app.navigationActionLabel, app.ready, primary = true) { cx, cy, r, color ->
                    drawPlayPauseIcon(cx, cy, r, color, pause = app.playing)
                },
                Control("NEXT", app.ready) { cx, cy, r, color -> drawNextIcon(cx, cy, r, color) },
            ),
        )
    }

    private fun looksLikeGuidance(title: String): Boolean {
        val text = title.lowercase(Locale.US)
        return listOf(
            "turn", "slight", "sharp", "keep", "exit", "continue", "head", "merge",
            "roundabout", "u-turn", "u turn", "arrive", "follow",
        ).any { text.contains(it) }
    }

    private fun drawGuidanceGlyph(title: String, cx: Float, cy: Float, r: Float, color: Int) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.color = color
        paint.strokeWidth = maxOf(3f, r * 0.17f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val text = title.lowercase(Locale.US)
        when {
            text.contains("arriv") -> {
                canvas.drawCircle(cx, cy - r * 0.22f, r * 0.36f, paint)
                canvas.drawLine(cx - r * 0.26f, cy + r * 0.02f, cx, cy + r * 0.62f, paint)
                canvas.drawLine(cx + r * 0.26f, cy + r * 0.02f, cx, cy + r * 0.62f, paint)
            }
            text.contains("roundabout") -> {
                canvas.drawCircle(cx, cy, r * 0.44f, paint)
                canvas.drawLine(cx, cy + r * 0.62f, cx, cy + r * 0.40f, paint)
                canvas.drawLine(cx + r * 0.10f, cy - r * 0.58f, cx + r * 0.44f, cy - r * 0.26f, paint)
                canvas.drawLine(cx + r * 0.44f, cy - r * 0.26f, cx + r * 0.12f, cy - r * 0.14f, paint)
            }
            text.contains("u-turn") || text.contains("u turn") -> {
                val path = Path().apply {
                    moveTo(cx - r * 0.34f, cy + r * 0.68f)
                    lineTo(cx - r * 0.34f, cy - r * 0.12f)
                    quadTo(cx - r * 0.34f, cy - r * 0.58f, cx, cy - r * 0.58f)
                    quadTo(cx + r * 0.34f, cy - r * 0.58f, cx + r * 0.34f, cy - r * 0.12f)
                    lineTo(cx + r * 0.34f, cy + r * 0.34f)
                }
                canvas.drawPath(path, paint)
                canvas.drawLine(cx + r * 0.34f, cy + r * 0.34f, cx + r * 0.06f, cy + r * 0.04f, paint)
                canvas.drawLine(cx + r * 0.34f, cy + r * 0.34f, cx + r * 0.62f, cy + r * 0.04f, paint)
            }
            text.contains("left") || text.contains("right") -> {
                val left = text.contains("left")
                val sign = if (left) -1f else 1f
                val slight = text.contains("slight") || text.contains("keep") || text.contains("exit")
                if (slight) {
                    val startX = cx - sign * r * 0.36f
                    val startY = cy + r * 0.68f
                    val tipX = cx + sign * r * 0.34f
                    val tipY = cy - r * 0.58f
                    canvas.drawLine(startX, startY, tipX, tipY, paint)
                    canvas.drawLine(tipX, tipY, tipX - sign * r * 0.46f, tipY + r * 0.10f, paint)
                    canvas.drawLine(tipX, tipY, tipX - sign * r * 0.05f, tipY + r * 0.46f, paint)
                } else {
                    val path = Path().apply {
                        moveTo(cx + sign * r * 0.30f, cy + r * 0.70f)
                        lineTo(cx + sign * r * 0.30f, cy - r * 0.02f)
                        quadTo(cx + sign * r * 0.30f, cy - r * 0.42f, cx - sign * r * 0.06f, cy - r * 0.42f)
                        lineTo(cx - sign * r * 0.38f, cy - r * 0.42f)
                    }
                    canvas.drawPath(path, paint)
                    canvas.drawLine(cx - sign * r * 0.38f, cy - r * 0.42f, cx - sign * r * 0.10f, cy - r * 0.70f, paint)
                    canvas.drawLine(cx - sign * r * 0.38f, cy - r * 0.42f, cx - sign * r * 0.10f, cy - r * 0.14f, paint)
                }
            }
            else -> {
                canvas.drawLine(cx, cy + r * 0.68f, cx, cy - r * 0.58f, paint)
                canvas.drawLine(cx, cy - r * 0.58f, cx - r * 0.36f, cy - r * 0.20f, paint)
                canvas.drawLine(cx, cy - r * 0.58f, cx + r * 0.36f, cy - r * 0.20f, paint)
            }
        }
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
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
        resetPaint()
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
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
            val fm = paint.fontMetrics
            val caretHalf = caretWidth / 2f
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawRoundRect(
                RectF(caretX, queryBaseline + fm.ascent, caretX + caretWidth, queryBaseline + fm.descent),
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
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        paint.textSize = m.unit * 0.042f
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        val top = NavLayout.keyboardTop(m)
        val rowH = NavLayout.keyRowHeight(m)
        val keyW = NavLayout.keyWidth(m)
        val padY = m.unit * 0.008f
        val keyRadius = m.unit * 0.014f
        val strokeWidth = maxOf(1f, m.unit * 0.0022f)
        val fontMetrics = paint.fontMetrics
        NavLayout.ROWS.forEachIndexed { row, cells ->
            val rowTop = top + row * rowH
            val centerY = rowTop + rowH / 2f
            val baseline = centerY - (fontMetrics.ascent + fontMetrics.descent) / 2f
            cells.forEach { cell ->
                val cellLeft = NavLayout.cellLeft(m, cell)
                val cellRight = cellLeft + NavLayout.cellWidth(m, cell)
                val padX = minOf(keyW * 0.06f, m.unit * 0.014f)
                val topInset = rowTop + padY
                val bottomInset = rowTop + rowH - padY
                val rect = RectF(cellLeft + padX, topInset, cellRight - padX, bottomInset)
                paint.style = Paint.Style.FILL
                paint.color = Color.rgb(32, 32, 32)
                canvas.drawRoundRect(rect, keyRadius, keyRadius, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = strokeWidth
                paint.color = Color.rgb(68, 68, 68)
                canvas.drawRoundRect(rect, keyRadius, keyRadius, paint)
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                when (val key = cell.key) {
                    is NavKey.Glyph -> canvas.drawText(
                        key.char.toString(),
                        (cellLeft + cellRight) / 2f,
                        baseline,
                        paint,
                    )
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
        drawControls(
            listOf(
                Control("CANCEL", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
                Control("SPACE", true) { cx, cy, r, color -> drawSpaceIcon(cx, cy, r, color) },
                Control("SEARCH", !empty) { cx, cy, r, color -> drawSearchIcon(cx, cy, r, color) },
            ),
        )
    }

    private fun drawNavResults(state: DriveUiState, app: ProjectedApp) {
        resetPaint()
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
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
        val visible = items.take(NavLayout.resultRows(m))
        val searching = app.statusLine.contains("search", ignoreCase = true) &&
            app.statusLine.contains("searching", ignoreCase = true)
        val noPlaces = app.statusLine.contains("no places", ignoreCase = true) || app.subtitle.contains("no places", ignoreCase = true)
        if (visible.isEmpty()) {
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
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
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
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            paint.textSize = m.unit * 0.029f
            paint.color = Color.rgb(185, 185, 185)
            paint.textAlign = Paint.Align.LEFT
            drawEllipsized(status, m.left, headingBaseline + m.unit * 0.050f, m.usableWidth)
            visible.forEachIndexed { index, item ->
                val rowTop = top + index * rowH
                paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                paint.textSize = m.unit * 0.045f
                paint.color = Color.WHITE
                paint.textAlign = Paint.Align.LEFT
                val textRight = m.right - m.unit * 0.045f
                val textWidth = (textRight - m.left).coerceAtLeast(1f)
                drawEllipsized(item.title, m.left, rowTop + rowH * 0.44f, textWidth)
                if (item.subtitle.isNotBlank()) {
                    paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                    paint.textSize = m.unit * 0.026f
                    paint.color = Color.rgb(178, 178, 178)
                    drawEllipsized(item.subtitle, m.left, rowTop + rowH * 0.78f, textWidth)
                }
                drawChevron(m.right - m.unit * 0.012f, rowTop + rowH * 0.5f, m.unit * 0.018f, Color.rgb(160, 160, 160))
                if (index < visible.lastIndex) {
                    hairline(rowTop + rowH)
                }
            }
        }
        drawSingleBack()
    }

    private fun drawControls(controls: List<Control>) {
        drawBarBackdrop()
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.30f
        val radius = m.unit * 0.034f
        val labelBaseline = m.tabBottom - m.unit * 0.025f
        val zoneWidth = m.usableWidth / controls.size
        controls.forEachIndexed { index, control ->
            drawControl(control, m.left + zoneWidth * (index + 0.5f), iconCy, labelBaseline, radius)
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
        drawBarBackdrop()
        val tabHeight = m.tabBottom - m.tabTop
        val iconCy = m.tabTop + tabHeight * 0.30f
        val radius = m.unit * 0.034f
        val labelBaseline = m.tabBottom - m.unit * 0.025f
        val centerX = m.left + m.usableWidth / 2f
        drawControl(
            Control("BACK", true) { cx, cy, r, color -> drawBackIcon(cx, cy, r, color) },
            centerX,
            iconCy,
            labelBaseline,
            radius,
        )
    }

    private class Control(
        val label: String,
        val enabled: Boolean,
        val primary: Boolean = false,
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
        while (end > 1 && textPaint.measureText(text.substring(0, end).trimEnd() + "...") > maxWidth) {
            end--
        }
        return text.substring(0, end).trimEnd() + "..."
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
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
