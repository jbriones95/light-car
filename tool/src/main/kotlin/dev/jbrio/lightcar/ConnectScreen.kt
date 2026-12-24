package dev.jbrio.lightcar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightUsb
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.openBluetoothSettings
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightTextField
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.AaTransport
import dev.jbrio.lightcar.car.HeadUnitScanner
import dev.jbrio.lightcar.car.PhoneCertificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val HOST_KEY = stringPreferencesKey("last_head_unit_host")
private val PORT_KEY = stringPreferencesKey("last_head_unit_port")

/** Only a starting point: replaced by the current subnet's gateway when known. */
private const val DEFAULT_HOST = "192.168.43.1"

class ConnectViewModel : LightViewModel<Unit>() {
    val host = MutableStateFlow(DEFAULT_HOST)
    val port = MutableStateFlow(AaTransport.DEFAULT_PORT.toString())
    val status = MutableStateFlow<String?>(null)
    /** Whether a car session is currently active (for enabling new attempts). */
    val sessionActive = MutableStateFlow(CarSessionController.state.value.isActive)
    /** One-shot flag telling the screen to open the Drive page. */
    val openDrive = MutableStateFlow(false)
    val localAddress = MutableStateFlow<String?>(null)
    val scanning = MutableStateFlow(false)
    val scanStatus = MutableStateFlow<String?>(null)
    val foundHosts = MutableStateFlow<List<String>>(emptyList())
    val usbAttached = MutableStateFlow(false)
    val usbLabel = MutableStateFlow<String?>(null)
    private var hostChosenByUser = false

    init {
        viewModelScope.launch {
            CarSessionController.state.collect { sessionActive.value = it.isActive }
        }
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

    /**
     * Restores the last host only if it still belongs to the phone's current
     * subnet; otherwise uses the current network's gateway.
     */
    fun restorePreferences(savedHost: String?, savedPort: String?) {
        viewModelScope.launch {
            val local = withContext(Dispatchers.IO) {
                HeadUnitScanner.localIPv4Addresses().firstOrNull()
            }
            localAddress.value = local
            if (!hostChosenByUser) {
                host.value = HeadUnitScanner.preferredHost(savedHost, local)
            }
            savedPort?.let { port.value = it }
        }
    }

    fun setPort(value: String) {
        port.value = value.filter { it.isDigit() }
    }

    fun scanNetwork() {
        if (scanning.value) return
        viewModelScope.launch {
            scanning.value = true
            scanStatus.value = "Scanning the network..."
            foundHosts.value = emptyList()
            val hosts = withContext(Dispatchers.IO) { HeadUnitScanner.scan() }
            foundHosts.value = hosts
            scanStatus.value = when {
                hosts.isEmpty() -> "No head unit found"
                hosts.size == 1 -> {
                    setHost(hosts.first())
                    null
                }
                else -> null
            }
            scanning.value = false
        }
    }

    fun consumeOpenDrive() {
        openDrive.value = false
    }

    fun connect(pkcs12: ByteArray, password: String) {
        if (CarSessionController.state.value.isActive) return
        viewModelScope.launch {
            status.value = "Connecting..."
            val result = withContext(Dispatchers.IO) {
                CarSessionController.connect(
                    host = host.value,
                    port = port.value.toIntOrNull() ?: AaTransport.DEFAULT_PORT,
                    pkcs12 = pkcs12,
                    password = password,
                )
            }
            result
                .onSuccess {
                    status.value = "Connected"
                    openDrive.value = true
                }
                .onFailure { status.value = it.message ?: "Connection failed" }
        }
    }

    fun refreshUsb(usb: LightUsb) {
        val accessory = usb.attachedAccessory
        usbAttached.value = accessory != null
        usbLabel.value = accessory?.label()
    }

    fun connectUsb(usb: LightUsb, pkcs12: ByteArray, password: String) {
        if (CarSessionController.state.value.isActive) return
        viewModelScope.launch {
            status.value = "Opening USB..."
            val connection = withContext(Dispatchers.IO) { usb.openAccessory() }
            if (connection == null) {
                status.value = "No USB accessory"
                return@launch
            }
            if (CarSessionController.state.value.isActive) {
                runCatching { connection.close() }
                return@launch
            }
            CarSessionController.connectUsb(connection, pkcs12, password)
                .onSuccess {
                    status.value = "Connected"
                    openDrive.value = true
                }
                .onFailure {
                    connection.close()
                    status.value = it.message ?: "USB connection failed"
                }
        }
    }
}

class ConnectScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, ConnectViewModel>(sealedActivity) {

    override val viewModelClass: Class<ConnectViewModel>
        get() = ConnectViewModel::class.java

