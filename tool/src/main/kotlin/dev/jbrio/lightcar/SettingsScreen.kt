package dev.jbrio.lightcar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import dev.jbrio.lightcar.car.PhoneCertificate

class SettingsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()

        AutoConnectOnUsbAttachEffect(lightContext) { navigateTo(::DriveScreen) }

        LightTheme(colors = themeColors) {
            LightScreenScaffold("SETTINGS", onBack = { goBack() }) {
                LightMenuRow(
                    title = "Setup",
                    icon = LightIcons.LIST,
                    onClick = {
                        navigateTo(::SetupScreen) { next ->
                            when (next) {
                                SetupNext.Wifi -> navigateTo(::WifiScreen)
                                SetupNext.Usb -> navigateTo(::UsbScreen)
                                SetupNext.Drive -> navigateTo(::DriveScreen)
                                null -> Unit
                            }
                        }
                    },
                )
                LightMenuRow(
                    title = "Connection log",
                    icon = LightIcons.LIST,
                    onClick = { navigateTo(::LogScreen) },
                )
                LightMenuRow(
                    title = "Certificate",
                    icon = LightIcons.SETTINGS,
                    detail = PhoneCertificate.label(lightContext.filesDir),
                    onClick = { navigateTo(::CertificateScreen) },
                )
                LightMenuRow(
                    title = "About",
                    icon = LightIcons.ELLIPSES,
                    onClick = { navigateTo(::AboutScreen) },
                )
            }
        }
    }
}
