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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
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
import kotlinx.coroutines.launch

/** Bump when the first-run guide changes enough to show it again. */
const val CURRENT_SETUP_VERSION = 1
val SETUP_VERSION_KEY = intPreferencesKey("setup_version")

/**
 * First-run setup guide. Shown once on a fresh install, then always available
 * from the Home screen. Explains the app in plain language and checks live
 * state (installed protocol apps, session status) rather than hard-coding
 * assumptions about what is installed.
 */
class SetupScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val drive by CarSessionController.driveUi.collectAsState()
        val session by CarSessionController.state.collectAsState()
        val scope = rememberCoroutineScope()
        var step by rememberSaveable { mutableIntStateOf(0) }
        val steps = SetupStep.entries
        val current = steps[step]
        val isLast = step == steps.lastIndex

        fun markComplete() {
            scope.launch {
                lightContext.dataStore.edit { prefs ->
                    prefs[SETUP_VERSION_KEY] = CURRENT_SETUP_VERSION
                }
                goBack()
            }
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold(
                title = "SETUP",
                onBack = { goBack() },
                rightButton = LightBarButton.Text(
                    text = "SKIP",
                    onClick = { markComplete() },
                ),
                bottomBar = {
                    LightBottomBar(
                        items = listOf(
                            LightBarButton.Text(
                                text = "BACK",
                                enabled = step > 0,
                                onClick = { if (step > 0) step-- },
                            ),
                            LightBarButton.Text(
                                text = if (isLast) "FINISH" else "NEXT",
                                onClick = {
                                    if (isLast) markComplete() else step++
                                },
                            ),
                        ),
                    )
                },
            ) {
                LightText(
                    text = "STEP ${step + 1} OF ${steps.size}",
                    variant = LightTextVariant.Fine,
                    lighten = true,
                    modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp(), bottom = 0.5f.verticalGridUnitsAsDp()),
                ) {
                    LightIcon(icon = current.icon, size = 3.5f, contentDescription = null)
                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                        LightText(text = current.eyebrow.uppercase(), variant = LightTextVariant.Fine, lighten = true)
                        LightText(text = current.title, variant = LightTextVariant.Heading)
                    }
                }
                LightRule()

                when (current) {
                    SetupStep.Welcome -> WelcomeStep()
                    SetupStep.Apps -> AppsStep(drive.apps.map { it.label to it.kind.label })
                    SetupStep.Connect -> ConnectStep(
                        sessionHeadline = session.headline(),
                        sessionActive = session.isActive,
                        onOpenConnect = { navigateTo(::ConnectScreen) },
                    )
                    SetupStep.Drive -> DriveStep()
                }
            }
        }
    }
}

private enum class SetupStep(
    val icon: LightIconConfiguration,
    val eyebrow: String,
    val title: String,
) {
    Welcome(LightIcons.WIFI, "Welcome", "Drive simpler."),
    Apps(LightIcons.LIST, "Apps", "Your apps appear automatically."),
    Connect(LightIcons.WIFI, "Connect", "Plug in or go wireless."),
    Drive(LightIcons.MAP, "Drive", "Sound in the car, not the phone."),
}

@Composable
private fun WelcomeStep() {
    SetupParagraph(
        "Light Car turns your car's Android Auto screen into a calm, Light-style display for apps made for the Light Phone.",
    )
    SetupParagraph(
        "Your phone does the work and sends a simple screen and touch controls to the car. Nothing is mirrored " +
            "from your phone, so distractions stay away.",
    )
    SectionLabel("What you need")
    SetupBullet(
        LightIcons.CALL,
        "A Light Phone III and a car with Android Auto, over USB or wireless.",
    )
    SetupBullet(
        LightIcons.LIST,
        "At least one compatible app, such as Amp for music.",
    )
    SetupBullet(
        LightIcons.SPEAKER,
        "A minute to approve audio capture on your first projection.",
    )
}

