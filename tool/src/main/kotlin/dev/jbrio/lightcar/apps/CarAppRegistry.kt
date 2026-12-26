package dev.jbrio.lightcar.apps

import android.util.Log
import com.thelightphone.sdk.car.LightCarAppClient
import com.thelightphone.sdk.car.LightCarAppInfo
import com.thelightphone.sdk.car.LightCarAppState
import com.thelightphone.sdk.car.LightCarApps
import com.thelightphone.sdk.car.LightCarProtocol
import dev.jbrio.lightcar.CarLog
import dev.jbrio.lightcar.CarSessionController
import dev.jbrio.lightcar.NavPage
import dev.jbrio.lightcar.ProjectedApp
import dev.jbrio.lightcar.ProjectedAppKind
import dev.jbrio.lightcar.ProjectedItem
import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.CarSessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One bound protocol app, abstracted so discovery/polling can be host-tested. */
interface CarAppConnection {
    val info: LightCarAppInfo
    val state: StateFlow<LightCarAppState>
    fun connect()
    fun disconnect()
    fun requestState()
    fun sendCommand(command: String, itemIndex: Int = -1)
    fun search(query: String)
    fun mapScroll(dx: Float, dy: Float) {}
    fun mapScale(factor: Float, focusX: Float, focusY: Float) {}
    fun mapViewport(left: Float, top: Float, right: Float, bottom: Float) {}
    fun mapLocate() {}
}

/** Discovery + binding host, implemented by [LightCarApps] in production. */
interface CarAppHost {
    fun discover(): List<LightCarAppInfo>
    fun connect(info: LightCarAppInfo): CarAppConnection
}

private class SdkCarAppHost(private val apps: LightCarApps) : CarAppHost {
    override fun discover(): List<LightCarAppInfo> = apps.discover()
    override fun connect(info: LightCarAppInfo): CarAppConnection = SdkCarAppConnection(apps.connect(info))
}

private class SdkCarAppConnection(private val client: LightCarAppClient) : CarAppConnection {
    override val info: LightCarAppInfo get() = client.info
    override val state: StateFlow<LightCarAppState> get() = client.state
    override fun connect() = client.connect()
    override fun disconnect() = client.disconnect()
    override fun requestState() = client.requestState()
    override fun sendCommand(command: String, itemIndex: Int) = client.sendCommand(command, itemIndex)
    override fun search(query: String) = client.sendSearch(query)
    override fun mapScroll(dx: Float, dy: Float) = client.sendMapScroll(dx, dy)
    override fun mapScale(factor: Float, focusX: Float, focusY: Float) =
        client.sendMapScale(factor, focusX, focusY)
    override fun mapViewport(left: Float, top: Float, right: Float, bottom: Float) =
        client.sendMapViewport(left, top, right, bottom)
    override fun mapLocate() = client.sendMapLocate()
}

private data class CachedMap(val revision: Int, val bytes: ByteArray?, val mime: String)

/**
 * Keeps Light Car's view of installed protocol apps up to date.
 *
 * Discovery, binding and the Messenger details live in the SDK's
 * [LightCarApps] host; this object turns their state snapshots into the
 * [ProjectedApp] model read by the UI and routes commands back.
 */
object CarAppRegistry {
    private const val TAG = "LightCarApps"

    /** Polling tick: fast only while the interactive map page is visible. */
    private const val FAST_MAP_POLL_MS = 140L
    private const val POLL_TICK_MS = 500L
    private const val MEDIA_POLL_MS = 500L
    private const val PROJECTED_POLL_MS = 1_500L
    private const val IDLE_POLL_MS = 1_500L
    private const val REDISCOVER_MS = 5_000L

    private val lock = Any()
    private val clients = LinkedHashMap<String, CarAppConnection>()
    private var host: CarAppHost? = null
    private var scope: CoroutineScope? = null
    private var jobs: List<Job> = emptyList()
    @Volatile
    private var lastPublished: List<ProjectedApp> = emptyList()
    private val lastStates = HashMap<String, LightCarAppState>()
    private val projected = HashMap<String, ProjectedApp>()
    private val mapImages = HashMap<String, CachedMap>()

