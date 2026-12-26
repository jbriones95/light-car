package dev.jbrio.lightcar

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTextField
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.AaTransport
import dev.jbrio.lightcar.car.HeadUnitScanner
import dev.jbrio.lightcar.car.PhoneCertificate
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val HOST_KEY = stringPreferencesKey("last_head_unit_host")
private val PORT_KEY = stringPreferencesKey("last_head_unit_port")
private const val DEFAULT_HOST = "192.168.43.1"

class WifiViewModel : com.thelightphone.sdk.LightViewModel<Unit>() {
    val host = MutableStateFlow(DEFAULT_HOST)
    val port = MutableStateFlow(AaTransport.DEFAULT_PORT.toString())
    val status = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val openDrive = MutableStateFlow(false)
    val localAddress = MutableStateFlow<String?>(null)
    val scanning = MutableStateFlow(false)
    val scanStatus = MutableStateFlow<String?>(null)
    val foundHosts = MutableStateFlow<List<String>>(emptyList())
    private var hostChosenByUser = false

    init {
        viewModelScope.launch {
            val addresses = withContext(Dispatchers.IO) { HeadUnitScanner.localIPv4Addresses() }
            localAddress.value = addresses.firstOrNull()
            if (!hostChosenByUser && host.value == DEFAULT_HOST) {
                HeadUnitScanner.suggestedHost(addresses)?.let { host.value = it }
            }
        }
    }

    fun setHost(value: String) {
        hostChosenByUser = true
        host.value = value.trim()
    }

    fun restorePreferences(savedHost: String?, savedPort: String?) {
        viewModelScope.launch {
            val local = withContext(Dispatchers.IO) {
                HeadUnitScanner.localIPv4Addresses().firstOrNull()
            }
            localAddress.value = local
            if (!hostChosenByUser) host.value = HeadUnitScanner.preferredHost(savedHost, local)
            savedPort?.let { port.value = it }
        }
    }

    fun setPort(value: String) {
        port.value = value.filter { it.isDigit() }
    }

    fun clearStatus() {
        if (!busy.value && !CarSessionController.state.value.isActive) status.value = null
    }

    fun scanNetwork() {
        if (scanning.value) return
        viewModelScope.launch {
            scanning.value = true
            scanStatus.value = "Scanning..."
            foundHosts.value = emptyList()
            val result = runCatching { withContext(Dispatchers.IO) { HeadUnitScanner.scan() } }
            scanning.value = false
            val hosts = result.getOrElse {
                scanStatus.value = "Scan failed"
                return@launch
            }
            foundHosts.value = hosts
            scanStatus.value = when {
                hosts.isEmpty() -> "No head unit found"
                hosts.size == 1 -> {
                    setHost(hosts.first())
                    "Found ${hosts.first()}"
                }
                else -> "${hosts.size} head units found"
            }
        }
    }

    fun consumeOpenDrive() {
        openDrive.value = false
    }

    fun connect(pkcs12: ByteArray, password: String, filesDir: File? = null) {
        if (busy.value || CarSessionController.state.value.isActive) return
        viewModelScope.launch {
            busy.value = true
            try {
                status.value = "Connecting..."
                val result = withContext(Dispatchers.IO) {
                    CarSessionController.connect(
                        host = host.value,
                        port = port.value.toIntOrNull() ?: AaTransport.DEFAULT_PORT,
                        pkcs12 = pkcs12,
                        password = password,
                        filesDir = filesDir,
                    )
                }
                result
                    .onSuccess {
                        status.value = "Connected"
                        openDrive.value = true
                    }
                    .onFailure { status.value = it.message ?: "Connection failed" }
            } finally {
                busy.value = false
            }
        }
    }
}

/** Wireless-only connection settings and scan. */
class WifiScreen(sealedActivity: SealedLightActivity) :
    com.thelightphone.sdk.LightScreen<Unit, WifiViewModel>(sealedActivity) {

    override val viewModelClass: Class<WifiViewModel>
        get() = WifiViewModel::class.java

    override fun createViewModel(): WifiViewModel = WifiViewModel()

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val host by viewModel.host.collectAsState()
        val port by viewModel.port.collectAsState()
        val status by viewModel.status.collectAsState()
        val busy by viewModel.busy.collectAsState()
        val openDrive by viewModel.openDrive.collectAsState()
        val localAddress by viewModel.localAddress.collectAsState()
        val scanning by viewModel.scanning.collectAsState()
        val scanStatus by viewModel.scanStatus.collectAsState()
        val foundHosts by viewModel.foundHosts.collectAsState()
        val scope = rememberCoroutineScope()

        AutoConnectOnUsbAttachEffect(lightContext) { navigateTo(::DriveScreen) }

        LaunchedEffect(Unit) {
            viewModel.clearStatus()
            val prefs = lightContext.dataStore.data.first()
            viewModel.restorePreferences(prefs[HOST_KEY], prefs[PORT_KEY])
        }

        LaunchedEffect(openDrive) {
            if (openDrive) {
                viewModel.consumeOpenDrive()
                navigateTo(::DriveScreen)
            }
        }

        fun connect() {
            scope.launch {
                lightContext.dataStore.edit { prefs ->
                    prefs[HOST_KEY] = host
                    prefs[PORT_KEY] = port
                }
            }
            viewModel.connect(
                PhoneCertificate.bytes(
                    lightContext.filesDir,
                    lightContext.readAsset(AaTls.KEYSTORE_ASSET),
                ),
                PhoneCertificate.password(lightContext.filesDir),
                lightContext.filesDir,
            )
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold(
                title = "WI-FI",
                onBack = { goBack() },
                bottomBar = {
                    LightBottomBar(
                        items = listOf(
                            LightBarButton.Text(
                                text = "CONNECT",
                                enabled = !busy,
                                onClick = { connect() },
                            ),
                        ),
                    )
                },
            ) {
                status?.let {
                    LightText(
                        text = it,
                        variant = LightTextVariant.Copy,
                        modifier = Modifier.padding(top = 0.75f.verticalGridUnitsAsDp()),
                    )
                }

                LightTextField(
                    label = "HEAD UNIT ADDRESS",
                    value = host,
                    placeholder = "192.168.43.1",
                    onClick = {
                        editText(title = "Head unit address", text = host, singleLine = true) { result ->
                            if (result is LightTextEditResult.Submitted) viewModel.setHost(result.text)
                        }
                    },
                )
                Spacer(modifier = Modifier.height(0.75f.verticalGridUnitsAsDp()))
                LightTextField(
                    label = "PORT",
                    value = port,
                    placeholder = AaTransport.DEFAULT_PORT.toString(),
                    onClick = {
                        editText(title = "Port", text = port, singleLine = true) { result ->
                            if (result is LightTextEditResult.Submitted) viewModel.setPort(result.text)
                        }
                    },
                )
                localAddress?.let {
                    LightText(
                        text = "This phone: $it",
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                    )
                }
                LightText(
                    text = "The first connection to a head unit saves the certificate it presents; " +
                        "later connections to the same address must present the same certificate. " +
                        "Clear saved head units under Settings > Certificate.",
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                )
                LightMenuRow(
                    title = if (scanning) "Scanning..." else "Find head unit",
                    icon = LightIcons.SEARCH,
                    showArrow = false,
                    onClick = { viewModel.scanNetwork() },
                )
                scanStatus?.let {
                    LightText(
                        text = it,
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
                    )
                }
                foundHosts.forEach { found ->
                    LightMenuRow(
                        title = found,
                        icon = LightIcons.WIFI,
                        showArrow = false,
                        onClick = { viewModel.setHost(found) },
                    )
                }
            }
        }
    }
}
