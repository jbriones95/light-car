package dev.jbrio.lightcar

import android.os.SystemClock
import android.util.Log
import com.thelightphone.sdk.LightCallAudio
import com.thelightphone.sdk.car.LightCarProtocol
import com.thelightphone.sdk.LightSdkApplication
import com.thelightphone.sdk.LightUsbAccessoryConnection
import dev.jbrio.lightcar.car.AaEnums
import dev.jbrio.lightcar.car.AaInputEvent
import dev.jbrio.lightcar.car.AaProtocolException
import dev.jbrio.lightcar.car.AaSession
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.AaVideoConfig
import dev.jbrio.lightcar.car.CarLogLine
import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.CarSessionState
import dev.jbrio.lightcar.car.HeadUnitPinStore
import dev.jbrio.lightcar.car.HeadUnitTouchMapper
import dev.jbrio.lightcar.car.PhoneCertificate
import dev.jbrio.lightcar.car.PinnedHeadUnitTrustManager
import dev.jbrio.lightcar.car.ProjectionLayout
import java.io.File
import javax.net.ssl.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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

    /** Retry hook for the current USB session; guarded by [lock]. */
    private val sessionRetry = SessionRetry()

    /** The most recent session, kept so the next link can wait for its reader to exit. */
    @Volatile
    private var lastSession: AaSession? = null

    /** Called when a projection session ends, so the tool can stop car audio capture. */
    @Volatile
    var onProjectionEnded: (() -> Unit)? = null

    private val _state = MutableStateFlow<CarSessionState>(CarSessionState.Idle)
    val state: StateFlow<CarSessionState> = _state

    /** Session and diagnostic lines shared with the connection log screens. */
    val log: StateFlow<List<CarLogLine>> = CarLog.lines

    val driveUi = MutableStateFlow(DriveUiState())

    private val router = ProjectedAppRouter(driveUi, ::projectionLayout)

    private val videoController = CarVideoController(
        lock = lock,
        scope = scope,
        driveUi = driveUi,
        currentSession = { session },
        currentState = { _state.value },
        projectionLayout = ::projectionLayout,
        offerFrame = ::offerVideoFrame,
        sendCodecConfig = ::sendVideoCodecConfig,
    )

    fun connect(
        host: String,
        port: Int,
        pkcs12: ByteArray,
        password: String = PhoneCertificate.DEFAULT_PASSWORD,
        filesDir: File? = null,
    ): Result<Unit> = runCatching {
        require(host.isNotBlank()) { "Enter the head unit's address first" }
        require(port in 1..65535) { "Port must be between 1 and 65535" }
        val targetHost = host.trim()
        val targetKey = "$targetHost:$port"
        val pinStore = filesDir?.let { HeadUnitPinStore(File(it, HeadUnitPinStore.FILE_NAME)) }
        val pinned = pinStore?.fingerprint(targetKey)
        val newSession = AaSession.tcp(
            host = targetHost,
            port = port,
            keyManager = keyManagerFor(pkcs12, password),
            trustManager = if (pinStore != null) {
                PinnedHeadUnitTrustManager(pinned)
            } else {
                AaTls.trustAllManager()
            },
            onTlsEstablished = { fingerprint ->
                if (pinStore != null) {
                    if (pinned != null) {
                        if (fingerprint == null || !pinned.equals(fingerprint, ignoreCase = true)) {
                            throw AaProtocolException(
                                "TLS failed: the head unit did not match its saved certificate",
                            )
                        }
                    } else if (fingerprint != null) {
                        if (!pinStore.remember(targetKey, fingerprint)) {
                            val saved = pinStore.fingerprint(targetKey)
                            throw AaProtocolException(
                                if (saved != null) {
                                    "TLS failed: the head unit certificate changed while connecting"
                                } else {
                                    "TLS failed: could not save the Wi-Fi head unit certificate"
                                },
                            )
                        }
                        CarLog.report(
                            CarLogLevel.Info,
                            "Saved Wi-Fi head unit certificate for $targetKey",
                        )
                    } else {
                        CarLog.report(
                            CarLogLevel.Warn,
                            "Wi-Fi head unit presented no certificate; its identity is not pinned",
                        )
                    }
                }
            },
            onInput = ::safeHandleInput,
            onCarAudio = ::handleCarAudio,
            onLogLine = CarLog::append,
            certificateNote = certificateNote(pkcs12, password),
            onVideoRefresh = ::requestVideoRefresh,
        )
        attach(newSession, null)
    }

    /**
     * Starts a USB session. [onRetryable] runs once if the link fails before
     * the head unit starts its handshake, so the caller can reopen the accessory.
     */
    fun connectUsb(
        connection: LightUsbAccessoryConnection,
        pkcs12: ByteArray,
        password: String = PhoneCertificate.DEFAULT_PASSWORD,
        onRetryable: (() -> Unit)? = null,
    ): Result<Unit> = runCatching {
        val newSession = AaSession.usb(
            connection = connection,
            keyManager = keyManagerFor(pkcs12, password),
            onInput = ::safeHandleInput,
            onCarAudio = ::handleCarAudio,
            onLogLine = CarLog::append,
            certificateNote = certificateNote(pkcs12, password),
            onVideoRefresh = ::requestVideoRefresh,
        )
        attach(newSession, onRetryable)
    }

    /**
     * Waits (bounded) for the previous session's reader to exit, so its USB
     * descriptor is not still draining when the next accessory is opened.
     */
    suspend fun awaitPreviousLinkReleased() {
        val previous = lastSession ?: return
        withTimeoutOrNull(LINK_RELEASE_TIMEOUT_MS) { previous.awaitStop() }
    }

    private fun requestVideoRefresh() {
        videoController.requestRefresh()
    }

    private fun safeHandleInput(event: AaInputEvent) {
        runCatching { handleInput(event) }
            .onFailure {
                Log.e(TAG, "Could not handle car input", it)
                CarLog.report(
                    CarLogLevel.Warn,
                    "Could not handle car input: ${it.message ?: it::class.simpleName}",
                )
            }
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
        CarLog.setFile(file)
    }

    fun persistedLog(): List<String> = CarLog.persisted()

    fun clearPersistedLog() = CarLog.clear()

    private fun attach(newSession: AaSession, onRetryable: (() -> Unit)?) {
        synchronized(lock) {
            // Tear down any previous session before adopting this one.
            disconnect(quiet = true, reason = "Reconnecting")
            session = newSession
            sessionRetry.arm(newSession, onRetryable)
            lastSession = newSession
            router.reset()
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
            collectors = listOf(stateJob)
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
            val retry = synchronized(lock) {
                if (session !== source) {
                    null
                } else {
                    val failed = carState is CarSessionState.Failed && source.retryableFailure
                    sessionRetry.consume(source, failed)
                }
            }
            finalizeEndedSession(source, carState)
            if (retry != null) {
                CarLog.report(CarLogLevel.Info, "Retrying the USB connection once")
                retry()
            }
            return
        }
        if (carState.isActive) {
            runCatching { LightCallAudio.start(LightSdkApplication.appContext) }
                .onFailure {
                    CarLog.report(
                        CarLogLevel.Warn,
                        "Call audio routing failed to start: ${it.message ?: it::class.simpleName}",
                    )
                }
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
            videoController.ensure(source)
            // The video channel became ready; make sure an already open map
            // page has its frame stream and visible viewport.
            router.ensureForOpenMap()
        } else {
            videoController.stop()
        }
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
            router.resetGesture()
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
        videoController.stop()
        // Cleanup calls are best-effort: one failing must not skip the rest.
        runCatching { LightCallAudio.stop() }
        oldJobs.forEach { it.cancel() }
        router.cleanup(snapshot)
        runCatching { onProjectionEnded?.invoke() }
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
            sessionRetry.clear()
            collectors = emptyList()
            snapshot = driveUi.value
            router.resetGesture()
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
        videoController.stop()
        // Cleanup calls are best-effort: one failing must not skip the rest.
        runCatching { LightCallAudio.stop() }
        oldJobs.forEach { it.cancel() }
        if (!quiet || oldSession != null) router.cleanup(snapshot)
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

    fun playChime(): Boolean = session?.sendSystemAudio(CarAudio.chime()) ?: false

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
    fun updateApps(apps: List<ProjectedApp>) = router.updateApps(apps)

    /** A PCM chunk captured from the phone's media playback, to send to the car. */
    fun onCapturedPcm(buffer: ByteArray, length: Int) {
        if (length <= 0) return
        session?.sendMediaAudioPcm(buffer, length)
    }

    /** Opens an app on the projected screen; null returns to the launcher. */
    fun openApp(packageName: String?) = router.openApp(packageName)

    /** Toggles between a media app's now-playing page and its library list. */
    fun toggleLibrary() = router.toggleLibrary()

    /** Sends a transport/app command to the open protocol app. */
    fun appCommand(command: String, itemIndex: Int = -1) = router.appCommand(command, itemIndex)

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
                        val result = router.mapGesture.onPress(
                            point.id,
                            point.x,
                            point.y,
                            SystemClock.uptimeMillis(),
                            metrics,
                        )
                        router.handleMapGestureEvent(result)
                        if (inMap) consumed = true
                    }
                    if (consumed) return
                }
                AaEnums.TOUCH_DRAG -> {
                    router.mapGesture.onMove(points, metrics).forEach(router::handleMapGestureEvent)
                    return
                }
                AaEnums.TOUCH_RELEASE -> {
                    if (points.isEmpty()) router.mapGesture.reset() else points.forEach { router.mapGesture.onRelease(it.id) }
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
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(
                        TAG,
                        "Touch raw(${touch.x},${touch.y}) panel ${active.headUnitTouchWidth}x${active.headUnitTouchHeight} " +
                            "-> frame($fx,$fy) action=$action",
                    )
                }
                action?.let {
                    when (it) {
                        is CarUiAction.OpenApp -> openApp(it.packageName)
                        CarUiAction.BackToApps -> openApp(null)
                        CarUiAction.ToggleLibrary -> toggleLibrary()
                        is CarUiAction.Command -> appCommand(it.command, it.itemIndex)
                        else -> router.applyNavAction(it)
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
                router.ensureMapProjection(opened.packageName, alwaysViewport = true)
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

    private const val LINK_RELEASE_TIMEOUT_MS = 2_000L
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


