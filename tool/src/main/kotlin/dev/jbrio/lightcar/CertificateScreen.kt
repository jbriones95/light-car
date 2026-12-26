package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.CertificateDownload
import dev.jbrio.lightcar.car.HeadUnitPinStore
import dev.jbrio.lightcar.car.PhoneCertificate
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows the certificate the phone presents to the car and lets the user drop
 * an imported one. Most factory head units validate it, so this is the first
 * place to look when a car refuses the connection.
 */
class CertificateScreen(sealedActivity: SealedLightActivity) :
    SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        var refresh by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        var downloading by remember { mutableStateOf(false) }
        var downloadStatus by remember { mutableStateOf<String?>(null) }

        val filesDir = lightContext.filesDir
        val imported = remember(refresh) { PhoneCertificate.isImported(filesDir) }
        val password = remember(refresh) { PhoneCertificate.password(filesDir) }
        val pkcs12 = remember(refresh) {
            PhoneCertificate.bytes(filesDir, lightContext.readAsset(AaTls.KEYSTORE_ASSET))
        }
        val info = remember(refresh) { PhoneCertificate.describe(pkcs12, password) }
        val pinFile = remember { File(filesDir, HeadUnitPinStore.FILE_NAME) }
        val pinCount = remember(refresh) { HeadUnitPinStore(pinFile).count() }

        AutoConnectOnUsbAttachEffect(lightContext) { navigateTo(::DriveScreen) }

        LightTheme(colors = themeColors) {
            LightScreenScaffold("CERTIFICATE", onBack = { goBack() }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                ) {
                    LightIcon(icon = LightIcons.SETTINGS, size = 3f, contentDescription = null)
                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                        LightText(
                            text = if (imported) "Imported certificate" else "Built-in certificate",
                            variant = LightTextVariant.Heading,
                        )
                        LightText(
                            text = if (imported) "Used for connecting" else "Used if your car accepts it",
                            variant = LightTextVariant.Detail,
                            lighten = true,
                        )
                    }
                }

                if (info != null) {
                    CertificateField("Subject", info.subject)
                    CertificateField("Issuer", info.issuer)
                    CertificateField("Expires", info.expiresAt)
                    CertificateField("SHA-256", info.fingerprint)
                } else {
                    LightText(
                        text = "Could not read the certificate (wrong password?)",
                        variant = LightTextVariant.Copy,
                        modifier = Modifier.padding(top = 2f.verticalGridUnitsAsDp()),
                    )
                }

                LightRule(modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()))

                if (!imported) {
                    LightText(
                        text = "If your car refuses the connection, it may require a certificate issued by Google.",
                        variant = LightTextVariant.Detail,
                        lighten = true,
                    )
                }
                LightMenuRow(
                    title = if (downloading) "Downloading..." else "Download certificate",
                    icon = LightIcons.DOWNLOAD_ARROW,
                    showArrow = false,
                    onClick = {
                        if (downloading) return@LightMenuRow
                        scope.launch {
                            downloading = true
                            downloadStatus = null
                            val result = withContext(Dispatchers.IO) {
                                runCatching { CertificateDownload.fetch() }
                            }
                            result.onSuccess { downloaded ->
                                File(filesDir, PhoneCertificate.FILE_NAME)
                                    .writeBytes(downloaded.pkcs12)
                                File(filesDir, PhoneCertificate.PASSWORD_FILE)
                                    .writeText(downloaded.password)
                                downloadStatus = "Downloaded ${downloaded.version}"
                                refresh++
                            }.onFailure {
                                downloadStatus = it.message ?: "Download failed"
                            }
                            downloading = false
                        }
                    },
                )
                downloadStatus?.let {
                    LightText(text = it, variant = LightTextVariant.Detail, lighten = true)
                }
                LightText(
                    text = "Fetched from github.com/iscle/android-auto-certificates after checking Google's CA. " +
                        "Using Google's certificate may violate its terms; use it only with your own car.",
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                )

                if (imported) {
                    LightMenuRow(
                        title = "Remove imported certificate",
                        icon = LightIcons.TRASH,
                        showArrow = false,
                        onClick = {
                            File(filesDir, PhoneCertificate.FILE_NAME).delete()
                            File(filesDir, PhoneCertificate.PASSWORD_FILE).delete()
                            downloadStatus = null
                            refresh++
                        },
                    )
                }

                if (pinCount > 0) {
                    LightRule(modifier = Modifier.padding(vertical = 1.5f.verticalGridUnitsAsDp()))
                    LightMenuRow(
                        title = "Forget saved Wi-Fi head units",
                        icon = LightIcons.TRASH,
                        detail = "$pinCount pinned; reconnect to verify the certificate again",
                        showArrow = false,
                        onClick = {
                            HeadUnitPinStore(pinFile).forgetAll()
                            downloadStatus = "Forgot saved Wi-Fi head units"
                            refresh++
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CertificateField(label: String, value: String) {
    Column(modifier = Modifier.padding(top = 1.5f.verticalGridUnitsAsDp())) {
        LightText(text = label.uppercase(), variant = LightTextVariant.Detail, lighten = true)
        LightText(text = value, variant = LightTextVariant.Fine, monospace = true)
    }
}
