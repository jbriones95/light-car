package dev.jbrio.lightcar.apps

import android.util.Log
import com.thelightphone.sdk.car.LightCarAppClient
import com.thelightphone.sdk.car.LightCarAppInfo
import com.thelightphone.sdk.car.LightCarAppState
import com.thelightphone.sdk.car.LightCarApps
import com.thelightphone.sdk.car.LightCarProtocol
import dev.jbrio.lightcar.CarSessionController
import dev.jbrio.lightcar.NavPage
import dev.jbrio.lightcar.ProjectedApp
import dev.jbrio.lightcar.ProjectedAppKind
import dev.jbrio.lightcar.ProjectedItem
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
    private const val POLL_MS = 500L

    /** Faster polling while the interactive navigation map page is on screen. */
    private const val FAST_MAP_POLL_MS = 140L
    private const val REDISCOVER_MS = 5_000L

    private val lock = Any()
    private val clients = LinkedHashMap<String, CarAppConnection>()
    private var host: CarAppHost? = null
    private var scope: CoroutineScope? = null
    private var jobs: List<Job> = emptyList()
    private var lastPublished: List<ProjectedApp> = emptyList()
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
                    while (isActive) {
                        runCatching { poll() }
                            .onFailure { logWarn("App poll failed: ${it.message}") }
                        delay(if (isMapPageVisible()) FAST_MAP_POLL_MS else POLL_MS)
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
            mapImages.clear()
        }
        oldJobs.forEach { it.cancel() }
        oldScope?.cancel()
        oldClients.forEach { it.disconnect() }
        CarSessionController.updateApps(emptyList())
    }

    /** Sends a command to one registered app. Returns false when it is not connected. */
    fun command(packageName: String, command: String, itemIndex: Int = -1): Boolean {
        val client = synchronized(lock) { clients[packageName] } ?: return false
        return runCatching {
            client.sendCommand(command, itemIndex)
            true
        }.getOrDefault(false)
    }

    /** Sends an address query to one registered app (projected search keyboard). */
    fun search(packageName: String, query: String): Boolean {
        val client = synchronized(lock) { clients[packageName] } ?: return false
        return runCatching {
            client.search(query)
            true
        }.getOrDefault(false)
    }

    /** Forwards a pan gesture to the projected map app. */
    fun mapScroll(packageName: String, dx: Float, dy: Float): Boolean {
        val client = synchronized(lock) { clients[packageName] } ?: return false
        return runCatching {
            client.mapScroll(dx, dy)
            true
        }.getOrDefault(false)
    }

    /** Forwards a pinch-zoom gesture to the projected map app. */
    fun mapScale(packageName: String, factor: Float, focusX: Float, focusY: Float): Boolean {
        val client = synchronized(lock) { clients[packageName] } ?: return false
        return runCatching {
            client.mapScale(factor, focusX, focusY)
            true
        }.getOrDefault(false)
    }

    /** Tells the projected map app which part of its frame is visible. */
    fun mapViewport(packageName: String, left: Float, top: Float, right: Float, bottom: Float): Boolean {
        val client = synchronized(lock) { clients[packageName] } ?: return false
        return runCatching {
            client.mapViewport(left, top, right, bottom)
            true
        }.getOrDefault(false)
    }

    /** Asks the projected map app to recenter/follow the current location. */
    fun mapLocate(packageName: String): Boolean {
        val client = synchronized(lock) { clients[packageName] } ?: return false
        return runCatching {
            client.mapLocate()
            true
        }.getOrDefault(false)
    }

    private fun isMapPageVisible(): Boolean {
        val state = CarSessionController.driveUi.value
        val opened = state.openedApp ?: return false
        return opened.kind == ProjectedAppKind.NAVIGATION && state.navPage == NavPage.Map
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
                synchronized(lock) { mapImages.remove(it.info.packageName) }
            }
        }
        if (added.isNotEmpty() || removed.isNotEmpty()) publish()
    }

    private fun poll() {
        val snapshot = synchronized(lock) { clients.values.toList() }
        snapshot.forEach { client ->
            runCatching { client.requestState() }
                .onFailure { logWarn("State request failed for ${client.info.packageName}: ${it.message}") }
        }
        publish()
    }

    private fun publish() {
        val apps = synchronized(lock) {
            clients.values.mapNotNull { client ->
                runCatching { map(client.info, client.state.value) }
                    .onFailure { logWarn("Could not read ${client.info.packageName}: ${it.message}") }
                    .getOrNull()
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

    private fun map(info: LightCarAppInfo, state: LightCarAppState): ProjectedApp {
        val kind = when (info.kind.uppercase()) {
            LightCarProtocol.KIND_MEDIA, "MUSIC", "AUDIO" -> ProjectedAppKind.MEDIA
            LightCarProtocol.KIND_NAVIGATION, "NAV" -> ProjectedAppKind.NAVIGATION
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
            items = state.itemIds.indices.map { index ->
                ProjectedItem(
                    id = state.itemIds[index],
                    title = state.itemTitles.getOrElse(index) { "" },
                    subtitle = state.itemSubtitles.getOrElse(index) { "" },
                )
            },
            activeItem = state.activeItem,
            shuffle = state.shuffle,
            mapImage = mapImage,
            mapRevision = state.mapRevision,
            mapMime = mapMime,
            speedMps = state.speedMps,
            speedLimitMps = state.speedLimitMps,
        )
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }
}
