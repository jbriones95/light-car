package dev.jbrio.lightcar

import android.Manifest
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.LightProjectionAudio
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.callRemoteServiceMethod
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.rememberProjectionAudioLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.stopProjectionAudioCapture
import com.thelightphone.sdk.shared.getOrNull
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.car.lightCarApps
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import dev.jbrio.lightcar.car.CarSessionState
import dev.jbrio.lightcar.video.VideoPipeline
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DriveViewModel(audio: LightAudio) : LightViewModel<Unit>() {
    private val voice = audio.newVoice()

    val error = MutableStateFlow<String?>(null)

    fun playChime() {
        runCatching { voice.play(CarAudio.chime().toPcm16Shorts()) }
            .onFailure { error.value = it.message }
    }

    override fun onCleared() {
        voice.release()
        super.onCleared()
    }
}

class DriveScreen(private val sealed: SealedLightActivity) :
    LightScreen<Unit, DriveViewModel>(sealed) {

    override val viewModelClass: Class<DriveViewModel>
        get() = DriveViewModel::class.java

    override fun createViewModel(): DriveViewModel = DriveViewModel(DefaultLightAudio(sealed))

    override fun onScreenDestroy() {
        // Leaving the Drive screen while a session is live would leave the car
        // with a frozen frame and no controls, so end the session cleanly.
        if (CarSessionController.state.value.isActive) {
            CarSessionController.disconnect()
        }
        super.onScreenDestroy()
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val session by CarSessionController.state.collectAsState()
        val drive by CarSessionController.driveUi.collectAsState()
        val logs by CarSessionController.log.collectAsState()
        val error by viewModel.error.collectAsState()
        val projecting = session is CarSessionState.Projecting
        val permissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.ACCESS_FINE_LOCATION)
        val audioPermissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.RECORD_AUDIO)
        val projectionAudioLauncher = rememberProjectionAudioLauncher()
        val carAudioActive by LightProjectionAudio.active.collectAsState()
        val scope = rememberCoroutineScope()
        var page by rememberSaveable { mutableIntStateOf(0) }

        val ensureCarAudio: suspend () -> Unit = ensureCarAudio@{
            if (CarSessionController.state.value !is CarSessionState.Projecting) {
                return@ensureCarAudio
            }
            var granted = checkPermission(Manifest.permission.RECORD_AUDIO)
                .getOrNull()?.permissionResult == LightServiceMethod.GetPermission.Result.Granted
            if (!granted) {
                audioPermissionLauncher?.launch()
                var attempts = 0
                while (!granted && attempts < 15) {
                    delay(1_000)
                    attempts++
                    granted = checkPermission(Manifest.permission.RECORD_AUDIO)
                        .getOrNull()?.permissionResult == LightServiceMethod.GetPermission.Result.Granted
                }
            }
            // Permission or consent may have been answered after the session ended.
            if (CarSessionController.state.value !is CarSessionState.Projecting) {
                return@ensureCarAudio
            }
            if (granted) {
                projectionAudioLauncher?.launch()
            } else {
                viewModel.error.value = "Allow microphone access so Light Car can send audio to the car"
            }
        }

        LaunchedEffect(projecting) {
            if (!projecting) {
                lightContext.stopProjectionAudioCapture()
                return@LaunchedEffect
            }
            if (!LightProjectionAudio.active.value) ensureCarAudio()
        }

        LaunchedEffect(Unit) {
            dev.jbrio.lightcar.apps.CarAppRegistry.start(lightContext.lightCarApps)
        }

        // Stream the projected UI as H.264 while a video session is live.
        LaunchedEffect(projecting) {
            if (!projecting) return@LaunchedEffect
            val layout = CarSessionController.projectionLayout()
            val pipeline = VideoPipeline(
                width = layout.width,
                height = layout.height,
                layout = layout,
                stateProvider = { CarSessionController.driveUi.value },
                onFrame = { timestamp, data -> CarSessionController.offerVideoFrame(timestamp, data) },
                onCodecConfig = { config -> CarSessionController.sendVideoCodecConfig(config) },
                onError = { message -> viewModel.error.value = message },
            )
            pipeline.start()
            try {
                awaitCancellation()
            } finally {
                // Joining the pipeline thread can take a moment; keep it off
                // the main thread so disconnecting never stalls the UI.
                withContext(NonCancellable + kotlinx.coroutines.Dispatchers.Default) {
                    pipeline.stop()
                }
            }
        }

        LaunchedEffect(projecting) {
            if (projecting) {
                viewModel.playChime()
                CarSessionController.playChime()
            }
        }

        // Location: only while the Navigation card is open, then forward it on
        // the sensor channel. Leaving the card releases the LightOS lease.
        LaunchedEffect(drive.app) {
            if (drive.app != DriveApp.Navigation) return@LaunchedEffect
            var granted = checkPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                .getOrNull()?.permissionResult == LightServiceMethod.GetPermission.Result.Granted
            if (!granted) permissionLauncher?.launch()
            try {
                while (isActive) {
                    if (!granted) {
                        granted = checkPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                            .getOrNull()?.permissionResult == LightServiceMethod.GetPermission.Result.Granted
                        delay(2_000)
                        continue
                    }
                    callRemoteServiceMethod(LightServiceMethod.RequestLocationUpdates, Unit)
                    val location = callRemoteServiceMethod(LightServiceMethod.GetCurrentLocation, Unit).getOrNull()
                    val latitude = location?.latitude
                    val longitude = location?.longitude
                    if (latitude != null && longitude != null) {
                        val accuracy = location.accuracyMeters?.toInt() ?: 0
                        CarSessionController.updateLocation(
                            "%.4f, %.4f".format(latitude, longitude),
                            "Accuracy ±${accuracy} m",
                        )
                        CarSessionController.sendGps(latitude, longitude, accuracy)
                    }
                    delay(2_000)
                }
            } finally {
                withContext(NonCancellable) {
                    callRemoteServiceMethod(LightServiceMethod.ReleaseLocationUpdates, Unit)
                }
            }
        }

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                    ),
                    center = LightTopBarCenter.Text("DRIVE"),
                    rightButton = if (session is CarSessionState.Idle ||
                        session is CarSessionState.Stopped ||
                        session is CarSessionState.Failed
                    ) {
                        null
                    } else {
                        LightBarButton.Text(
                            text = "END",
                            onClick = { CarSessionController.disconnect() },
                        )
                    },
                )

                LightPager(
                    pageCount = 2,
                    page = page,
                    onPageChange = { page = it },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) { currentPage ->
                    if (currentPage == 0) {
                        val opened = drive.openedApp
                        when {
                            opened != null -> PhoneAppPage(opened, drive.showLibrary)
                            drive.apps.isNotEmpty() -> PhoneAppLauncher(drive.apps)
                            else -> Column(modifier = Modifier.fillMaxSize()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()),
                                ) {
                                    LightIcon(icon = LightIcons.LIST, size = 4f, contentDescription = null)
                                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                                        LightText(text = "NO APPS YET", variant = LightTextVariant.Heading)
                                        LightText(
                                            text = "Compatible apps are picked up automatically.",
                                            variant = LightTextVariant.Copy,
                                            lighten = true,
                                        )
                                    }
                                }
                                LightRule()
                                LightText(
                                    text = "Install a Light tool that uses the Light Car protocol — for example Amp " +
                                        "from the Light Tool Library. It appears here within a few seconds; nothing " +
                                        "needs to be added inside Light Car.",
                                    variant = LightTextVariant.Copy,
                                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                                )
                                if (session.detailText().isNotBlank()) {
                                    LightText(
                                        text = session.detailText(),
                                        variant = LightTextVariant.Detail,
                                        lighten = true,
                                        modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                                    )
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                LightMenuRow(
                                    title = "Setup guide",
                                    icon = LightIcons.LIST,
                                    detail = "How Light Car works",
                                    onClick = { navigateTo(::SetupScreen) },
                                )
                            }
                        }
                    } else {
                        Column {
                            LightText(
                                text = "SESSION",
                                variant = LightTextVariant.Subheading,
                                modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                            )
                            LightText(
                                text = session.detailText(),
                                variant = LightTextVariant.Detail,
                                lighten = true,
                            )
                            Spacer(modifier = Modifier.height(1f.verticalGridUnitsAsDp()))
                            LightRule()
                            LightMenuRow(
                                title = if (drive.mediaPlaying) "Pause chime" else "Play chime",
                                icon = if (drive.mediaPlaying) LightIcons.PAUSE else LightIcons.PLAY,
                                showArrow = false,
                                onClick = {
                                    val playing = !CarSessionController.driveUi.value.mediaPlaying
                                    CarSessionController.updateMedia("Light Car chime", playing)
                                    if (playing) {
                                        viewModel.playChime()
                                        CarSessionController.playChime()
                                    }
                                },
                            )
                            LightMenuRow(
                                title = if (carAudioActive) "Car audio on" else "Send audio to car",
                                icon = LightIcons.MEDIA,
                                detail = if (carAudioActive) {
                                    "Playing through the head unit; phone audio muted"
                                } else if (projecting) {
                                    "Allow audio capture so media plays through the car"
                                } else {
                                    "Available while projecting"
                                },
                                showArrow = false,
                                onClick = { scope.launch { ensureCarAudio() } },
                            )
                            LightMenuRow(
                                title = "Disconnect",
                                icon = LightIcons.CLOSE,
                                showArrow = false,
                                onClick = { CarSessionController.disconnect() },
                            )
                            LightMenuRow(
                                title = "Connection log",
                                icon = LightIcons.LIST,
                                onClick = { navigateTo(::LogScreen) },
                            )

                            error?.let {
                                LightText(text = it, variant = LightTextVariant.Detail, lighten = true)
                            }

                            Spacer(modifier = Modifier.height(0.5f.verticalGridUnitsAsDp()))
                            logs.takeLast(2).forEach { line ->
                                LightText(
                                    text = line.text,
                                    variant = LightTextVariant.Fine,
                                    lighten = true,
                                    monospace = true,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun ProjectedApp.icon(): LightIconConfiguration = when (kind) {
    ProjectedAppKind.MEDIA -> LightIcons.MEDIA
    ProjectedAppKind.NAVIGATION -> LightIcons.MAP
    ProjectedAppKind.OTHER -> LightIcons.LIST
}

@Composable
private fun PhoneAppLauncher(apps: List<ProjectedApp>) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()),
        ) {
            LightIcon(icon = LightIcons.LIST, size = 4f, contentDescription = null)
            Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                LightText(text = "APPS", variant = LightTextVariant.Heading)
                LightText(
                    text = "${apps.size} Light Car app" + if (apps.size == 1) "" else "s",
                    variant = LightTextVariant.Copy,
                    lighten = true,
                )
            }
        }
        LightRule()
        apps.forEach { app ->
            LightMenuRow(
                title = app.label,
                icon = app.icon(),
                detail = app.launcherDetail,
                onClick = { CarSessionController.openApp(app.packageName) },
            )
        }
    }
}