    /** Starts discovery/binding/polling against the SDK host (production path). */
    fun start(apps: LightCarApps) = start(SdkCarAppHost(apps), Dispatchers.Default)

    /**
     * Starts discovery/binding/polling against any [CarAppHost]. Runs off the
     * main thread by default so package scans and service binding never block
     * UI input or the first frame.
     */
    fun start(host: CarAppHost, dispatcher: CoroutineDispatcher = Dispatchers.Default) {
        synchronized(lock) {
            if (scope != null) return
            this.host = host
            val newScope = CoroutineScope(SupervisorJob() + dispatcher)
            scope = newScope
            jobs = listOf(
                newScope.launch {
                    runCatching { refreshInstalled() }
                        .onFailure { logWarn("Initial discovery failed: ${it.message}") }
                    var nowMs = 0L
                    val lastPolled = HashMap<String, Long>()
                    while (isActive) {
                        val snapshot = synchronized(lock) { clients.values.toList() }
                        val state = CarSessionController.driveUi.value
                        val opened = state.openedApp
                        val activeMap = opened
                            ?.takeIf { it.kind == ProjectedAppKind.NAVIGATION && state.navPage == NavPage.Map }
                            ?.packageName
                        val projecting = CarSessionController.state.value is CarSessionState.Projecting
                        snapshot.forEach { client ->
                            val packageName = client.info.packageName
                            val interval = pollInterval(client.info.kind, packageName, activeMap, projecting)
                            val last = lastPolled[packageName]
                            if (last == null || nowMs - last >= interval) {
                                runCatching { client.requestState() }
                                    .onFailure { logWarn("State request failed for $packageName: ${it.message}") }
                                lastPolled[packageName] = nowMs
                            }
                        }
                        if (lastPolled.isNotEmpty()) {
                            val names = snapshot.map { it.info.packageName }.toSet()
                            lastPolled.keys.retainAll(names)
                        }
                        publish()
                        val waitMs = if (activeMap != null) FAST_MAP_POLL_MS else POLL_TICK_MS
                        nowMs += waitMs
                        delay(waitMs)
                    }
                },
                newScope.launch {
                    while (isActive) {
                        delay(REDISCOVER_MS)
                        runCatching { refreshInstalled() }
                            .onFailure { logWarn("Rediscovery failed: ${it.message}") }
                    }
                },
            )
            logInfo("Light Car app registry started")
        }
    }

    /** Stops discovery and disconnects every app. Used on teardown and in host tests. */
    fun stop() {
        val oldScope: CoroutineScope?
        val oldJobs: List<Job>
        val oldClients: List<CarAppConnection>
        synchronized(lock) {
            oldScope = scope
            oldJobs = jobs
            oldClients = clients.values.toList()
            clients.clear()
            jobs = emptyList()
            scope = null
            host = null
            lastPublished = emptyList()
            lastStates.clear()
            projected.clear()
            mapImages.clear()
        }
        oldJobs.forEach { it.cancel() }
        oldScope?.cancel()
        oldClients.forEach { it.disconnect() }
        CarSessionController.updateApps(emptyList())
    }

    /** Sends a command to one registered app. Returns false when it is not connected. */
    fun command(packageName: String, command: String, itemIndex: Int = -1): Boolean =
        sendToApp(packageName, "app command '$command'") { it.sendCommand(command, itemIndex) }

    /** Sends an address query to one registered app (projected search keyboard). */
    fun search(packageName: String, query: String): Boolean =
        sendToApp(packageName, "map search") { it.search(query) }

    /** Forwards a pan gesture to the projected map app. */
    fun mapScroll(packageName: String, dx: Float, dy: Float): Boolean =
        sendToApp(packageName, "map scroll") { it.mapScroll(dx, dy) }

    /** Forwards a pinch-zoom gesture to the projected map app. */
    fun mapScale(packageName: String, factor: Float, focusX: Float, focusY: Float): Boolean =
        sendToApp(packageName, "map zoom") { it.mapScale(factor, focusX, focusY) }

