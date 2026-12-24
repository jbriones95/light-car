package dev.jbrio.lightcar.car

import dev.jbrio.lightcar.CarUiAction
import dev.jbrio.lightcar.DriveInput
import dev.jbrio.lightcar.DriveUiState
import dev.jbrio.lightcar.ProjectedApp
import dev.jbrio.lightcar.ProjectedAppKind
import kotlin.test.Test
import kotlin.test.assertEquals

class HeadUnitTouchMapperTest {

    /** The VW MIB3 configuration observed in the projection log. */
    private val layout = ProjectionLayout(
        width = 1920,
        height = 1080,
        marginLeft = 283,
        marginTop = 207,
        marginRight = 283,
        marginBottom = 207,
    )

    private val amp = ProjectedApp(
        packageName = "com.sublunar.amp.lightcar",
        label = "Amp",
        kind = ProjectedAppKind.MEDIA,
        ready = true,
        status = "Paused",
        title = "lightcar-tone",
        subtitle = "Unknown Artist",
        hasQueue = true,
    )

    @Test
    fun `visible-area panel pixels map into the frame margins`() {
        val mapper = HeadUnitTouchMapper(1354, 666, layout)
        assertEquals(283 to 207, mapper.map(0, 0))
        assertEquals(1636 to 872, mapper.map(1353, 665))
        // A tap on the AMP row in the visible area opens Amp.
        val (x, y) = mapper.map(300, 293)
        val state = DriveUiState(apps = listOf(amp))
        assertEquals(CarUiAction.OpenApp(amp.packageName), DriveInput.actionForTouch(x, y, layout, state))
    }

    @Test
    fun `panel larger than the visible area is scaled into it`() {
        val mapper = HeadUnitTouchMapper(1920, 1080, layout)
        // Panel tap corresponding to visible-area (300, 293).
        val rawX = (300f * 1920f / 1354f).toInt()
        val rawY = (293f * 1080f / 666f).toInt()
        val (x, y) = mapper.map(rawX, rawY)
        val state = DriveUiState(apps = listOf(amp))
        assertEquals(CarUiAction.OpenApp(amp.packageName), DriveInput.actionForTouch(x, y, layout, state))
    }

    @Test
    fun `zero-sized declaration uses the visible area`() {
        val mapper = HeadUnitTouchMapper(0, 0, layout)
        assertEquals(283 + 300 to 207 + 200, mapper.map(300, 200))
    }

    @Test
    fun `coordinates past a too-small declaration fall back to visible pixels`() {
        val mapper = HeadUnitTouchMapper(800, 480, layout)
        val (x, y) = mapper.map(1000, 600)
        assertEquals(283 + 1000 to 207 + 600, x to y)
    }

    @Test
    fun `app page transport bar receives mapped taps`() {
        val state = DriveUiState(apps = listOf(amp), selectedApp = amp.packageName)
        val mapper = HeadUnitTouchMapper(1354, 666, layout)
        // CRITICAL: lower area of the visible rectangle, centre of PLAY zone.
        val (x, y) = mapper.map(680, 600)
        val action = DriveInput.actionForTouch(x, y, layout, state)
        assertEquals(CarUiAction.Command(com.thelightphone.sdk.car.LightCarProtocol.CMD_TOGGLE), action)
        // Rightmost control toggles the library view.
        val (lx, ly) = mapper.map(1200, 600)
        assertEquals(CarUiAction.ToggleLibrary, DriveInput.actionForTouch(lx, ly, layout, state))
    }

    @Test
    fun `library rows play the tapped track`() {
        val items = (0 until 4).map { index ->
            dev.jbrio.lightcar.ProjectedItem("id-$index", "Track $index", "Artist $index")
        }
        val app = amp.copy(items = items, activeItem = 1)
        val state = DriveUiState(apps = listOf(app), selectedApp = app.packageName, showLibrary = true)
        val metrics = dev.jbrio.lightcar.projectionMetrics(layout)
        val mapper = HeadUnitTouchMapper(1354, 666, layout)
        val rowY = (metrics.libraryTop + metrics.libraryRowHeight * 2.5f).toInt()
        // Convert the frame-library row y back to raw visible-area y for the mapper.
        val rawY = rowY - layout.marginTop
        val (x, y) = mapper.map(300, rawY)
        assertEquals(
            CarUiAction.Command(com.thelightphone.sdk.car.LightCarProtocol.CMD_PLAY_ITEM, 2),
            DriveInput.actionForTouch(x, y, layout, state),
        )
    }
}
