package dev.jbrio.lightcar

import android.os.SystemClock
import android.util.Log
import com.thelightphone.sdk.car.LightCarProtocol
import dev.jbrio.lightcar.apps.CarAppRegistry
import dev.jbrio.lightcar.car.AaEnums
import dev.jbrio.lightcar.car.AaInputEvent
import dev.jbrio.lightcar.car.AaSession
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.AaVideoConfig
import dev.jbrio.lightcar.car.CarLogLine
import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.CarSessionState
import dev.jbrio.lightcar.car.CarVideoFrame
import dev.jbrio.lightcar.car.HeadUnitTouchMapper
import dev.jbrio.lightcar.car.PhoneCertificate
import dev.jbrio.lightcar.car.ProjectionLayout
import dev.jbrio.lightcar.video.VideoPipeline
import com.thelightphone.sdk.LightCallAudio
import com.thelightphone.sdk.LightSdkApplication
import com.thelightphone.sdk.LightUsbAccessoryConnection
import java.io.File
import javax.net.ssl.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-wide projection session shared by the tool's screens.
 *
 * The Light SDK tool process lives as long as the tool UI does, so a single
 * object owns the socket, the TLS key material and the projected UI model.
 */
object CarSessionController {
    private const val TAG = "LightCar"
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile
    private var session: AaSession? = null
    private var collectors: List<Job> = emptyList()
    private var videoJob: Job? = null
    private var logFile: File? = null

    /** Called when a projection session ends, so the tool can stop car audio capture. */
    @Volatile
    var onProjectionEnded: (() -> Unit)? = null

    private val _state = MutableStateFlow<CarSessionState>(CarSessionState.Idle)
    val state: StateFlow<CarSessionState> = _state

    private val _log = MutableStateFlow<List<CarLogLine>>(emptyList())
    val log: StateFlow<List<CarLogLine>> = _log

    /** Recognizes pan/pinch/double-tap on the projected map page. */
    private val mapGesture = ProjectedMapGesture()

    /**
     * App package whose projected map page was started with project_start.
     * Null while the car is on the launcher/search/results or before the app
     * accepted the command; updateApps retries once the app is bound/ready.
     */
    @Volatile
    private var projectedMapPackage: String? = null

    val driveUi = MutableStateFlow(DriveUiState())

    fun connect(
        host: String,
        port: Int,
        pkcs12: ByteArray,
        password: String = PhoneCertificate.DEFAULT_PASSWORD,
    ): Result<Unit> = runCatching {
        require(host.isNotBlank()) { "Enter the head unit's address first" }
        require(port in 1..65535) { "Port must be between 1 and 65535" }
        val newSession = AaSession.tcp(
            host = host.trim(),
            port = port,
            keyManager = keyManagerFor(pkcs12, password),
            onInput = ::safeHandleInput,
            onCarAudio = ::handleCarAudio,
            onLogLine = ::appendLog,
            certificateNote = certificateNote(pkcs12, password),
        )
        attach(newSession)
    }

    fun connectUsb(
        connection: LightUsbAccessoryConnection,
        pkcs12: ByteArray,
        password: String = PhoneCertificate.DEFAULT_PASSWORD,
    ): Result<Unit> = runCatching {
        val newSession = AaSession.usb(
            connection = connection,
            keyManager = keyManagerFor(pkcs12, password),
            onInput = ::safeHandleInput,
            onCarAudio = ::handleCarAudio,
            onLogLine = ::appendLog,
            certificateNote = certificateNote(pkcs12, password),
        )
        attach(newSession)
    }

    private fun safeHandleInput(event: AaInputEvent) {
        runCatching { handleInput(event) }
            .onFailure { Log.e(TAG, "Could not handle car input", it) }
    }

    private fun keyManagerFor(pkcs12: ByteArray, password: String): KeyManager =
        AaTls.keyManagerFromPkcs12(pkcs12, password.toCharArray())

    private fun certificateNote(pkcs12: ByteArray, password: String): String {
        val info = PhoneCertificate.describe(pkcs12, password)
            ?: return "Certificate: unreadable (check its password)"
        return "Certificate: ${info.subject} | issuer ${info.issuer} | expires ${info.expiresAt} | SHA-256 ${info.fingerprint}"
    }

    /** Where the connection log is persisted, so it survives a process restart. */
    fun setLogFile(file: File) {
        logFile = file
    }

