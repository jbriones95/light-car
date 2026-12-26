package dev.jbrio.lightcar

import android.Manifest
import android.graphics.Bitmap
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
import androidx.compose.runtime.produceState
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
import com.thelightphone.sdk.ui.LightScrollView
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
        val audioPermissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.RECORD_AUDIO)
        val projectionAudioLauncher = rememberProjectionAudioLauncher()
        val carAudioActive by LightProjectionAudio.active.collectAsState()
        val scope = rememberCoroutineScope()
        var page by rememberSaveable { mutableIntStateOf(0) }

        AutoConnectOnUsbAttachEffect(lightContext) { }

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
                        when (drive.previewPage()) {
                            PreviewPage.App -> drive.openedApp?.let { PhoneAppPage(it, drive.showLibrary) }
                            PreviewPage.Launcher -> PhoneAppLauncher(drive.apps)
                            PreviewPage.Empty -> Column(modifier = Modifier.fillMaxSize()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()),
                                ) {
                                    LightIcon(icon = LightIcons.LIST, size = 4f, contentDescription = null)
                                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                                        LightText(text = "No apps yet", variant = LightTextVariant.Heading)
                                        LightText(
                                            text = "Install a Light Car app such as Amp or CompactCast.",
                                            variant = LightTextVariant.Copy,
                                            lighten = true,
                                        )
                                    }
                                }
                                LightRule()
                                Spacer(modifier = Modifier.weight(1f))
                                if (!session.isActive) {
                                    LightMenuRow(
                                        title = "Wi-Fi",
                                        icon = LightIcons.WIFI,
                                        onClick = { navigateTo(::WifiScreen) },
                                    )
                                    LightMenuRow(
                                        title = "USB",
                                        icon = LightIcons.USB,
                                        onClick = { navigateTo(::UsbScreen) },
                                    )
                                }
                                LightMenuRow(
                                    title = "Setup",
                                    icon = LightIcons.LIST,
                                    onClick = {
                                        navigateTo(::SetupScreen) { next ->
                                            when (next) {
                                                SetupNext.Wifi -> navigateTo(::WifiScreen)
                                                SetupNext.Usb -> navigateTo(::UsbScreen)
                                                else -> Unit
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    } else {
                        val headline = session.headline()
                        val detail = session.detailText()
                        LightScrollView(modifier = Modifier.fillMaxSize()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
                            ) {
                                LightIcon(
                                    icon = if (session.isActive) LightIcons.WIFI else LightIcons.WIFI_NO_INTERNET,
                                    size = 2.5f,
                                    contentDescription = null,
                                )
                                Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                                    LightText(text = headline, variant = LightTextVariant.Subheading)
                                    if (detail.isNotBlank() && !detail.equals(headline, ignoreCase = true)) {
                                        LightText(
                                            text = detail,
                                            variant = LightTextVariant.Detail,
                                            lighten = true,
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(0.5f.verticalGridUnitsAsDp()))
                            LightRule()

                            when (carAudioRow(carAudioActive, projecting)) {
                                CarAudioRow.Active -> LightInfoRow(
                                    title = "Car audio on",
                                    icon = LightIcons.SPEAKER_ON,
                                    detail = "Phone media muted while projecting",
                                )
                                CarAudioRow.TurnOn -> LightMenuRow(
                                    title = "Turn on car audio",
                                    icon = LightIcons.SPEAKER_ON,
                                    detail = "Allow audio capture for media apps",
                                    showArrow = false,
                                    onClick = { scope.launch { ensureCarAudio() } },
                                )
                                CarAudioRow.Off -> LightInfoRow(
                                    title = "Car audio",
                                    icon = LightIcons.SPEAKER_MUTED,
                                    detail = "Turns on when projecting",
                                )
                            }

                            if (session.isActive) {
                                LightMenuRow(
                                    title = "Test chime",
                                    icon = LightIcons.PLAY,
                                    detail = "Play a short sound in the car",
                                    showArrow = false,
                                    onClick = {
                                        if (!CarSessionController.playChime()) viewModel.playChime()
                                    },
                                )
                                LightMenuRow(
                                    title = "Disconnect",
                                    icon = LightIcons.CLOSE,
                                    showArrow = false,
                                    onClick = { CarSessionController.disconnect() },
                                )
                            } else {
                                LightMenuRow(
                                    title = "Wi-Fi",
                                    icon = LightIcons.WIFI,
                                    onClick = { navigateTo(::WifiScreen) },
                                )
                                LightMenuRow(
                                    title = "USB",
                                    icon = LightIcons.USB,
                                    onClick = { navigateTo(::UsbScreen) },
                                )
                            }
                            LightMenuRow(
                                title = "Connection log",
                                icon = LightIcons.LIST,
                                onClick = { navigateTo(::LogScreen) },
                            )

                            previewError(error, drive.videoError)?.let {
                                LightText(
                                    text = it,
                                    variant = LightTextVariant.Detail,
                                    lighten = true,
                                    modifier = Modifier.padding(top = 0.75f.verticalGridUnitsAsDp()),
                                )
                            }

                            if (logs.isNotEmpty()) {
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
}

private fun ProjectedApp.iconConfiguration(): LightIconConfiguration = when (icon.trim().lowercase()) {
    "podcast", "podcasts", "microphone", "mic" -> LightIcons.PODCASTS
    "audiobook", "audiobooks", "book", "books" -> LightIcons.AUDIOBOOK
    "music", "note" -> LightIcons.MUSIC
    "map", "maps", "navigation" -> LightIcons.MAPS
    "app", "tool", "list", "other" -> LightIcons.LIST
    else -> when (kind) {
        ProjectedAppKind.MEDIA -> LightIcons.MUSIC
        ProjectedAppKind.NAVIGATION -> LightIcons.MAPS
        ProjectedAppKind.OTHER -> LightIcons.LIST
    }
}

@Composable
private fun PhoneAppLauncher(apps: List<ProjectedApp>) {
    LightScrollView(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()),
        ) {
            LightIcon(icon = LightIcons.LIST, size = 4f, contentDescription = null)
            Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                LightText(text = "Apps", variant = LightTextVariant.Heading)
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
                icon = app.iconConfiguration(),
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
                LightIcon(icon = app.iconConfiguration(), size = 4f, contentDescription = null)
                Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                    LightText(text = "Library", variant = LightTextVariant.Heading)
                    LightText(
                        text = "${app.items.size} item" + if (app.items.size == 1) "" else "s",
                        variant = LightTextVariant.Copy,
                        lighten = true,
                    )
                }
            }
            LightRule()
            if (app.items.isEmpty()) {
                LightText(
                    text = "Nothing in the library yet.",
                    variant = LightTextVariant.Copy,
                    lighten = true,
                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                )
            } else {
                LightScrollView(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    app.items.forEachIndexed { index, item ->
                        LightMenuRow(
                            title = item.title,
                            icon = if (index == app.activeItem) LightIcons.PLAY else app.iconConfiguration(),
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
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()),
            ) {
                LightIcon(icon = app.iconConfiguration(), size = 4f, contentDescription = null)
                Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                    LightText(
                        text = app.displayTitle,
                        variant = LightTextVariant.Subheading,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    app.metaLines.forEachIndexed { index, line ->
                        LightText(
                            text = line,
                            variant = LightTextVariant.Detail,
                            lighten = true,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = (if (index == 0) 0.1f else 0.04f).verticalGridUnitsAsDp()),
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
        } else if (!(app.kind == ProjectedAppKind.MEDIA && showLibrary)) {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (app.kind == ProjectedAppKind.MEDIA) {
            PhonePreviewControls(mediaPreviewControls(app, showLibrary))
        } else if (app.kind == ProjectedAppKind.NAVIGATION) {
            PhonePreviewControls(navigationPreviewControls(app))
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
    val bitmap by produceState<Bitmap?>(initialValue = null, revision, bytes) {
        value = if (bytes == null || revision == 0) {
            null
        } else {
            withContext(Dispatchers.Default) {
                decodeMapPreview(bytes)
            }
        }
    }
    val colors = LightThemeTokens.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background),
        contentAlignment = Alignment.Center,
    ) {
        val preview = bitmap
        if (preview != null) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = "Projected map preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LightText(
                text = "Opening the projected map...",
                variant = LightTextVariant.Paragraph,
                lighten = true,
            )
        }
    }
}

private fun decodeMapPreview(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null
    var sample = 1
    while (maxOf(width, height) / sample > 720) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
}

@Composable
private fun PhonePreviewControls(controls: List<PreviewControl>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1f.verticalGridUnitsAsDp()),
    ) {
        controls.forEach { control ->
            PhoneTransportButton(control.label, control.icon.lightIcon()) {
                when (val action = control.action) {
                    PreviewControlAction.Back -> CarSessionController.openApp(null)
                    is PreviewControlAction.AppCommand -> CarSessionController.appCommand(action.command)
                    PreviewControlAction.ToggleLibrary -> CarSessionController.toggleLibrary()
                }
            }
        }
    }
}

private fun PreviewControlIcon.lightIcon(): LightIconConfiguration = when (this) {
    PreviewControlIcon.Back -> LightIcons.BACK
    PreviewControlIcon.Previous -> LightIcons.REWIND
    PreviewControlIcon.Play -> LightIcons.PLAY
    PreviewControlIcon.Pause -> LightIcons.PAUSE
    PreviewControlIcon.Next -> LightIcons.FAST_FORWARD
    PreviewControlIcon.Library -> LightIcons.LIST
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


