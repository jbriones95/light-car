package dev.jbrio.lightcar

import android.util.Log
import com.thelightphone.sdk.EntryPoint
import com.thelightphone.sdk.LightCallAudio
import com.thelightphone.sdk.LightEntryPoint
import com.thelightphone.sdk.LightProjectionAudio
import com.thelightphone.sdk.LightSdkApplication
import com.thelightphone.sdk.SealedLightContext
import com.thelightphone.sdk.car.lightCarApps
import com.thelightphone.sdk.stopProjectionAudioCapture
import com.thelightphone.sdk.shared.LightServerData
import dev.jbrio.lightcar.apps.CarAppRegistry
import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.CarSessionState
import kotlinx.coroutines.flow.StateFlow

@EntryPoint
object ToolEntryPoint : LightEntryPoint {
    init {
        // Captured phone media audio goes straight into the AA media channel.
        LightProjectionAudio.listener = LightProjectionAudio.PcmListener { buffer, length ->
            CarSessionController.onCapturedPcm(buffer, length)
        }
        // Never start (or keep) playback capture once projection has ended.
        LightProjectionAudio.captureGuard = {
            CarSessionController.state.value is CarSessionState.Projecting
        }
        // Any session end, manual or dropped link, stops the capture service
        // and restores the phone's media volume.
        CarSessionController.onProjectionEnded = {
            stopProjectionAudioCapture(LightSdkApplication.appContext)
        }
        CarSessionController.setLogFile(
            java.io.File(LightSdkApplication.appContext.filesDir, "connection.log"),
        )
        // SDK capture and call-routing failures that affect the user belong
        // in the same persisted log as session errors.
        LightProjectionAudio.diagnostics = { message ->
            CarLog.report(CarLogLevel.Warn, message)
        }
        LightCallAudio.diagnostics = { message ->
            CarLog.report(CarLogLevel.Warn, message)
        }
    }

    override suspend fun onToolCreate(serverData: StateFlow<LightServerData?>) {
        Log.d("LightCar", "Light Car tool created")
        // Discover installed protocol apps as soon as the app process starts,
        // so apps installed later are picked up even without an open screen.
        CarAppRegistry.start(SealedLightContext(LightSdkApplication.appContext).lightCarApps)
    }
}
