package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
                            text = "A calmer Android Auto screen for Light Phone",
                            variant = LightTextVariant.Detail,
                            lighten = true,
                        )
                    }
                }

                AboutSection(
                    title = "What it does",
                    lines = listOf(
                        "Projects a simple launcher and app pages to your car's Android Auto display.",
                        "Your phone runs the apps; the car shows the screen and sends touches back over USB or Wi-Fi.",
                    ),
                )
                AboutSection(
                    title = "Apps",
                    lines = listOf(
                        "Light Car automatically discovers installed tools that implement the Light Car app protocol.",
                        "Nothing is bundled inside Light Car. Install compatible apps such as Amp from the Light Tool Library.",
                    ),
                )
                AboutSection(
                    title = "Link",
                    lines = listOf(
                        "USB accessory or Wi-Fi TCP 5277 · TLS · H.264 video · PCM audio.",
                        "Car audio uses Android playback capture and is muted on the phone while projecting.",
                    ),
                )
                AboutSection(
                    title = "Limits",
                    lines = listOf(
                        "Shows Light Car's own screen; other phone apps are not mirrored.",
                        "Bluetooth is not exposed by the SDK; some cars may need an imported certificate.",
                    ),
                )
                AboutSection(
                    title = "Credits and licenses",
                    lines = listOf(
                        "Built on the Light SDK (MIT). Light Car is GPL-3.0.",
                        "Protocol references: AASDK, OpenAuto, AARE, WirelessAndroidAutoDongle.",
                        "Not affiliated with Google or Light.",
                    ),
                )
            }
        }
    }
}

@Composable
private fun AboutSection(title: String, lines: List<String>) {
    Column(modifier = Modifier.padding(vertical = 1f.verticalGridUnitsAsDp())) {
        LightText(text = title.uppercase(), variant = LightTextVariant.Subheading)
        lines.forEach { line ->
            LightText(
                text = line,
                variant = LightTextVariant.Copy,
                lighten = true,
                modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
            )
        }
    }
}
