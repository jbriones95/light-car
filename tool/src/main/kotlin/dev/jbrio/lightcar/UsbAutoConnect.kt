package dev.jbrio.lightcar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.thelightphone.sdk.LightUsbAttachment
import com.thelightphone.sdk.SealedLightContext
import dev.jbrio.lightcar.car.AaTls
import dev.jbrio.lightcar.car.PhoneCertificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/**
 * Opens a just-attached USB head unit and starts a session, wherever the user
 * happens to be in the app. A head unit resets the link if nothing answers.
 */
object UsbAutoConnect {
    private val lock = Any()
    private var inFlight = false
    val busy = MutableStateFlow(false)

    suspend fun connect(lightContext: SealedLightContext): Boolean {
        synchronized(lock) {
            if (inFlight || CarSessionController.state.value.isActive) return false
            inFlight = true
            busy.value = true
        }
        try {
            val connection = withContext(Dispatchers.IO) { lightContext.usb.openAccessory() } ?: return false
            if (CarSessionController.state.value.isActive) {
                runCatching { connection.close() }
                return false
            }
            val result = CarSessionController.connectUsb(
                connection,
                PhoneCertificate.bytes(
                    lightContext.filesDir,
                    lightContext.readAsset(AaTls.KEYSTORE_ASSET),
                ),
                PhoneCertificate.password(lightContext.filesDir),
            )
            if (result.isFailure) runCatching { connection.close() }
            return result.isSuccess
        } finally {
            synchronized(lock) { inFlight = false }
            busy.value = false
        }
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
