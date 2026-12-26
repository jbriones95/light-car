package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.car.CarSessionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** USB-only accessory status and connection action. */
class UsbScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val session by CarSessionController.state.collectAsState()
        val busy by UsbAutoConnect.busy.collectAsState()
        val scope = rememberCoroutineScope()
        var attached by remember { mutableStateOf(false) }
        var label by remember { mutableStateOf<String?>(null) }
        var note by remember { mutableStateOf<String?>(null) }

        AutoConnectOnUsbAttachEffect(lightContext) { navigateTo(::DriveScreen) }

        LaunchedEffect(Unit) {
            while (isActive) {
                val accessory = lightContext.usb.attachedAccessory
                attached = accessory != null
                label = accessory?.label()
                delay(2_000)
            }
        }

        val active = session.isActive
        val noteText = note
        val failure = (session as? CarSessionState.Failed)?.reason
        val detail = when {
            busy -> "Opening USB..."
            noteText != null -> noteText
            active -> session.headline()
            failure != null -> failure
            attached -> label ?: "Accessory attached"
            else -> "Plug into your car's Android Auto port"
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold(
                title = "USB",
                onBack = { goBack() },
                bottomBar = {
                    if (active) {
                        LightBottomBar(
                            items = listOf(
                                LightBarButton.Text(
                                    text = "OPEN DRIVE",
                                    onClick = { navigateTo(::DriveScreen) },
                                ),
                            ),
                        )
                    } else {
                        LightBottomBar(
                            items = listOf(
                                LightBarButton.Text(
                                    text = "CONNECT",
                                    enabled = !busy,
                                    onClick = {
                                        note = null
                                        scope.launch {
                                            if (UsbAutoConnect.connect(lightContext)) navigateTo(::DriveScreen)
                                            else note = "No USB accessory"
                                        }
                                    },
                                ),
                            ),
                        )
                    }
                },
            ) {
                Column(
                    modifier = Modifier.padding(top = 2f.verticalGridUnitsAsDp()),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LightIcon(icon = LightIcons.USB, size = 4f, contentDescription = null)
                        Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                            LightText(
                                text = if (attached) "USB ready" else "No accessory",
                                variant = LightTextVariant.Heading,
                            )
                            LightText(
                                text = detail,
                                variant = LightTextVariant.Detail,
                                lighten = true,
                                modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
                            )
                        }
                    }
                }
            }
        }
    }
}
