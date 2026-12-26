package dev.jbrio.lightcar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.thelightphone.sdk.LightUsbAttachment
import com.thelightphone.sdk.SealedLightContext
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.PhoneCertificate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Opens a just-attached USB head unit and starts a session, wherever the user
 * happens to be in the app. A head unit resets the link if nothing answers.
 *
 * Opens are serialized: a new accessory is only opened after the previous
 * link's reader has exited. A link that fails before the head unit starts its
 * handshake is retried once after a short pause.
 */
object UsbAutoConnect {
    private const val RETRY_DELAY_MS = 1_000L

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val busy = MutableStateFlow(false)

    suspend fun connect(lightContext: SealedLightContext): Boolean {
        val connector = UsbConnector(
            mutex = mutex,
            isActive = { CarSessionController.state.value.isActive },
            awaitPreviousLinkReleased = { CarSessionController.awaitPreviousLinkReleased() },
            openAccessory = {
                withContext(Dispatchers.IO) { lightContext.usb.openAccessory() } ?: run {
                    CarLog.report(CarLogLevel.Warn, "USB accessory could not be opened")
                    null
                }
            },
            startSession = { connection, onRetryable ->
                CarSessionController.connectUsb(
                    connection,
                    PhoneCertificate.bytes(
                        lightContext.filesDir,
                        lightContext.readAsset(AaTls.KEYSTORE_ASSET),
                    ),
                    PhoneCertificate.password(lightContext.filesDir),
                    onRetryable,
                )
            },
            setBusy = { busy.value = it },
            retryScope = scope,
            retryDelayMs = RETRY_DELAY_MS,
        )
        return connector.connect()
    }
}

@Composable
fun AutoConnectOnUsbAttachEffect(lightContext: SealedLightContext, onConnected: () -> Unit) {
    val connectedCallback by rememberUpdatedState(onConnected)
    LaunchedEffect(Unit) {
        LightUsbAttachment.attachments.collect {
            if (!LightUsbAttachment.consume()) return@collect
            if (UsbAutoConnect.connect(lightContext)) connectedCallback()
        }
    }
}