    private fun appendLog(line: CarLogLine) {
        val file = logFile ?: return
        synchronized(lock) {
            runCatching {
                file.parentFile?.mkdirs()
                val stamp = java.time.Instant.ofEpochMilli(line.timeMs)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))
                file.appendText("$stamp ${line.level} ${line.text}\n")
            }
        }
    }

    fun persistedLog(): List<String> =
        logFile?.takeIf { it.isFile }?.readLines().orEmpty()

    fun clearPersistedLog() {
        logFile?.delete()
        _log.value = emptyList()
    }

    private fun attach(newSession: AaSession) {
        synchronized(lock) {
            // Tear down any previous session before adopting this one.
            disconnect(quiet = true, reason = "Reconnecting")
            session = newSession
            projectedMapPackage = null
            mapGesture.reset()
            driveUi.update {
                it.copy(
                    selectedApp = null,
                    showLibrary = false,
                    navPage = NavPage.Map,
                    navQuery = "",
                    connection = "Connecting",
                    detail = "",
                    videoError = "",
                )
            }
            val stateJob = scope.launch {
                newSession.state.collect { carState -> onSessionState(newSession, carState) }
            }
            val logJob = scope.launch {
                var lastLogged: CarLogLine? = null
                newSession.log.collect { lines ->
                    if (synchronized(lock) { session !== newSession }) return@collect
                    val latest = lines.lastOrNull()
                    if (latest != null && latest != lastLogged) {
                        when (latest.level) {
                            CarLogLevel.Warn -> Log.w(TAG, latest.text)
                            CarLogLevel.Error -> Log.e(TAG, latest.text)
                            CarLogLevel.Info -> Log.i(TAG, latest.text)
                        }
                        lastLogged = latest
                    }
                    _log.value = lines
                    driveUi.update { it.copy(logLine = lines.lastOrNull()?.text.orEmpty()) }
                }
            }
            collectors = listOf(stateJob, logJob)
            newSession.start(scope)
        }
    }

    private suspend fun onSessionState(source: AaSession, carState: CarSessionState) {
        var terminal = false
        var wasProjecting = false
        synchronized(lock) {
            if (session !== source) return
            wasProjecting = _state.value is CarSessionState.Projecting
            if (carState is CarSessionState.Failed) {
                Log.e(TAG, "state: ${carState.headline()} ${carState.reason}", source.lastFailure)
            } else {
                Log.i(TAG, "state: ${carState.headline()} ${carState.detailText()}".trim())
            }
            _state.value = carState
            driveUi.update {
                it.copy(connection = carState.headline(), detail = carState.detailText())
            }
            terminal = carState is CarSessionState.Stopped || carState is CarSessionState.Failed
        }
        if (terminal) {
            finalizeEndedSession(source, carState)
            return
        }
        if (carState.isActive) {
            runCatching { LightCallAudio.start(LightSdkApplication.appContext) }
        }
        if (carState is CarSessionState.Projecting) {
            if (!wasProjecting) {
                // One audible confirmation per projection start, once the
                // audio channels have had a moment to come up.
                scope.launch {
                    delay(500)
                    if (session === source && _state.value is CarSessionState.Projecting) {
                        runCatching { source.sendSystemAudio(CarAudio.chime()) }
                    }
                }
            }
            ensureVideoPipeline(source)
            // The video channel became ready; make sure an already open map
            // page has its frame stream and visible viewport.
            val state = driveUi.value
            val opened = state.openedApp
            if (opened?.kind == ProjectedAppKind.NAVIGATION && state.navPage == NavPage.Map) {
                ensureMapProjection(opened.packageName, alwaysViewport = true)
            }
        } else {
            stopVideoPipeline()
        }
    }

    /** Renders and encodes the projected screen for the whole projection, not one screen's lifetime. */
    private fun ensureVideoPipeline(source: AaSession) {
        synchronized(lock) {
            if (videoJob != null) return
            if (session !== source || _state.value !is CarSessionState.Projecting) return
            val layout = projectionLayout()
            driveUi.update { it.copy(videoError = "") }
            videoJob = scope.launch(Dispatchers.Default) {
                val pipeline = VideoPipeline(
                    width = layout.width,
                    height = layout.height,
                    layout = layout,
                    stateProvider = { driveUi.value },
                    onFrame = { timestamp, data -> offerVideoFrame(timestamp, data) },
                    onCodecConfig = { config -> sendVideoCodecConfig(config) },
                    onError = { message ->
                        Log.e(TAG, "Video pipeline failed: $message")
                        driveUi.update { it.copy(videoError = message) }
                        appendLog(
                            CarLogLine(
                                System.currentTimeMillis(),
                                CarLogLevel.Error,
                                "Video pipeline: $message",
                            ),
                        )
                    },
                )
                pipeline.start()
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable + Dispatchers.Default) {
                        pipeline.stop()
                    }
                }
            }
        }
    }

    private fun stopVideoPipeline() {
        val old = synchronized(lock) {
            val current = videoJob
            videoJob = null
            current
        }
        old?.cancel()
    }

    /**
     * The head unit closed or the link failed on its own: drop the dead
     * session, reset projected navigation and stop phone audio capture.
     */
    private fun finalizeEndedSession(source: AaSession, terminal: CarSessionState) {
        val snapshot: DriveUiState
        val oldJobs: List<Job>
        synchronized(lock) {
            if (session !== source) return
            session = null
            oldJobs = collectors
            collectors = emptyList()
            snapshot = driveUi.value
            mapGesture.reset()
            driveUi.update {
                it.copy(
                    selectedApp = null,
                    showLibrary = false,
                    navPage = NavPage.Map,
                    navQuery = "",
                    connection = terminal.headline(),
                    detail = terminal.detailText(),
                    mediaPlaying = false,
                    videoError = "",
                )
            }
        }
        stopVideoPipeline()
        runCatching { LightCallAudio.stop() }
        oldJobs.forEach { it.cancel() }
        cleanupProjectedApps(snapshot)
        runCatching { onProjectionEnded?.invoke() }
    }

    /**
     * Stop navigation projection and pause media apps so a disconnected car
     * cannot leave map streams running or music suddenly playing on the phone.
     */
    private fun cleanupProjectedApps(state: DriveUiState) {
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

    fun disconnect(quiet: Boolean = false) = disconnect(quiet, "Disconnected")

    private fun disconnect(quiet: Boolean, reason: String) {
        val oldSession: AaSession?
        val oldJobs: List<Job>
        val snapshot: DriveUiState
        synchronized(lock) {
            oldSession = session
            oldJobs = collectors
            session = null
            collectors = emptyList()
            snapshot = driveUi.value
            mapGesture.reset()
            if (!quiet) {
                val stopped = CarSessionState.Stopped(reason)
                _state.value = stopped
                driveUi.update {
                    it.copy(
                        selectedApp = null,
                        showLibrary = false,
                        navPage = NavPage.Map,
                        navQuery = "",
                        connection = stopped.headline(),
                        detail = stopped.detailText(),
                        mediaPlaying = false,
                        videoError = "",
                    )
                }
            } else if (oldSession != null) {
                driveUi.update {
                    it.copy(
                        selectedApp = null,
                        showLibrary = false,
                        navPage = NavPage.Map,
                        navQuery = "",
                        videoError = "",
                    )
                }
            }
        }
        stopVideoPipeline()
        runCatching { LightCallAudio.stop() }
        oldJobs.forEach { it.cancel() }
        if (!quiet || oldSession != null) cleanupProjectedApps(snapshot)
        if (oldSession != null) {
            oldSession.stop(if (quiet) "Reconnecting" else reason)
        }
        if (oldSession != null || !quiet) {
            runCatching { onProjectionEnded?.invoke() }
        }
    }

    fun offerVideoFrame(timestampMicros: Long, h264: ByteArray) {
        session?.offerVideoFrame(timestampMicros, h264)
    }

    fun sendVideoCodecConfig(config: ByteArray) {
        session?.sendVideoCodecConfig(config)
    }

    fun playChime() {
        session?.sendSystemAudio(CarAudio.chime())
    }

    fun sendGps(latitude: Double, longitude: Double, accuracyMeters: Int) {
        session?.sendGps(
            timestampMicros = System.nanoTime() / 1_000,
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = accuracyMeters,
            speedMps = 0,
            bearingDegrees = 0,
        )
    }

    fun sendNightMode(isNight: Boolean) {
        session?.sendNightMode(isNight)
    }

    /** The video configuration selected by the head unit's media CONFIG. */
    fun videoConfig(): AaVideoConfig? = session?.selectedVideoConfig

    /** Where the projection UI goes inside the selected video frame. */
    fun projectionLayout(): ProjectionLayout {
        val config = session?.selectedVideoConfig
        if (config != null) return ProjectionLayout.of(config)
        val (width, height) = videoDimensions()
        return ProjectionLayout.full(width, height)
    }

    /** Video size to encode: the resolution of the chosen video config. */
    fun videoDimensions(): Pair<Int, Int> {
        val config = session?.selectedVideoConfig ?: return 1280 to 720
        return config.width to config.height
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

    /** A PCM chunk captured from the phone's media playback, to send to the car. */
    fun onCapturedPcm(buffer: ByteArray, length: Int) {
        if (length <= 0) return
        session?.sendMediaAudioPcm(buffer, length)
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

    /**
     * Starts the map frame stream once for the open navigation app's map page
     * and sends the visible viewport when starting or after a layout change.
     * Safe to call repeatedly; normal state updates do not resend the viewport.
     */
    private fun ensureMapProjection(packageName: String, alwaysViewport: Boolean = false) {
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

    /** Stops the map frame stream for [packageName], or for whichever app owns it. */
    private fun stopMapProjection(packageName: String? = null) {
        val target = projectedMapPackage ?: return
        if (packageName != null && target != packageName) return
        projectedMapPackage = null
        CarAppRegistry.command(target, LightCarProtocol.CMD_PROJECT_STOP)
    }

    /** Sends the visible map area for the current projection layout to the map app. */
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

    private fun handleMapGestureEvent(event: MapGestureEvent?) {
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
    private fun applyNavAction(action: CarUiAction) {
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

    private fun handleInput(event: AaInputEvent) {
        val touch = event.touchLocations.firstOrNull()
        // Interactive projected map: pan, pinch zoom and double-tap recenter,
        // mirroring CoMaps/Organic Maps' Android Auto SurfaceCallback.
        val activeSession = session
        val activeLayout = activeSession?.selectedVideoConfig?.let(ProjectionLayout::of)
        val navState = driveUi.value
        val navMapActive = navState.openedApp?.kind == ProjectedAppKind.NAVIGATION && navState.navPage == NavPage.Map
        if (activeSession != null && activeLayout != null && navMapActive && event.touchAction != null) {
            val mapper = HeadUnitTouchMapper(activeSession.headUnitTouchWidth, activeSession.headUnitTouchHeight, activeLayout)
            val metrics = projectionMetrics(activeLayout)
            val points = event.touchLocations.map { loc ->
                val (fx, fy) = mapper.map(loc.x, loc.y)
                MapTouchPoint(loc.pointerId, fx.toFloat(), fy.toFloat())
            }
            when (event.touchAction) {
                AaEnums.TOUCH_PRESS -> {
                    var consumed = false
                    points.forEach { point ->
                        val inMap = point.x >= metrics.left && point.x <= metrics.right &&
                            point.y >= metrics.contentTop && point.y <= metrics.tabTop
                        val result = mapGesture.onPress(
                            point.id,
                            point.x,
                            point.y,
                            SystemClock.uptimeMillis(),
                            metrics,
                        )
                        handleMapGestureEvent(result)
                        if (inMap) consumed = true
                    }
                    if (consumed) return
                }
                AaEnums.TOUCH_DRAG -> {
                    mapGesture.onMove(points, metrics).forEach(::handleMapGestureEvent)
                    return
                }
                AaEnums.TOUCH_RELEASE -> {
                    if (points.isEmpty()) mapGesture.reset() else points.forEach { mapGesture.onRelease(it.id) }
                    return
                }
            }
        }

        // Act on touch-down only. The head unit sends DOWN and UP for one tap;
        // firing on both would run transport commands twice.
        if (touch != null && event.touchAction == AaEnums.TOUCH_PRESS) {
            val active = session
            val layout = active?.selectedVideoConfig?.let(ProjectionLayout::of)
            if (active != null && layout != null) {
                val mapper = HeadUnitTouchMapper(active.headUnitTouchWidth, active.headUnitTouchHeight, layout)
                val (fx, fy) = mapper.map(touch.x, touch.y)
                val action = DriveInput.actionForTouch(fx, fy, layout, driveUi.value)
                Log.i(
                    TAG,
                    "Touch raw(${touch.x},${touch.y}) panel ${active.headUnitTouchWidth}x${active.headUnitTouchHeight} " +
                        "-> frame($fx,$fy) action=$action",
                )
                action?.let {
                    when (it) {
                        is CarUiAction.OpenApp -> openApp(it.packageName)
                        CarUiAction.BackToApps -> openApp(null)
                        CarUiAction.ToggleLibrary -> toggleLibrary()
                        is CarUiAction.Command -> appCommand(it.command, it.itemIndex)
                        else -> applyNavAction(it)
                    }
                }
            }
        }

        if (event.buttonPressed && driveUi.value.selectedApp != null &&
            event.buttonScanCode in setOf(0x03, 0x04)
        ) {
            val state = driveUi.value
            val opened = state.openedApp
            if (opened?.kind == ProjectedAppKind.NAVIGATION && state.navPage == NavPage.Search) {
                driveUi.update { it.copy(navPage = NavPage.Map) }
                ensureMapProjection(opened.packageName, alwaysViewport = true)
            } else if (opened?.kind == ProjectedAppKind.NAVIGATION && state.navPage == NavPage.Results) {
                driveUi.update { it.copy(navPage = NavPage.Search) }
            } else {
                openApp(null)
            }
            return
        }

        if (event.buttonPressed) {
            val opened = driveUi.value.openedApp
            if (opened?.kind == ProjectedAppKind.NAVIGATION) {
                if (driveUi.value.navPage != NavPage.Map) {
                    if (event.buttonScanCode in setOf(0x55, 0x7E, 0x7F, 0x57, 0x58)) return
                } else {
                    // Steering-wheel transport keys follow the projected map bar.
                    val command = when (event.buttonScanCode) {
                        0x55 -> LightCarProtocol.CMD_TOGGLE
                        0x7E -> LightCarProtocol.CMD_PLAY
                        0x7F -> LightCarProtocol.CMD_PAUSE
                        0x57 -> LightCarProtocol.CMD_NEXT
                        0x58 -> LightCarProtocol.CMD_PREVIOUS
                        else -> null
                    }
                    if (command != null) {
                        appCommand(command)
                        return
                    }
                }
            }
            val selectedMedia = opened?.takeIf { it.kind == ProjectedAppKind.MEDIA }
            if (selectedMedia != null) {
                val command = when (event.buttonScanCode) {
                    0x55 -> LightCarProtocol.CMD_TOGGLE
                    0x7E -> LightCarProtocol.CMD_PLAY
                    0x7F -> LightCarProtocol.CMD_PAUSE
                    0x57 -> LightCarProtocol.CMD_NEXT
                    0x58 -> LightCarProtocol.CMD_PREVIOUS
                    else -> null
                }
                if (command != null) {
                    appCommand(command)
                    return
                }
            }
        }
    }

    private fun handleCarAudio(pcm: ByteArray) {
        driveUi.update { it.copy(carAudioBytes = it.carAudioBytes + pcm.size) }
    }
}

/** True while a session exists and has not stopped or failed. */
val CarSessionState.isActive: Boolean
    get() = when (this) {
        CarSessionState.Idle, is CarSessionState.Stopped, is CarSessionState.Failed -> false
        else -> true
    }

fun CarSessionState.headline(): String = when (this) {
    is CarSessionState.Idle -> "Disconnected"
    is CarSessionState.Connecting -> "Connecting"
    is CarSessionState.Handshaking -> "Handshaking"
    is CarSessionState.Discovering -> "Discovering"
    is CarSessionState.ConnectingChannels -> "Opening channels"
    is CarSessionState.Projecting -> "Projecting"
    is CarSessionState.Connected -> "Connected"
    is CarSessionState.Stopped -> "Disconnected"
    is CarSessionState.Failed -> "Error"
}

fun CarSessionState.detailText(): String = when (this) {
    is CarSessionState.Idle -> ""
    is CarSessionState.Connecting -> target
    is CarSessionState.Handshaking -> detail
    is CarSessionState.Discovering -> "Asking the head unit what it supports"
    is CarSessionState.ConnectingChannels -> "$open of $total channels"
    is CarSessionState.Projecting -> "Video session $videoSession on $headUnit"
    is CarSessionState.Connected -> detail
    is CarSessionState.Stopped -> reason
    is CarSessionState.Failed -> reason
}


