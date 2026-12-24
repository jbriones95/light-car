package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.InitialScreen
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

/** Auto-opens setup once per process; it stays reachable from Home. */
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

        LaunchedEffect(Unit) {
            CarAppRegistry.start(lightContext.lightCarApps)
            val prefs = lightContext.dataStore.data.first()
            val completed = (prefs[SETUP_VERSION_KEY] ?: 0) >= CURRENT_SETUP_VERSION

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

        val active = session.isActive
        val detail = when {
            active -> session.detailText().ifBlank { "Connected" }
            session is CarSessionState.Failed -> session.detailText().ifBlank { "Connection failed" }
            drive.apps.isEmpty() -> "No compatible apps yet"
            else -> drive.apps.joinToString(", ") { it.label } + " ready"
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold("LIGHT CAR") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                ) {
                    LightIcon(
                        icon = if (active) LightIcons.WIFI else LightIcons.WIFI_NO_INTERNET,
                        size = 4f,
                        contentDescription = null,
                    )
                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                        LightText(text = session.headline(), variant = LightTextVariant.Heading)
                        LightText(
                            text = detail,
                            variant = LightTextVariant.Detail,
                            lighten = true,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(1f.verticalGridUnitsAsDp()))
                LightRule()
                Spacer(modifier = Modifier.height(0.5f.verticalGridUnitsAsDp()))

                if (active) {
                    LightActionRow(
                        title = "Open drive screen",
                        detail = "Apps and controls",
                        icon = LightIcons.MAP,
                    ) { navigateTo(::DriveScreen) }
                } else {
                    LightActionRow(
                        title = "Connect to your car",
                        detail = "USB or Wi-Fi",
                        icon = LightIcons.WIFI,
                    ) { navigateTo(::ConnectScreen) }
                }
                LightRule()

                LightMenuRow(
                    title = "Setup",
                    icon = LightIcons.LIST,
                ) { navigateTo(::SetupScreen) }
                LightMenuRow(
                    title = "Connection log",
                    icon = LightIcons.LIST,
                ) { navigateTo(::LogScreen) }
                LightMenuRow(
                    title = "About",
                    icon = LightIcons.ELLIPSES,
                ) { navigateTo(::AboutScreen) }
            }
        }
    }
}