    /** Tells the projected map app which part of its frame is visible. */
    fun mapViewport(packageName: String, left: Float, top: Float, right: Float, bottom: Float): Boolean =
        sendToApp(packageName, "map viewport") { it.mapViewport(left, top, right, bottom) }

    /** Asks the projected map app to recenter/follow the current location. */
    fun mapLocate(packageName: String): Boolean =
        sendToApp(packageName, "map locate") { it.mapLocate() }

    /**
     * A missing client returns false normally (the app is not bound yet and
     * the controller retries). An exception means the binder or Messenger
     * broke, so it is reported once to the connection log.
     */
    private inline fun sendToApp(
        packageName: String,
        action: String,
        send: (CarAppConnection) -> Unit,
    ): Boolean {
        val client = synchronized(lock) { clients[packageName] } ?: return false
        return runCatching {
            send(client)
            true
        }.onFailure {
            CarLog.report(
                CarLogLevel.Warn,
                "Could not send $action to $packageName: ${it.message ?: it::class.simpleName}",
            )
        }.getOrDefault(false)
    }

    private fun pollInterval(
        kind: String,
        packageName: String,
        activeMap: String?,
        projecting: Boolean,
    ): Long {
        if (!projecting) return IDLE_POLL_MS
        if (packageName == activeMap) return FAST_MAP_POLL_MS
        val media = kind.equals("MEDIA", ignoreCase = true) ||
            kind.equals("MUSIC", ignoreCase = true) ||
            kind.equals("AUDIO", ignoreCase = true)
        return if (media) MEDIA_POLL_MS else PROJECTED_POLL_MS
    }

