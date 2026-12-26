package dev.jbrio.lightcar.video

import android.graphics.Color
import android.graphics.Paint
import dev.jbrio.lightcar.ProjectedApp
import dev.jbrio.lightcar.ProjectedAppKind
import dev.jbrio.lightcar.R
import java.util.Locale

private enum class ControlIcon { Back, Previous, PlayPause, Next, Library, MusicNote, Search, Space }

private fun CarCanvasRenderer.drawBarBackdrop() {
    val top = m.tabTop - m.unit * 0.012f
    val left = layout.contentLeft.toFloat()
    val right = (layout.contentLeft + layout.contentWidth).toFloat()
    paint.style = Paint.Style.FILL
    paint.shader = null
    paint.color = Color.BLACK
    canvas.drawRect(left, top, right, m.tabBottom, paint)
    hairline(top)
}

private fun CarCanvasRenderer.drawControlLabel(label: String, centerX: Float, baseline: Float, enabled: Boolean) {
    paint.style = Paint.Style.FILL
    paint.typeface = normalTypeface
    paint.textSize = m.unit * 0.027f
    paint.textAlign = Paint.Align.CENTER
    paint.color = if (enabled) Color.rgb(235, 235, 235) else Color.rgb(112, 112, 112)
    canvas.drawText(label, centerX, baseline, paint)
}

/** One bottom-bar control: plain line art, or a filled chip for the primary play/pause action. */
private fun CarCanvasRenderer.drawControl(
    label: String,
    enabled: Boolean,
    primary: Boolean,
    icon: ControlIcon,
    centerX: Float,
    iconCy: Float,
    labelBaseline: Float,
    radius: Float,
    pause: Boolean = false,
) {
    val iconRadius: Float
    val iconColor: Int
    if (primary) {
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = if (enabled) Color.WHITE else Color.rgb(38, 38, 38)
        canvas.drawCircle(centerX, iconCy, radius * 1.24f, paint)
        iconRadius = radius * 0.88f
        iconColor = if (enabled) Color.BLACK else Color.rgb(116, 116, 116)
    } else {
        iconRadius = radius
        iconColor = if (enabled) Color.WHITE else Color.rgb(108, 108, 108)
    }
    when (icon) {
        ControlIcon.Back -> drawBackIcon(centerX, iconCy, iconRadius, iconColor)
        ControlIcon.Previous -> drawPrevIcon(centerX, iconCy, iconRadius, iconColor)
        ControlIcon.PlayPause -> drawPlayPauseIcon(centerX, iconCy, iconRadius, iconColor, pause)
        ControlIcon.Next -> drawNextIcon(centerX, iconCy, iconRadius, iconColor)
        ControlIcon.Library -> drawListIcon(centerX, iconCy, iconRadius * 0.75f, iconColor)
        ControlIcon.MusicNote -> drawMusicNote(centerX, iconCy, iconRadius * 0.8f, iconColor)
        ControlIcon.Search -> drawSearchIcon(centerX, iconCy, iconRadius, iconColor)
        ControlIcon.Space -> drawSpaceIcon(centerX, iconCy, iconRadius, iconColor)
    }
    drawControlLabel(label, centerX, labelBaseline, enabled)
}

internal fun CarCanvasRenderer.drawTransport(app: ProjectedApp, library: Boolean) {
    drawBarBackdrop()
    val tabHeight = m.tabBottom - m.tabTop
    val iconCy = m.tabTop + tabHeight * 0.30f
    val radius = m.unit * 0.034f
    val labelBaseline = m.tabBottom - m.unit * 0.025f
    val enabled = app.ready && app.hasQueue
    val pauseIcon = app.playing || app.buffering
    for (index in 0 until 5) {
        val label: String
        val controlEnabled: Boolean
        val primary: Boolean
        val icon: ControlIcon
        val pause: Boolean
        when (index) {
            0 -> {
                label = "BACK"; controlEnabled = true; primary = false; icon = ControlIcon.Back; pause = false
            }
            1 -> {
                label = "PREV"; controlEnabled = enabled; primary = false; icon = ControlIcon.Previous; pause = false
            }
            2 -> {
                label = if (pauseIcon) "PAUSE" else "PLAY"
                controlEnabled = enabled; primary = true; icon = ControlIcon.PlayPause; pause = pauseIcon
            }
            3 -> {
                label = "NEXT"; controlEnabled = enabled; primary = false; icon = ControlIcon.Next; pause = false
            }
            else -> {
                label = if (library) "PLAYER" else "LIBRARY"
                controlEnabled = true; primary = false
                icon = if (library) ControlIcon.MusicNote else ControlIcon.Library; pause = false
            }
        }
        drawControl(
            label,
            controlEnabled,
            primary,
            icon,
            m.left + m.tabWidth * (index + 0.5f),
            iconCy,
            labelBaseline,
            radius,
            pause,
        )
    }
    paint.textAlign = Paint.Align.LEFT
}

