package dev.jbrio.lightcar.apps

import com.thelightphone.sdk.car.LightCarAppInfo
import com.thelightphone.sdk.car.LightCarAppState
import com.thelightphone.sdk.car.LightCarProtocol
import dev.jbrio.lightcar.CarSessionController
import dev.jbrio.lightcar.ProjectedAppKind
import dev.jbrio.lightcar.car.CarSessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/**
 * Host test for the Light Car app protocol consumer: discovery, binding,
 * state polling and command forwarding. Production uses [LightCarApps] as the
 * host; this test drives the same registry with a fake endpoint shaped like
 * the maps tool's `LightCarAppHandler`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CarAppRegistryTest {
    private val mapsInfo = LightCarAppInfo("dev.jbrio.lightmaps", "Maps", LightCarProtocol.KIND_NAVIGATION)

    @Test
    fun `discovers maps as navigation polls guidance and forwards commands`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val connection = FakeConnection(
            mapsInfo,
            LightCarAppState(
                ready = true,
                status = "Ready offline",
                title = "MAPS",
                subtitle = "Pick a destination on your phone",
                mapImage = byteArrayOf(9, 8, 7),
                mapRevision = 3,
                mapMime = "image/jpeg",
            ),
        )
        val host = FakeHost(connection)
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()

            assertEquals(1, host.discoveries)
            assertEquals(1, connection.connects)
            val idle = CarSessionController.driveUi.value.apps.single()
            assertEquals("Maps", idle.label)
            assertEquals(ProjectedAppKind.NAVIGATION, idle.kind)
            assertEquals("", idle.icon)
            assertEquals("Ready offline", idle.statusLine)
            assertEquals("Ready offline", idle.launcherDetail)
            assertFalse(idle.playing)
            assertEquals(3, idle.mapRevision)
            assertEquals("image/jpeg", idle.mapMime)
            assertTrue(idle.mapImage!!.contentEquals(byteArrayOf(9, 8, 7)))
            // Same revision reuses the exact byte array reference, so polling
            // does not look like a UI change.
            assertTrue(idle.mapImage === CarSessionController.driveUi.value.apps.single().mapImage)

            // The next poll picks up active guidance from the app.
            connection.nextState = LightCarAppState(
                ready = true,
                status = "Navigating",
                title = "Turn right onto Market St",
                subtitle = "in 200 m to Ferry Building",
                album = "12 min - 3.5 km",
                playing = true,
                mapImage = byteArrayOf(4, 5, 6),
                mapRevision = 4,
                mapMime = "image/jpeg",
            )
            advanceTimeBy(1_600)
            runCurrent()

            val active = CarSessionController.driveUi.value.apps.single()
            assertEquals("Navigating", active.statusLine)
            assertEquals("Turn right onto Market St", active.title)
            assertEquals("STOP", active.navigationActionLabel)
            assertTrue(active.playing)
            assertTrue(active.metaLines.contains("in 200 m to Ferry Building"))
            assertTrue(active.metaLines.contains("12 min - 3.5 km"))
            assertTrue(active.launcherDetail.startsWith("Navigating"))
            assertTrue(active.launcherDetail.endsWith("Turn right onto Market St"))
            assertTrue(connection.stateRequests >= 2)
            assertEquals(4, active.mapRevision)
            assertTrue(active.mapImage!!.contentEquals(byteArrayOf(4, 5, 6)))

            // Projected map bar and search keyboard commands.
            assertTrue(CarAppRegistry.command(mapsInfo.packageName, LightCarProtocol.CMD_TOGGLE))
            assertTrue(CarAppRegistry.command(mapsInfo.packageName, LightCarProtocol.CMD_NEXT))
            assertTrue(CarAppRegistry.command(mapsInfo.packageName, LightCarProtocol.CMD_PROJECT_START))
            assertTrue(CarAppRegistry.search(mapsInfo.packageName, "Market Street"))
            assertTrue(CarAppRegistry.mapScroll(mapsInfo.packageName, 0.25f, -0.5f))
            assertTrue(CarAppRegistry.mapScale(mapsInfo.packageName, 1.25f, 0.4f, 0.6f))
            assertTrue(CarAppRegistry.mapViewport(mapsInfo.packageName, 0.1f, 0.2f, 0.9f, 0.8f))
            assertTrue(CarAppRegistry.mapLocate(mapsInfo.packageName))
            assertEquals(listOf("toggle" to -1, "next" to -1, "project_start" to -1), connection.commands)
            assertEquals(listOf("Market Street"), connection.searches)
            assertEquals(listOf(0.25f to -0.5f), connection.mapScrolls)
            assertEquals(listOf(Triple(1.25f, 0.4f, 0.6f)), connection.mapScales)
            assertEquals(listOf(listOf(0.1f, 0.2f, 0.9f, 0.8f)), connection.mapViewports)
            assertEquals(1, connection.mapLocates)
            assertFalse(CarAppRegistry.command("not.installed", LightCarProtocol.CMD_TOGGLE))
            assertFalse(CarAppRegistry.search("not.installed", "Market"))
            assertFalse(CarAppRegistry.mapScroll("not.installed", 0f, 0f))
            assertFalse(CarAppRegistry.mapLocate("not.installed"))
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
        assertTrue(CarSessionController.driveUi.value.apps.isEmpty())
    }

    @Test
    fun `a media app can request the podcast launcher icon`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val info = LightCarAppInfo("com.slowpixels.compactcast", "CompactCast", LightCarProtocol.KIND_MEDIA)
        val connection = FakeConnection(
            info,
            LightCarAppState(
                ready = true,
                status = "Playing",
                title = "Episode",
                playing = true,
                hasQueue = true,
                icon = LightCarProtocol.ICON_PODCAST,
            ),
        )
        val host = FakeHost(connection)
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()
            val app = CarSessionController.driveUi.value.apps.single()
            assertEquals(ProjectedAppKind.MEDIA, app.kind)
            assertEquals(LightCarProtocol.ICON_PODCAST, app.icon)
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `a media app can request the audiobook launcher icon`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val info = LightCarAppInfo("com.example.books", "Books", LightCarProtocol.KIND_MEDIA)
        val connection = FakeConnection(
            info,
            LightCarAppState(
                ready = true,
                status = "Playing",
                title = "Chapter One",
                playing = true,
                hasQueue = true,
                icon = LightCarProtocol.ICON_AUDIOBOOK,
            ),
        )
        val host = FakeHost(connection)
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()
            val app = CarSessionController.driveUi.value.apps.single()
            assertEquals(ProjectedAppKind.MEDIA, app.kind)
            assertEquals(LightCarProtocol.ICON_AUDIOBOOK, app.icon)
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `disconnect removes an app that disappears on rediscovery`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val connection = FakeConnection(
            mapsInfo,
            LightCarAppState(ready = true, status = "Route ready", title = "Ferry Building", playing = false),
        )
        val host = FakeHost(connection)
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()
            assertEquals(1, CarSessionController.driveUi.value.apps.size)

            host.installed.clear()
            advanceTimeBy(5_100)
            runCurrent()

            assertEquals(1, connection.disconnects)
            assertTrue(CarSessionController.driveUi.value.apps.isEmpty())
            assertFalse(CarAppRegistry.command(mapsInfo.packageName, LightCarProtocol.CMD_TOGGLE))
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `an app installed after startup is discovered and bound automatically`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val connection = FakeConnection(
            mapsInfo,
            LightCarAppState(ready = true, status = "Ready", title = "Ferry Building"),
        )
        val host = FakeHost(connection)
        host.installed.clear()
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()
            assertTrue(CarSessionController.driveUi.value.apps.isEmpty())

            // The user installs a protocol app while Light Car is already running.
            host.installed.add(connection.info)
            advanceTimeBy(5_100)
            runCurrent()

            assertEquals(1, connection.connects)
            val discovered = CarSessionController.driveUi.value.apps.single()
            assertEquals("Maps", discovered.label)
            assertEquals(ProjectedAppKind.NAVIGATION, discovered.kind)
            assertTrue(CarAppRegistry.command(mapsInfo.packageName, LightCarProtocol.CMD_TOGGLE))
            assertTrue(connection.commands.contains(LightCarProtocol.CMD_TOGGLE to -1))
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `disconnect resets projected state and tells open apps to stop`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val mapInfo = LightCarAppInfo("dev.jbrio.lightmaps", "Maps", LightCarProtocol.KIND_NAVIGATION)
        val mediaInfo = LightCarAppInfo("com.example.music", "Music", LightCarProtocol.KIND_MEDIA)
        val maps = FakeConnection(mapInfo, LightCarAppState(ready = true, status = "Navigating", playing = true))
        val media = FakeConnection(
            mediaInfo,
            LightCarAppState(ready = true, status = "Playing", title = "Song", playing = true),
        )
        val connections = listOf(maps, media)
        val host = object : CarAppHost {
            override fun discover(): List<LightCarAppInfo> = connections.map { it.info }
            override fun connect(info: LightCarAppInfo): CarAppConnection =
                connections.first { it.info.packageName == info.packageName }
        }
        var ended = 0
        val previousEnded = CarSessionController.onProjectionEnded
        CarSessionController.onProjectionEnded = { ended++ }
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()

            CarSessionController.openApp(mapInfo.packageName)
            assertTrue(maps.commands.any { it.first == LightCarProtocol.CMD_PROJECT_START })
            maps.commands.clear()

            CarSessionController.disconnect()

            assertTrue(maps.commands.contains(LightCarProtocol.CMD_PROJECT_STOP to -1))
            assertNull(CarSessionController.driveUi.value.selectedApp)
            assertEquals(CarSessionState.Stopped("Disconnected"), CarSessionController.state.value)
            assertEquals("Disconnected", CarSessionController.driveUi.value.connection)
            assertEquals(1, ended)

            CarSessionController.openApp(mediaInfo.packageName)
            media.commands.clear()
            CarSessionController.disconnect()
            assertTrue(media.commands.contains(LightCarProtocol.CMD_PAUSE to -1))
            assertEquals(2, ended)
        } finally {
            CarSessionController.onProjectionEnded = previousEnded
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `transient discovery and poll failures keep existing apps bound`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val connection = FakeConnection(
            mapsInfo,
            LightCarAppState(ready = true, status = "Ready offline", title = "MAPS"),
        )
        val host = FakeHost(connection)
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()
            assertEquals(1, CarSessionController.driveUi.value.apps.size)

            host.failDiscover = true
            connection.failRequestState = true
            advanceTimeBy(5_200)
            runCurrent()

            // A bad package-manager query or busy binder does not disconnect
            // the working app or kill the polling coroutine.
            assertEquals(1, CarSessionController.driveUi.value.apps.size)
            assertEquals(0, connection.disconnects)
            val requestsDuringFailure = connection.stateRequests

            host.failDiscover = false
            connection.failRequestState = false
            connection.nextState = LightCarAppState(ready = true, status = "Navigating", title = "Turn left", playing = true)
            advanceTimeBy(1_600)
            runCurrent()
            assertTrue(connection.stateRequests > requestsDuringFailure)
            assertEquals("Navigating", CarSessionController.driveUi.value.apps.single().statusLine)
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `navigation projection starts once the app is ready and stops when leaving`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val connection = FakeConnection(
            mapsInfo,
            LightCarAppState(ready = false, status = "Starting maps"),
        )
        val host = FakeHost(connection)
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()

            // Open while the service is still booting: no command is lost.
            CarSessionController.openApp(mapsInfo.packageName)
            runCurrent()
            assertFalse(connection.commands.any { it.first == LightCarProtocol.CMD_PROJECT_START })

            connection.nextState = LightCarAppState(ready = true, status = "Ready offline", title = "MAPS")
            advanceTimeBy(1_800)
            runCurrent()
            assertTrue(connection.commands.any { it.first == LightCarProtocol.CMD_PROJECT_START })
            assertTrue(connection.mapViewports.isNotEmpty())

            connection.commands.clear()
            CarSessionController.openApp(null)
            assertTrue(connection.commands.any { it.first == LightCarProtocol.CMD_PROJECT_STOP })
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `map frame is cleared when the app stops sending and reloads on a new revision`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val connection = FakeConnection(
            mapsInfo,
            LightCarAppState(
                ready = true,
                status = "Navigating",
                title = "Turn left",
                mapImage = byteArrayOf(1, 2, 3),
                mapRevision = 1,
                mapMime = "image/jpeg",
            ),
        )
        val host = FakeHost(connection)
        try {
            CarAppRegistry.start(host, Dispatchers.Main)
            runCurrent()
            assertTrue(CarSessionController.driveUi.value.apps.single().mapImage!!.contentEquals(byteArrayOf(1, 2, 3)))

            connection.nextState = LightCarAppState(ready = true, status = "Navigating", title = "Turn left", mapRevision = 0)
            advanceTimeBy(1_600)
            runCurrent()
            assertNull(CarSessionController.driveUi.value.apps.single().mapImage)

            // A reused revision number must not serve the old frame from cache.
            connection.nextState = LightCarAppState(
                ready = true,
                status = "Navigating",
                title = "Turn right",
                mapImage = byteArrayOf(7, 8, 9),
                mapRevision = 1,
                mapMime = "image/jpeg",
            )
            advanceTimeBy(1_600)
            runCurrent()
            val frame = CarSessionController.driveUi.value.apps.single().mapImage
            assertTrue(frame != null && frame.contentEquals(byteArrayOf(7, 8, 9)))
        } finally {
            CarAppRegistry.stop()
            Dispatchers.resetMain()
        }
    }

    private class FakeHost(private val connection: FakeConnection) : CarAppHost {
        val installed = mutableListOf(connection.info)
        var discoveries = 0
        var failDiscover = false

        override fun discover(): List<LightCarAppInfo> {
            discoveries++
            if (failDiscover) throw IllegalStateException("package manager unavailable")
            return installed.toList()
        }

        override fun connect(info: LightCarAppInfo): CarAppConnection {
            check(info.packageName == connection.info.packageName)
            return connection
        }
    }

    private class FakeConnection(
        override val info: LightCarAppInfo,
        initial: LightCarAppState,
    ) : CarAppConnection {
        var nextState: LightCarAppState = initial
        var failRequestState = false
        var connects = 0
        var disconnects = 0
        var stateRequests = 0
        val commands = mutableListOf<Pair<String, Int>>()
        val searches = mutableListOf<String>()
        val mapScrolls = mutableListOf<Pair<Float, Float>>()
        val mapScales = mutableListOf<Triple<Float, Float, Float>>()
        val mapViewports = mutableListOf<List<Float>>()
        var mapLocates = 0
        private val flow = MutableStateFlow(initial)
        override val state: StateFlow<LightCarAppState> = flow

        override fun connect() {
            connects++
        }

        override fun disconnect() {
            disconnects++
        }

        override fun requestState() {
            stateRequests++
            if (failRequestState) throw IllegalStateException("service busy")
            flow.value = nextState
        }

        override fun sendCommand(command: String, itemIndex: Int) {
            commands += command to itemIndex
        }

        override fun search(query: String) {
            searches += query
        }

        override fun mapScroll(dx: Float, dy: Float) {
            mapScrolls += dx to dy
        }

        override fun mapScale(factor: Float, focusX: Float, focusY: Float) {
            mapScales += Triple(factor, focusX, focusY)
        }

        override fun mapViewport(left: Float, top: Float, right: Float, bottom: Float) {
            mapViewports += listOf(left, top, right, bottom)
        }

        override fun mapLocate() {
            mapLocates++
        }
    }
}