@Composable
private fun PhoneAppPage(app: ProjectedApp, showLibrary: Boolean) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (app.kind == ProjectedAppKind.MEDIA && showLibrary) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()),
            ) {
                LightIcon(icon = LightIcons.MEDIA, size = 4f, contentDescription = null)
                Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                    LightText(text = app.label.uppercase(), variant = LightTextVariant.Fine, lighten = true)
                    LightText(text = "LIBRARY", variant = LightTextVariant.Heading)
                    LightText(
                        text = "${app.items.size} track" + if (app.items.size == 1) "" else "s",
                        variant = LightTextVariant.Copy,
                        lighten = true,
                    )
                }
            }
            LightRule()
            app.items.forEachIndexed { index, item ->
                LightMenuRow(
                    title = item.title,
                    icon = if (index == app.activeItem) LightIcons.PLAY else LightIcons.MEDIA,
                    detail = item.subtitle,
                    showArrow = false,
                    onClick = {
                        CarSessionController.appCommand(
                            com.thelightphone.sdk.car.LightCarProtocol.CMD_PLAY_ITEM,
                            index,
                        )
                    },
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()),
            ) {
                LightIcon(icon = app.icon(), size = 4f, contentDescription = null)
                Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                    LightText(text = app.label.uppercase(), variant = LightTextVariant.Fine, lighten = true)
                    LightText(
                        text = app.displayTitle,
                        variant = LightTextVariant.Subheading,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (app.detailLine.isNotBlank()) {
                        LightText(
                            text = app.detailLine,
                            variant = LightTextVariant.Detail,
                            lighten = true,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    LightText(
                        text = app.statusLine,
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
                    )
                }
            }
            LightRule()
        }
        if (app.kind == ProjectedAppKind.NAVIGATION) {
            PhoneNavPreview(app, modifier = Modifier.fillMaxWidth().weight(1f))
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (app.kind == ProjectedAppKind.MEDIA) {
            val pauseIcon = app.playing || app.buffering
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1f.verticalGridUnitsAsDp()),
            ) {
                PhoneTransportButton("BACK", LightIcons.BACK) { CarSessionController.openApp(null) }
                PhoneTransportButton("PREV", LightIcons.REWIND) {
                    CarSessionController.appCommand(com.thelightphone.sdk.car.LightCarProtocol.CMD_PREVIOUS)
                }
                PhoneTransportButton(if (pauseIcon) "PAUSE" else "PLAY", if (pauseIcon) LightIcons.PAUSE else LightIcons.PLAY) {
                    CarSessionController.appCommand(com.thelightphone.sdk.car.LightCarProtocol.CMD_TOGGLE)
                }
                PhoneTransportButton("NEXT", LightIcons.FAST_FORWARD) {
                    CarSessionController.appCommand(com.thelightphone.sdk.car.LightCarProtocol.CMD_NEXT)
                }
                PhoneTransportButton(if (showLibrary) "PLAYER" else "LIBRARY", LightIcons.LIST) {
                    CarSessionController.toggleLibrary()
                }
            }
        } else if (app.kind == ProjectedAppKind.NAVIGATION) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1f.verticalGridUnitsAsDp()),
            ) {
                PhoneTransportButton("BACK", LightIcons.BACK) { CarSessionController.openApp(null) }
                PhoneTransportButton(
                    app.navigationActionLabel,
                    if (app.playing) LightIcons.PAUSE else LightIcons.PLAY,
                ) {
                    CarSessionController.appCommand(com.thelightphone.sdk.car.LightCarProtocol.CMD_TOGGLE)
                }
                PhoneTransportButton("NEXT", LightIcons.FAST_FORWARD) {
                    CarSessionController.appCommand(com.thelightphone.sdk.car.LightCarProtocol.CMD_NEXT)
                }
            }
        } else {
            LightMenuRow(
                title = "Back to apps",
                icon = LightIcons.BACK,
                showArrow = false,
                onClick = { CarSessionController.openApp(null) },
            )
        }
    }
}

@Composable
private fun PhoneNavPreview(app: ProjectedApp, modifier: Modifier = Modifier) {
    val revision = app.mapRevision
    val bytes = app.mapImage
    val bitmap = remember(revision, bytes) {
        if (bytes == null || revision == 0) null
        else runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
    }
    val colors = LightThemeTokens.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Projected map preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LightText(
                text = "Opening the projected map…",
                variant = LightTextVariant.Paragraph,
                lighten = true,
            )
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.PhoneTransportButton(
    label: String,
    icon: LightIconConfiguration,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .weight(1f)
            .lightClickable(onClick = onClick)
            .padding(vertical = 0.5f.verticalGridUnitsAsDp()),
    ) {
        LightIcon(icon = icon, size = 3f, contentDescription = label)
        LightText(
            text = label,
            variant = LightTextVariant.Fine,
            modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
        )
    }
}

/** Byte-level PCM from the chime generator to the microphone voice API. */
fun ByteArray.toPcm16Shorts(): ShortArray =
    ShortArray(size / 2) { index ->
        val low = this[index * 2].toInt() and 0xFF
        val high = this[index * 2 + 1].toInt()
        (low or (high shl 8)).toShort()
    }

