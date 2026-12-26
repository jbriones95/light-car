package dev.jbrio.lightcar

import com.thelightphone.sdk.car.LightCarProtocol
import dev.jbrio.lightcar.apps.CarAppRegistry
import dev.jbrio.lightcar.car.ProjectionLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Open-app state, projected map streaming and media/navigation commands.
 * Owns the projected map gesture recognizer and the package whose map stream
 * was started with project_start. State is in [driveUi]; commands go through
 * [CarAppRegistry], which caches bound clients and drops commands cleanly when
 * an app is not ready.
 */
internal class ProjectedAppRouter(
    private val driveUi: MutableStateFlow<DriveUiState>,
    private val projectionLayout: () -> ProjectionLayout,
) {
    /** Recognizes pan/pinch/double-tap on the projected map page. */
    val mapGesture = ProjectedMapGesture()

    /**
     * App package whose projected map page was started with project_start.
     * Null while the car is on the launcher/search/results or before the app
     * accepted the command; updateApps retries once the app is bound/ready.
     */
    @Volatile
    private var projectedMapPackage: String? = null

    /** Clears the open app's map stream ownership and any in-progress gesture. */
    fun reset() {
        projectedMapPackage = null
        mapGesture.reset()
    }

    fun resetGesture() {
        mapGesture.reset()
    }

    /** Replaces the discovered app list, keeping the open app if it still exists. */
    fun updateApps(apps: List<ProjectedApp>) {
        driveUi.update { state ->
            val stillThere = state.selectedApp?.takeIf { id -> apps.any { it.packageName == id } }
            if (stillThere == null) {
                state.copy(apps = apps, selectedApp = null, showLibrary = false, navPage = NavPage.Map, navQuery = "")
            } else {
                state.copy(apps = apps)
            }
        }
        // Apps appear/become ready after the car page opened. Retry the map
        // handshake then so a late bind never leaves a blank projected map.
        val state = driveUi.value
        val opened = state.openedApp
        if (opened?.kind == ProjectedAppKind.NAVIGATION) {
            if (!opened.ready) {
                stopMapProjection(opened.packageName)
            } else if (state.navPage == NavPage.Map) {
                ensureMapProjection(opened.packageName)
            }
        } else {
            stopMapProjection()
        }
    }

    /** Opens an app on the projected screen; null returns to the launcher. */
    fun openApp(packageName: String?) {
        val previousApp = driveUi.value.openedApp
        val nextApp = packageName?.let { id -> driveUi.value.apps.firstOrNull { it.packageName == id } }
        if (previousApp != null && previousApp.packageName != packageName &&
            previousApp.kind == ProjectedAppKind.NAVIGATION
        ) {
            stopMapProjection(previousApp.packageName)
        }
        if (nextApp?.kind != ProjectedAppKind.NAVIGATION) {
            stopMapProjection()
        }
        driveUi.update {
            it.copy(
                selectedApp = packageName,
                showLibrary = false,
                navPage = NavPage.Map,
                navQuery = "",
            )
        }
        mapGesture.reset()
        if (nextApp != null && nextApp.kind == ProjectedAppKind.NAVIGATION) {
            // project_start is retried by updateApps if the app was still
            // binding when the row was tapped.
            ensureMapProjection(nextApp.packageName, alwaysViewport = true)
        }
    }

    /** Re-ensures the open navigation app's map stream when projection starts. */
    fun ensureForOpenMap() {
        val state = driveUi.value
        val opened = state.openedApp
        if (opened?.kind == ProjectedAppKind.NAVIGATION && state.navPage == NavPage.Map) {
            ensureMapProjection(opened.packageName, alwaysViewport = true)
        }
    }

    /**
     * Starts the map frame stream once for the open navigation app's map page
     * and sends the visible viewport when starting or after a layout change.
     * Safe to call repeatedly; normal state updates do not resend the viewport.
     */
    fun ensureMapProjection(packageName: String, alwaysViewport: Boolean = false) {
        val state = driveUi.value
        val opened = state.openedApp ?: return
        if (opened.packageName != packageName || opened.kind != ProjectedAppKind.NAVIGATION) return
        if (state.navPage != NavPage.Map || !opened.ready) return
        val alreadyStarted = projectedMapPackage == packageName
        if (!alreadyStarted) {
            val started = CarAppRegistry.command(packageName, LightCarProtocol.CMD_PROJECT_START)
            if (!started) return
            projectedMapPackage = packageName
        }
        if (!alreadyStarted || alwaysViewport) sendMapViewport(packageName)
    }

    private fun stopMapProjection(packageName: String? = null) {
        val target = projectedMapPackage ?: return
        if (packageName != null && target != packageName) return
        projectedMapPackage = null
        CarAppRegistry.command(target, LightCarProtocol.CMD_PROJECT_STOP)
    }

    private fun sendMapViewport(packageName: String) {
        val viewport = navMapViewport(projectionLayout())
        CarAppRegistry.mapViewport(
            packageName,
            viewport.left,
            viewport.top,
            viewport.right,
            viewport.bottom,
        )
    }

    fun handleMapGestureEvent(event: MapGestureEvent?) {
        val packageName = driveUi.value.selectedApp ?: return
        when (event) {
            is MapGestureEvent.Scroll -> CarAppRegistry.mapScroll(packageName, event.dx, event.dy)
            is MapGestureEvent.Scale ->
                CarAppRegistry.mapScale(packageName, event.factor, event.focusX, event.focusY)
            MapGestureEvent.Locate -> CarAppRegistry.mapLocate(packageName)
            null -> Unit
        }
    }

    /** Applies a local action on a navigation app's map / search / results pages. */
    fun applyNavAction(action: CarUiAction) {
        val state = driveUi.value
        val packageName = state.selectedApp ?: return
        when (action) {
            CarUiAction.NavOpenSearch -> {
                stopMapProjection(packageName)
                mapGesture.reset()
                driveUi.update { it.copy(navPage = NavPage.Search) }
            }
            is CarUiAction.NavTypeKey -> driveUi.update {
                if (it.navQuery.length < NavLayout.MAX_QUERY_LENGTH) it.copy(navQuery = it.navQuery + action.char) else it
            }
            CarUiAction.NavBackspace -> driveUi.update { it.copy(navQuery = it.navQuery.dropLast(1)) }
            CarUiAction.NavSearchCancel -> {
                mapGesture.reset()
                driveUi.update { it.copy(navPage = NavPage.Map) }
                ensureMapProjection(packageName, alwaysViewport = true)
            }
            CarUiAction.NavSubmitSearch -> {
                val query = state.navQuery.trim()
                if (query.isNotEmpty()) {
                    CarAppRegistry.search(packageName, query)
                    driveUi.update { it.copy(navPage = NavPage.Results) }
                }
            }
            CarUiAction.NavResultsEdit -> {
                mapGesture.reset()
                driveUi.update { it.copy(navPage = NavPage.Search) }
            }
            is CarUiAction.NavSelectResult -> {
                appCommand(LightCarProtocol.CMD_SELECT_RESULT, action.index)
                mapGesture.reset()
                driveUi.update { it.copy(navPage = NavPage.Map, navQuery = "") }
                ensureMapProjection(packageName, alwaysViewport = true)
            }
            else -> Unit
        }
    }

    /** Toggles between a media app's now-playing page and its library list. */
    fun toggleLibrary() {
        driveUi.update { it.copy(showLibrary = !it.showLibrary) }
    }

    /** Sends a transport/app command to the open protocol app. */
    fun appCommand(command: String, itemIndex: Int = -1) {
        val packageName = driveUi.value.selectedApp ?: return
        CarAppRegistry.command(packageName, command, itemIndex)
    }

    /**
     * Stop navigation projection and pause media apps so a disconnected car
     * cannot leave map streams running or music suddenly playing on the phone.
     */
    fun cleanup(state: DriveUiState) {
        val projected = projectedMapPackage
        projectedMapPackage = null
        val openedNav = state.openedApp?.takeIf { it.kind == ProjectedAppKind.NAVIGATION }
        val navToStop = projected ?: openedNav?.packageName
        if (navToStop != null) {
            CarAppRegistry.command(navToStop, LightCarProtocol.CMD_PROJECT_STOP)
        }
        val openedMedia = state.openedApp?.takeIf { it.kind == ProjectedAppKind.MEDIA }
        val handled = mutableSetOf<String>()
        if (openedMedia != null) {
            CarAppRegistry.command(openedMedia.packageName, LightCarProtocol.CMD_PAUSE)
            handled += openedMedia.packageName
        }
        state.apps
            .filter { it.kind == ProjectedAppKind.MEDIA && (it.playing || it.buffering) && it.packageName !in handled }
            .forEach { CarAppRegistry.command(it.packageName, LightCarProtocol.CMD_PAUSE) }
    }
}