    private fun refreshInstalled() {
        val host = host ?: return
        val discovered = runCatching { host.discover() }.getOrNull() ?: run {
            // A transient discovery failure must not unbind every working app.
            logWarn("Discovery failed; keeping existing apps")
            return
        }
        val removed = mutableListOf<CarAppConnection>()
        val added = mutableListOf<CarAppConnection>()
        synchronized(lock) {
            val names = discovered.map { it.packageName }.toSet()
            val iterator = clients.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in names) {
                    removed += entry.value
                    iterator.remove()
                }
            }
        }
        discovered.forEach { info ->
            val alreadyBound = synchronized(lock) { info.packageName in clients }
            if (alreadyBound) return@forEach
            val client = runCatching { host.connect(info) }.getOrNull() ?: run {
                logWarn("Could not bind ${info.packageName}; will retry")
                return@forEach
            }
            val connected = runCatching {
                client.connect()
                true
            }.getOrDefault(false)
            if (!connected) {
                runCatching { client.disconnect() }
                logWarn("Could not connect ${info.packageName}; will retry")
                return@forEach
            }
            val adopted = synchronized(lock) {
                if (info.packageName in clients || host !== this.host) {
                    false
                } else {
                    clients[info.packageName] = client
                    added += client
                    true
                }
            }
            if (adopted) {
                logInfo("Discovered Light Car app: ${info.label} (${info.packageName}, ${info.kind})")
            } else {
                runCatching { client.disconnect() }
            }
        }
        if (removed.isNotEmpty()) {
            removed.forEach {
                runCatching { it.disconnect() }
                synchronized(lock) {
                    mapImages.remove(it.info.packageName)
                    lastStates.remove(it.info.packageName)
                    projected.remove(it.info.packageName)
                }
            }
        }
        if (added.isNotEmpty() || removed.isNotEmpty()) publish()
    }

    private fun publish() {
        val snapshot = synchronized(lock) { clients.values.toList() }
        if (snapshot.isEmpty()) {
            if (lastPublished.isEmpty()) return
            lastPublished = emptyList()
            synchronized(lock) {
                lastStates.clear()
                projected.clear()
            }
            CarSessionController.updateApps(emptyList())
            return
        }
        val anyChanged = synchronized(lock) {
            snapshot.any { client -> lastStates[client.info.packageName] !== client.state.value }
        }
        if (!anyChanged && lastPublished.size == snapshot.size) return
        val apps = synchronized(lock) {
            snapshot.mapNotNull { client ->
                val packageName = client.info.packageName
                val state = client.state.value
                if (lastStates[packageName] === state) {
                    projected[packageName]
                } else {
                    runCatching { map(client.info, state, projected[packageName]) }
                        .onFailure { logWarn("Could not read $packageName: ${it.message}") }
                        .getOrNull()
                        ?.also {
                            projected[packageName] = it
                            lastStates[packageName] = state
                        }
                }
            }.sortedBy { it.label.lowercase() }
        }
        if (apps == lastPublished) return
        val summaryChanged = apps.map { Triple(it.packageName, it.statusLine, it.title) } !=
            lastPublished.map { Triple(it.packageName, it.statusLine, it.title) }
        lastPublished = apps
        CarSessionController.updateApps(apps)
        if (summaryChanged) {
            logInfo("Apps: " + apps.joinToString { "${it.label} ${it.launcherDetail}" })
        }
    }

    private fun map(info: LightCarAppInfo, state: LightCarAppState, previous: ProjectedApp?): ProjectedApp {
        val kind = when {
            info.kind.equals(LightCarProtocol.KIND_MEDIA, true) ||
                info.kind.equals("MUSIC", true) ||
                info.kind.equals("AUDIO", true) -> ProjectedAppKind.MEDIA

            info.kind.equals(LightCarProtocol.KIND_NAVIGATION, true) ||
                info.kind.equals("NAV", true) -> ProjectedAppKind.NAVIGATION

            else -> ProjectedAppKind.OTHER
        }
        // Keep the previous ByteArray instance while the revision is unchanged,
        // so ProjectedApp equality stays cheap and stable between 500 ms polls.
        val mapImage: ByteArray?
        val mapMime: String
        val incoming = state.mapImage
        if (state.mapRevision <= 0 || !state.ready || incoming == null || incoming.isEmpty()) {
            mapImage = null
            mapMime = ""
            synchronized(lock) { mapImages.remove(info.packageName) }
        } else {
            val cached = synchronized(lock) { mapImages[info.packageName] }
            if (cached != null && cached.revision == state.mapRevision && cached.mime == state.mapMime) {
                mapImage = cached.bytes
                mapMime = cached.mime
            } else {
                mapImage = incoming
                mapMime = state.mapMime
                synchronized(lock) {
                    mapImages[info.packageName] = CachedMap(state.mapRevision, incoming, mapMime)
                }
            }
        }
        return ProjectedApp(
            packageName = info.packageName,
            label = info.label,
            kind = kind,
            icon = state.icon.trim().lowercase(),
            ready = state.ready,
            status = state.status,
            title = state.title,
            subtitle = state.subtitle,
            album = state.album,
            playing = state.playing,
            buffering = state.buffering,
            hasQueue = state.hasQueue,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            error = state.error,
            items = itemsFor(state, previous?.items),
            activeItem = state.activeItem,
            shuffle = state.shuffle,
            mapImage = mapImage,
            mapRevision = state.mapRevision,
            mapMime = mapMime,
            maneuver = state.maneuver,
            speedMps = state.speedMps,
            speedLimitMps = state.speedLimitMps,
        )
    }

    private fun itemsFor(state: LightCarAppState, previous: List<ProjectedItem>?): List<ProjectedItem> {
        if (previous != null && previous.size == state.itemIds.size) {
            var same = true
            for (index in state.itemIds.indices) {
                val item = previous[index]
                if (item.id != state.itemIds[index] ||
                    item.title != state.itemTitles.getOrElse(index) { "" } ||
                    item.subtitle != state.itemSubtitles.getOrElse(index) { "" }
                ) {
                    same = false
                    break
                }
            }
            if (same) return previous
        }
        return state.itemIds.indices.map { index ->
            ProjectedItem(
                id = state.itemIds[index],
                title = state.itemTitles.getOrElse(index) { "" },
                subtitle = state.itemSubtitles.getOrElse(index) { "" },
            )
        }
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }
}