@Composable
private fun AppsStep(apps: List<Pair<String, String>>) {
    SetupParagraph(
        "Light Car scans your phone for installed apps that speak the Light Car protocol. They are picked up " +
            "automatically; you never add them inside Light Car.",
    )
    SetupParagraph(
        "Install a compatible app from the Light Tool Library, such as Amp, and it appears here and on the car " +
            "screen within a few seconds. Apps that do not support the protocol stay on the phone.",
    )
    SectionLabel("On this phone right now")
    if (apps.isEmpty()) {
        SetupNote(
            "No compatible apps found yet. Install Amp or another Light Car app, then come back. " +
                "Light Car keeps looking while it is running.",
        )
    } else {
        apps.forEach { (label, kind) ->
            SetupBullet(
                if (kind == "NAVIGATION") LightIcons.MAP else if (kind == "MEDIA") LightIcons.MEDIA else LightIcons.LIST,
                "$label · $kind",
            )
        }
        SetupNote("New apps show up automatically while Light Car is running.")
    }
}

@Composable
private fun ConnectStep(sessionHeadline: String, sessionActive: Boolean, onOpenConnect: () -> Unit) {
    SetupParagraph("You can connect over a USB cable or over Wi-Fi, depending on your car.")
    SetupBullet(
        LightIcons.ARROW_DOWN,
        "USB: plug into the car's Android Auto USB port, open Connect and tap USB. Accept the accessory prompt if " +
            "one appears.",
    )
    SetupBullet(
        LightIcons.WIFI,
        "Wireless: join the head unit's Wi-Fi or wireless adapter, open Connect, pick the detected address and tap " +
            "WI-FI.",
    )
    SetupBullet(
        LightIcons.SETTINGS,
        "If the car refuses the connection, check Connect → Certificate. Some cars need a Google-signed certificate.",
    )
    SetupNote(
        if (sessionActive) "Current session: $sessionHeadline."
        else "Nothing is connected right now. You can connect from here or from the Home screen.",
    )
    LightMenuRow(
        title = "Open Connect",
        icon = LightIcons.WIFI,
        detail = "USB and wireless options",
        onClick = onOpenConnect,
    )
}

@Composable
private fun DriveStep() {
    SetupParagraph(
        "The first time you project, Android asks permission to capture audio. Allow it so media apps like Amp " +
            "play through the car speakers. While projecting, the phone's media volume is muted; it comes back " +
            "when you disconnect.",
    )
    SectionLabel("On the car screen")
    SetupBullet(LightIcons.LIST, "Pick an app from the Light Car launcher to open it.")
    SetupBullet(LightIcons.MEDIA, "Media apps have BACK, PREV, PLAY/PAUSE, NEXT and LIBRARY controls. The library " +
        "lists tracks you can tap to play.")
    SetupBullet(LightIcons.MAP, "Navigation apps show a map, search and turn controls, with pan, pinch and double-tap " +
        "on the map.")
    SectionLabel("On the phone")
    SetupBullet(LightIcons.BACK, "The top bar END button ends projection. Leaving the Drive screen also disconnects.")
    SetupBullet(LightIcons.UP, "Swipe up on the Drive screen for session details, the car-audio switch and the " +
        "connection log.")
    SetupNote("Disconnecting stops map projection and pauses media apps so sound does not jump back to the phone speaker.")
}

@Composable
private fun SetupParagraph(text: String) {
    LightText(
        text = text,
        variant = LightTextVariant.Copy,
        modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
    )
}

@Composable
private fun SetupBullet(icon: LightIconConfiguration, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 0.6f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.Top,
    ) {
        LightIcon(icon = icon, size = 1.5f, contentDescription = null)
        LightText(
            text = text,
            variant = LightTextVariant.Copy,
            modifier = Modifier
                .weight(1f)
                .padding(start = 1f.gridUnitsAsDp()),
        )
    }
}

@Composable
private fun SetupNote(text: String) {
    Spacer(modifier = Modifier.height(1f.verticalGridUnitsAsDp()))
    LightRule()
    LightText(
        text = text,
        variant = LightTextVariant.Detail,
        lighten = true,
        modifier = Modifier.padding(top = 0.75f.verticalGridUnitsAsDp()),
    )
}