    override fun createViewModel(): ConnectViewModel = ConnectViewModel()

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val host by viewModel.host.collectAsState()
        val port by viewModel.port.collectAsState()
        val status by viewModel.status.collectAsState()
        val openDrive by viewModel.openDrive.collectAsState()
        val localAddress by viewModel.localAddress.collectAsState()
        val scanning by viewModel.scanning.collectAsState()
        val scanStatus by viewModel.scanStatus.collectAsState()
        val foundHosts by viewModel.foundHosts.collectAsState()
        val usbAttached by viewModel.usbAttached.collectAsState()
        val usbLabel by viewModel.usbLabel.collectAsState()
        val scope = rememberCoroutineScope()

        LaunchedEffect(Unit) {
            CarSessionController.setLogFile(java.io.File(lightContext.filesDir, "connection.log"))
            val prefs = lightContext.dataStore.data.first()
            viewModel.restorePreferences(prefs[HOST_KEY], prefs[PORT_KEY])
        }

        LaunchedEffect(Unit) {
            while (isActive) {
                viewModel.refreshUsb(lightContext.usb)
                delay(2_000)
            }
        }

        LaunchedEffect(openDrive) {
            if (openDrive) {
                viewModel.consumeOpenDrive()
                navigateTo(::DriveScreen)
            }
        }

        LightTheme(colors = themeColors) {
            LightScreenScaffold(
                title = "CONNECT",
                onBack = { goBack() },
                bottomBar = {
                    LightBottomBar(
                        items = listOf(
                            LightBarButton.Text(
                                text = "USB",
                                onClick = { viewModel.connectUsb(lightContext.usb, certificateBytes(), certificatePassword()) },
                            ),
                            LightBarButton.Text(
                                text = "WI-FI",
                                onClick = {
                                    scope.launch {
                                        lightContext.dataStore.edit { prefs ->
                                            prefs[HOST_KEY] = host
                                            prefs[PORT_KEY] = port
                                        }
                                    }
                                    viewModel.connect(certificateBytes(), certificatePassword())
                                },
                            ),
                        ),
                    )
                },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                ) {
                    LightIcon(icon = LightIcons.WIFI, size = 3.5f, contentDescription = null)
                    Column(modifier = Modifier.padding(start = 1f.gridUnitsAsDp())) {
                        LightText(text = "Connect to your car", variant = LightTextVariant.Heading)
                        LightText(
                            text = "Use a USB cable or the same Wi-Fi network.",
                            variant = LightTextVariant.Detail,
                            lighten = true,
                        )
                    }
                }

                status?.let {
                    LightText(
                        text = it,
                        variant = LightTextVariant.Copy,
                        modifier = Modifier.padding(top = 1f.verticalGridUnitsAsDp()),
                    )
                }

                SectionLabel("USB")
                LightText(
                    text = "Plug into the car's Android Auto USB port, then tap USB.",
                    variant = LightTextVariant.Copy,
                    lighten = true,
                )
                LightMenuRow(
                    title = if (usbAttached) "Connect via USB" else "USB",
                    icon = LightIcons.ARROW_DOWN,
                    detail = usbLabel ?: "No accessory detected yet",
                    showArrow = false,
                    onClick = { viewModel.connectUsb(lightContext.usb, certificateBytes(), certificatePassword()) },
                )

                SectionLabel("WIRELESS")
                LightText(
                    text = "Join the head unit's Wi-Fi (or wireless adapter), then enter or find its address.",
                    variant = LightTextVariant.Copy,
                    lighten = true,
                )
                Spacer(modifier = Modifier.height(1f.verticalGridUnitsAsDp()))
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
                LightMenuRow(
                    title = if (scanning) "Scanning..." else "Find head unit",
                    icon = LightIcons.SEARCH,
                    detail = "Search this network for a head unit",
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
                        detail = "Tap to use this address",
                        showArrow = false,
                        onClick = { viewModel.setHost(found) },
                    )
                }

                Spacer(modifier = Modifier.height(1f.verticalGridUnitsAsDp()))
                LightRule()
                SectionLabel("TROUBLESHOOTING")
                LightMenuRow(
                    title = "Certificate",
                    icon = LightIcons.SETTINGS,
                    detail = PhoneCertificate.label(lightContext.filesDir),
                    onClick = { navigateTo(::CertificateScreen) },
                )
                LightMenuRow(
                    title = "Bluetooth settings",
                    icon = LightIcons.BLUETOOTH,
                    detail = "Optional — calls and phone audio",
                    showArrow = false,
                    onClick = { scope.launch { openBluetoothSettings() } },
                )
            }
        }
    }

    private fun certificateBytes(): ByteArray =
        PhoneCertificate.bytes(
            lightContext.filesDir,
            lightContext.readAsset(AaTls.KEYSTORE_ASSET),
        )

    private fun certificatePassword(): String = PhoneCertificate.password(lightContext.filesDir)
}


