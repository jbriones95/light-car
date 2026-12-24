package dev.jbrio.lightcar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.car.lightCarApps
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.apps.CarAppRegistry
import kotlinx.coroutines.flow.first

/** Auto-opens setup once per process; it stays reachable from Settings. */
private object SetupAutoOpen {
    var opened = false
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val session by CarSessionController.state.collectAsState()

        fun openSetup() {
            navigateTo(::SetupScreen) { next ->
                when (next) {
                    SetupNext.Wifi -> navigateTo(::WifiScreen)
                    SetupNext.Usb -> navigateTo(::UsbScreen)
                    SetupNext.Drive -> navigateTo(::DriveScreen)
                }
            }
        }

        AutoConnectOnUsbAttachEffect(lightContext) { navigateTo(::DriveScreen) }

        LaunchedEffect(Unit) {
            CarAppRegistry.start(lightContext.lightCarApps)
            val prefs = lightContext.dataStore.data.first()
            val completed = (prefs[SETUP_VERSION_KEY] ?: 0) >= CURRENT_SETUP_VERSION
            if (!completed && !SetupAutoOpen.opened && !UsbAutoConnect.busy.value &&
                !CarSessionController.state.value.isActive
            ) {
                SetupAutoOpen.opened = true
                openSetup()
            }
        }

        val active = session.isActive

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(center = LightTopBarCenter.Text("LIGHT CAR"))

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 2f.gridUnitsAsDp()),
                    contentAlignment = Alignment.Center,
                ) {
                    val statusModifier = if (active) {
                        Modifier
                            .fillMaxWidth()
                            .lightClickable { navigateTo(::DriveScreen) }
                    } else {
                        Modifier.fillMaxWidth()
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = statusModifier,
                    ) {
                        LightIcon(
                            icon = if (active) LightIcons.WIFI else LightIcons.WIFI_NO_INTERNET,
                            size = 6f,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.height(1.25f.verticalGridUnitsAsDp()))
                        LightText(
                            text = if (active) "Connected" else "Disconnected",
                            variant = LightTextVariant.Heading,
                        )
                    }
                }

                LightBottomBar(
                    items = listOf(
                        LightBarButton.LightIcon(
                            icon = LightIcons.WIFI,
                            contentDescription = "Wi-Fi",
                            onClick = { navigateTo(::WifiScreen) },
                        ),
                        LightBarButton.LightIcon(
                            icon = LightIcons.USB,
                            contentDescription = "USB",
                            onClick = { navigateTo(::UsbScreen) },
                        ),
                        LightBarButton.LightIcon(
                            icon = LightIcons.SETTINGS,
                            contentDescription = "Settings",
                            onClick = { navigateTo(::SettingsScreen) },
                        ),
                    ),
                )
            }
        }
    }
}