/**
 * Navigation apps use the same calm bottom bar as media apps: BACK, a
 * START/STOP toggle, and NEXT to step through the app's recent routes.
 */
internal fun CarCanvasRenderer.drawNavigationControls(app: ProjectedApp) {
    drawBarBackdrop()
    val tabHeight = m.tabBottom - m.tabTop
    val iconCy = m.tabTop + tabHeight * 0.30f
    val radius = m.unit * 0.034f
    val labelBaseline = m.tabBottom - m.unit * 0.025f
    val enabled = app.ready
    val zoneWidth = m.usableWidth / 3f
    for (index in 0 until 3) {
        val label: String
        val controlEnabled: Boolean
        val primary: Boolean
        val icon: ControlIcon
        val pause: Boolean
        when (index) {
            0 -> {
                label = "BACK"; controlEnabled = true; primary = false; icon = ControlIcon.Back; pause = false
            }
            1 -> {
                label = app.navigationActionLabel
                controlEnabled = enabled; primary = true; icon = ControlIcon.PlayPause; pause = app.playing
            }
            else -> {
                label = "NEXT"; controlEnabled = enabled; primary = false; icon = ControlIcon.Next; pause = false
            }
        }
        drawControl(
            label,
            controlEnabled,
            primary,
            icon,
            m.left + zoneWidth * (index + 0.5f),
            iconCy,
            labelBaseline,
            radius,
            pause,
        )
    }
    paint.textAlign = Paint.Align.LEFT
}

internal fun CarCanvasRenderer.drawMapControls(app: ProjectedApp) {
    drawBarBackdrop()
    val tabHeight = m.tabBottom - m.tabTop
    val iconCy = m.tabTop + tabHeight * 0.30f
    val radius = m.unit * 0.034f
    val labelBaseline = m.tabBottom - m.unit * 0.025f
    val zoneWidth = m.usableWidth / 4f
    for (index in 0 until 4) {
        val label: String
        val enabled: Boolean
        val primary: Boolean
        val icon: ControlIcon
        val pause: Boolean
        when (index) {
            0 -> {
                label = "BACK"; enabled = true; primary = false; icon = ControlIcon.Back; pause = false
            }
            1 -> {
                label = "SEARCH"; enabled = true; primary = false; icon = ControlIcon.Search; pause = false
            }
            2 -> {
                label = app.navigationActionLabel
                enabled = app.ready; primary = true; icon = ControlIcon.PlayPause; pause = app.playing
            }
            else -> {
                label = "NEXT"; enabled = app.ready; primary = false; icon = ControlIcon.Next; pause = false
            }
        }
        drawControl(
            label,
            enabled,
            primary,
            icon,
            m.left + zoneWidth * (index + 0.5f),
            iconCy,
            labelBaseline,
            radius,
            pause,
        )
    }
    paint.textAlign = Paint.Align.LEFT
}

internal fun CarCanvasRenderer.drawSearchControls(searchEnabled: Boolean) {
    drawBarBackdrop()
    val tabHeight = m.tabBottom - m.tabTop
    val iconCy = m.tabTop + tabHeight * 0.30f
    val radius = m.unit * 0.034f
    val labelBaseline = m.tabBottom - m.unit * 0.025f
    val zoneWidth = m.usableWidth / 3f
    for (index in 0 until 3) {
        val label: String
        val enabled: Boolean
        val icon: ControlIcon
        when (index) {
            0 -> {
                label = "CANCEL"; enabled = true; icon = ControlIcon.Back
            }
            1 -> {
                label = "SPACE"; enabled = true; icon = ControlIcon.Space
            }
            else -> {
                label = "SEARCH"; enabled = searchEnabled; icon = ControlIcon.Search
            }
        }
        drawControl(
            label,
            enabled,
            false,
            icon,
            m.left + zoneWidth * (index + 0.5f),
            iconCy,
            labelBaseline,
            radius,
        )
    }
    paint.textAlign = Paint.Align.LEFT
}

