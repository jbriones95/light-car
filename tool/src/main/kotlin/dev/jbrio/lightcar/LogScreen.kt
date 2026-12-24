package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.car.CarLogLevel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full connection log: every AA message summary, TLS detail and error.
 *
 * The log is persisted to `files/connection.log` as it is produced, so a car
 * refusal can still be inspected after the tool process restarts.
 */
class LogScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val liveLogs by CarSessionController.log.collectAsState()
        var persisted by remember { mutableStateOf<List<String>>(emptyList()) }
        val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

        AutoConnectOnUsbAttachEffect(lightContext) { navigateTo(::DriveScreen) }

        LaunchedEffect(Unit) {
            CarSessionController.setLogFile(File(lightContext.filesDir, "connection.log"))
            persisted = CarSessionController.persistedLog().takeLast(MAX_LOG_LINES)
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold("CONNECTION LOG", onBack = { goBack() }) {
                if (liveLogs.isEmpty() && persisted.isEmpty()) {
                    LightText(
                        text = "No connection attempts yet.",
                        variant = LightTextVariant.Copy,
                        lighten = true,
                    )
                } else {
                    LightMenuRow(
                        title = "Clear log",
                        showArrow = false,
                        onClick = {
                            CarSessionController.clearPersistedLog()
                            persisted = emptyList()
                        },
                    )
                    Spacer(modifier = Modifier.height(1f.verticalGridUnitsAsDp()))
                    if (liveLogs.isNotEmpty()) {
                        liveLogs.takeLast(MAX_LOG_LINES).forEach { line ->
                            LightText(
                                text = "${timeFormat.format(Date(line.timeMs))} ${line.level} ${line.text}",
                                variant = LightTextVariant.Fine,
                                lighten = line.level == CarLogLevel.Info,
                                monospace = true,
                                modifier = Modifier.padding(bottom = 0.1f.verticalGridUnitsAsDp()),
                            )
                        }
                    } else {
                        persisted.forEach { line ->
                            LightText(
                                text = line,
                                variant = LightTextVariant.Fine,
                                lighten = true,
                                monospace = true,
                                modifier = Modifier.padding(bottom = 0.1f.verticalGridUnitsAsDp()),
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_LOG_LINES = 120
