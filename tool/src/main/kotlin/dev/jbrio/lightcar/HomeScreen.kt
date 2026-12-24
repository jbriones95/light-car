package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightProjectionAudio
import com.thelightphone.sdk.LightUsbAttachment
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.car.lightCarApps
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.apps.CarAppRegistry
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.CarSessionState
import dev.jbrio.lightcar.car.PhoneCertificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Auto-opens the setup guide once per process; the user can still leave and return later. */
private object SetupAutoOpen {
    var opened = false
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val session by CarSessionController.state.collectAsState()
        val drive by CarSessionController.driveUi.collectAsState()
        val carAudioActive by LightProjectionAudio.active.collectAsState()
        var setupComplete by remember { mutableStateOf<Boolean?>(null) }

        // Start app discovery as early as possible (also started at process
        // launch), and handle a freshly attached USB head unit immediately.
        // First-run setup opens only when there is no car attach to act on.
        LaunchedEffect(Unit) {
            CarAppRegistry.start(lightContext.lightCarApps)
            val prefs = lightContext.dataStore.data.first()
            val completed = (prefs[SETUP_VERSION_KEY] ?: 0) >= CURRENT_SETUP_VERSION
            setupComplete = completed

            if (LightUsbAttachment.consume()) {
                CarSessionController.setLogFile(java.io.File(lightContext.filesDir, "connection.log"))
                val connection = withContext(Dispatchers.IO) { lightContext.usb.openAccessory() }
                if (connection != null) {
                    val result = CarSessionController.connectUsb(
                        connection,
                        PhoneCertificate.bytes(
                            lightContext.filesDir,
                            lightContext.readAsset(AaTls.KEYSTORE_ASSET),
                        ),
                        PhoneCertificate.password(lightContext.filesDir),
                    )
                    if (result.isSuccess) {
                        navigateTo(::DriveScreen)
                        return@LaunchedEffect
                    }
                    runCatching { connection.close() }
                }
            }
            if (!completed && !SetupAutoOpen.opened) {
                SetupAutoOpen.opened = true
                navigateTo(::SetupScreen)
            }
        }

        val appsSummary = when {
            drive.apps.isEmpty() -> "No compatible apps found yet"
            else -> drive.apps.joinToString(", ") { it.label }
        }
        val audioSummary = when {
            carAudioActive -> "Sending to car · phone media muted"
            session is CarSessionState.Projecting -> "Available while projecting"
            else -> "Set up when you project"
        }
        val setupDetail = when (setupComplete) {
            null -> "Checking setup…"
            true -> "Review how Light Car works"
            false -> "Finish setting up Light Car"
        }
        val active = session.isActive
        val heroIcon = if (active) LightIcons.WIFI else LightIcons.WIFI_NO_INTERNET
        val heroDetail = if (active) {
            session.detailText().ifBlank { "Android Auto session" }
        } else {
            "Project Light Car apps on your car display"
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold("LIGHT CAR") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                ) {
                    LightIcon(icon = heroIcon, size = 4f, contentDescription = null)
                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                        LightText(text = session.headline().uppercase(), variant = LightTextVariant.Heading)
                        LightText(
                            text = heroDetail,
                            variant = LightTextVariant.Detail,
                            lighten = true,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(1f.verticalGridUnitsAsDp()))
                LightRule()
                HomeFact("Apps", appsSummary)
                HomeFact("Car audio", audioSummary)
                Spacer(modifier = Modifier.height(0.75f.verticalGridUnitsAsDp()))

                if (active) {
                    LightActionRow(
                        title = "Open drive screen",
                        detail = "Apps, controls and session status",
                        icon = LightIcons.MAP,
                    ) { navigateTo(::DriveScreen) }
                } else {
                    LightActionRow(
                        title = "Connect to your car",
                        detail = "USB cable or same Wi-Fi network",
                        icon = LightIcons.WIFI,
                    ) { navigateTo(::ConnectScreen) }
                }
                LightRule()

                SectionLabel("SETUP")
                LightMenuRow(
                    title = "Setup guide",
                    icon = LightIcons.LIST,
                    detail = setupDetail,
                ) { navigateTo(::SetupScreen) }

                SectionLabel("DRIVE")
                LightMenuRow(
                    title = "Connection",
                    icon = LightIcons.WIFI,
                    detail = if (active) session.headline() else "USB and wireless options",
                ) { navigateTo(::ConnectScreen) }
                LightMenuRow(
                    title = "Drive screen",
                    icon = LightIcons.MAP,
                    detail = "Launcher, media and navigation apps",
                ) { navigateTo(::DriveScreen) }

                SectionLabel("MORE")
                LightMenuRow(
                    title = "Connection log",
                    icon = LightIcons.LIST,
                ) { navigateTo(::LogScreen) }
                LightMenuRow(
                    title = "About Light Car",
                    icon = LightIcons.ELLIPSES,
                ) { navigateTo(::AboutScreen) }
            }
        }
    }
}

@Composable
private fun HomeFact(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 0.4f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.Top,
    ) {
        LightText(
            text = label.uppercase(),
            variant = LightTextVariant.Fine,
            lighten = true,
            modifier = Modifier.weight(0.3f),
        )
        LightText(
            text = value,
            variant = LightTextVariant.Fine,
            modifier = Modifier.weight(0.7f),
        )
    }
}