internal fun CarCanvasRenderer.drawSingleBack() {
    drawBarBackdrop()
    val tabHeight = m.tabBottom - m.tabTop
    val iconCy = m.tabTop + tabHeight * 0.30f
    val radius = m.unit * 0.034f
    val labelBaseline = m.tabBottom - m.unit * 0.025f
    val centerX = m.left + m.usableWidth / 2f
    drawControl(
        "BACK",
        true,
        false,
        ControlIcon.Back,
        centerX,
        iconCy,
        labelBaseline,
        radius,
    )
}

/** Draws one vector icon (Light SDK UI or tool drawable) tinted to [color] inside a square around [cx], [cy]. */
internal fun CarCanvasRenderer.drawIcon(resId: Int, cx: Float, cy: Float, half: Float, color: Int) {
    val icon = cache.icons.getOrPut(resId) {
        runCatching { resources.getDrawable(resId, null)?.mutate() }.getOrNull()
    } ?: return
    val extent = half.toInt().coerceAtLeast(1)
    icon.setBounds((cx - extent).toInt(), (cy - extent).toInt(), (cx + extent).toInt(), (cy + extent).toInt())
    icon.setTint(color)
    icon.alpha = 255
    icon.draw(canvas)
}

internal fun CarCanvasRenderer.drawLauncherIcon(app: ProjectedApp, cx: Float, cy: Float, r: Float, color: Int) {
    val resId = when (app.icon.trim().lowercase(Locale.US)) {
        "podcast", "podcasts", "microphone", "mic" -> R.drawable.ic_proj_podcast
        "audiobook", "audiobooks", "book", "books" -> R.drawable.ic_proj_audiobook
        "music", "note" -> R.drawable.ic_proj_music
        "map", "maps", "navigation" -> R.drawable.ic_proj_map
        "app", "tool", "list", "other" -> R.drawable.ic_proj_list
        else -> when (app.kind) {
            ProjectedAppKind.MEDIA -> R.drawable.ic_proj_music
            ProjectedAppKind.NAVIGATION -> R.drawable.ic_proj_map
            ProjectedAppKind.OTHER -> R.drawable.ic_proj_list
        }
    }
    drawIcon(resId, cx, cy, r * 1.05f, color)
}

internal fun CarCanvasRenderer.drawChevron(x: Float, cy: Float, half: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_chevron, x, cy, half * 1.45f, color)
}

private fun CarCanvasRenderer.drawBackIcon(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_back, cx, cy, r * 1.05f, color)
}

private fun CarCanvasRenderer.drawPrevIcon(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_previous, cx, cy, r * 1.05f, color)
}

private fun CarCanvasRenderer.drawNextIcon(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_next, cx, cy, r * 1.05f, color)
}

internal fun CarCanvasRenderer.drawPlayPauseIcon(cx: Float, cy: Float, r: Float, color: Int, pause: Boolean) {
    drawIcon(if (pause) R.drawable.ic_proj_pause else R.drawable.ic_proj_play, cx, cy, r * 1.05f, color)
}

private fun CarCanvasRenderer.drawSearchIcon(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_search, cx, cy, r * 1.05f, color)
}

private fun CarCanvasRenderer.drawSpaceIcon(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_space, cx, cy, r * 1.05f, color)
}

internal fun CarCanvasRenderer.drawDeleteIcon(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_delete, cx, cy, r * 1.05f, color)
}

private fun CarCanvasRenderer.drawMusicNote(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_music, cx, cy, r * 1.05f, color)
}

private fun CarCanvasRenderer.drawListIcon(cx: Float, cy: Float, r: Float, color: Int) {
    drawIcon(R.drawable.ic_proj_list, cx, cy, r * 1.05f, color)
}
