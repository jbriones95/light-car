package dev.jbrio.lightcar.video

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import dev.jbrio.lightcar.DriveUiState
import dev.jbrio.lightcar.NavPage
import dev.jbrio.lightcar.ProjectedAppKind
import dev.jbrio.lightcar.ProjectedMetrics
import dev.jbrio.lightcar.car.ProjectionLayout
import dev.jbrio.lightcar.projectionMetrics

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
 *
 * This class owns the reusable surface and shared [CarCanvasCache]. Drawing is
 * split by layer: [CarCanvasTextLayer] (header, launcher, app pages, text),
 * [CarCanvasControlLayer] (bottom bars and icons) and [CarCanvasMapLayer]
 * (navigation map, search keyboard, results and speed pill).
 */
class CarCanvasRenderer(
    internal val layout: ProjectionLayout,
    internal val resources: Resources,
    /** Wall clock for the projected header; tests pin it for stable frames. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val width = layout.width
    private val height = layout.height
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    internal val canvas = Canvas(bitmap)
    internal val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val normalTypeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    internal val boldTypeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    internal val fontMetrics = Paint.FontMetrics()
    internal val m: ProjectedMetrics = projectionMetrics(layout)
    internal val cache = CarCanvasCache(layout, m, boldTypeface)

    internal fun nowMs(): Long = clock()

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

    internal fun resetPaint() {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.alpha = 255
        paint.shader = null
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = normalTypeface
    }

    private fun drawFallbackFrame() {
        canvas.drawColor(Color.BLACK)
        resetPaint()
        drawHeader()
        paint.typeface = normalTypeface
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
}
