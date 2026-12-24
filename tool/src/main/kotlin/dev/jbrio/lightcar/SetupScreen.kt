package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.thelightphone.sdk.LightProjectionAudio
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.car.CarSessionState
import kotlinx.coroutines.launch

/** Bump to show the setup screen again after changing its content. */
const val CURRENT_SETUP_VERSION = 2
val SETUP_VERSION_KEY = intPreferencesKey("setup_version")

enum class SetupNext { Wifi, Usb, Drive }

/**
 * Short first-run screen. Shows live status for apps, connection and car audio
 * with a single Done action. Also reachable later from Settings.
 */
class SetupScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<SetupNext>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val drive by CarSessionController.driveUi.collectAsState()
        val session by CarSessionController.state.collectAsState()
        val carAudioActive by LightProjectionAudio.active.collectAsState()
        val usbBusy by UsbAutoConnect.busy.collectAsState()
        val scope = rememberCoroutineScope()

        fun finish(next: SetupNext?) {
            scope.launch {
                lightContext.dataStore.edit { prefs ->
                    prefs[SETUP_VERSION_KEY] = CURRENT_SETUP_VERSION
                }
                goBack(next)
            }
        }

        AutoConnectOnUsbAttachEffect(lightContext) { finish(SetupNext.Drive) }

        val appsDetail = when {
            drive.apps.isEmpty() -> "Install Amp or another compatible app"
            else -> drive.apps.joinToString(", ") { it.label }
        }
        val connectionDetail = when {
            session.isActive -> session.headline()
            session is CarSessionState.Failed -> "Connection failed"
            usbBusy -> "Opening USB..."
            else -> "USB or Wi-Fi"
        }
        val audioDetail = when {
            carAudioActive -> "On"
            session is CarSessionState.Projecting -> "Available"
            else -> "Turns on when you project"
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold(
                title = "SETUP",
                onBack = { finish(null) },
                bottomBar = {
                    LightBottomBar(
                        items = if (session.isActive) {
                            listOf(
                                LightBarButton.Text(
                                    text = "OPEN DRIVE",
                                    onClick = { finish(SetupNext.Drive) },
                                ),
                            )
                        } else {
                            listOf(
                                LightBarButton.Text(
                                    text = "WI-FI",
                                    onClick = { finish(SetupNext.Wifi) },
                                ),
                                LightBarButton.Text(
                                    text = "USB",
                                    onClick = { finish(SetupNext.Usb) },
                                ),
                            )
                        },
                    )
                },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 1.5f.verticalGridUnitsAsDp()),
                ) {
                    LightIcon(icon = LightIcons.WIFI, size = 4f, contentDescription = null)
                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                        LightText(text = "Light Car", variant = LightTextVariant.Heading)
                        LightText(
                            text = "Android Auto for the Light Phone III.",
                            variant = LightTextVariant.Detail,
                            lighten = true,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(1.5f.verticalGridUnitsAsDp()))
                LightRule()

                SetupRow(LightIcons.LIST, "Apps", appsDetail)
                SetupRow(LightIcons.WIFI, "Connection", connectionDetail)
                SetupRow(LightIcons.SPEAKER, "Audio", audioDetail)
            }
        }
    }
}

@Composable
private fun SetupRow(icon: LightIconConfiguration, title: String, detail: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LightIcon(icon = icon, size = 2f, contentDescription = null)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 1f.gridUnitsAsDp()),
        ) {
            LightText(text = title, variant = LightTextVariant.Copy)
            LightText(
                text = detail,
                variant = LightTextVariant.Detail,
                lighten = true,
                modifier = Modifier.padding(top = 0.15f.verticalGridUnitsAsDp()),
            )
        }
    }
}
