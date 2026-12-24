package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp

class AboutViewModel : LightViewModel<Unit>()

class AboutScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, AboutViewModel>(sealedActivity) {

    override val viewModelClass: Class<AboutViewModel>
        get() = AboutViewModel::class.java

    override fun createViewModel(): AboutViewModel = AboutViewModel()

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        AutoConnectOnUsbAttachEffect(lightContext) { navigateTo(::DriveScreen) }
        LightTheme(colors = themeColors) {
            LightScreenScaffold("ABOUT", onBack = { goBack() }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                ) {
                    LightIcon(icon = LightIcons.ELLIPSES, size = 3.5f, contentDescription = null)
                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                        LightText(text = "Light Car", variant = LightTextVariant.Heading)
                        LightText(
                            text = "Android Auto for the Light Phone III.",
                            variant = LightTextVariant.Detail,
                            lighten = true,
                        )
                    }
                }

                AboutRow("Apps", "Shows installed Light tools that support the Light Car app protocol.")
                AboutRow("Audio", "Media plays through the car. The phone stays muted while projecting.")
                AboutRow("Screen", "Light Car draws its own screen. Other phone apps are not mirrored.")
                AboutRow("Link", "USB or Wi-Fi (TCP 5277), with TLS, H.264 video and PCM audio.")
                AboutRow(
                    "License",
                    "Light SDK is MIT licensed. Light Car is GPL-3.0.\n" +
                        "Protocol references: AASDK, OpenAuto, AARE, WirelessAndroidAutoDongle.\n" +
                        "Not affiliated with Google or Light.",
                )
            }
        }
    }
}

@Composable
private fun AboutRow(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 1.25f.verticalGridUnitsAsDp()),
    ) {
        LightText(text = title, variant = LightTextVariant.Copy)
        LightText(
            text = body,
            variant = LightTextVariant.Detail,
            lighten = true,
            modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
        )
    }
}
