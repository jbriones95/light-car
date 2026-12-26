package dev.jbrio.lightcar

import dev.jbrio.lightcar.car.AaSession
import dev.jbrio.lightcar.car.CarLogLevel
import dev.jbrio.lightcar.car.CarSessionState
import dev.jbrio.lightcar.car.ProjectionLayout
import dev.jbrio.lightcar.video.VideoPipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Renders and encodes the projected screen for the whole projection, not one
 * screen's lifetime. The job and its refresh token are guarded by the caller's
 * [lock], so session teardown and pipeline start cannot race.
 */
internal class CarVideoController(
    private val lock: Any,
    private val scope: CoroutineScope,
    private val driveUi: MutableStateFlow<DriveUiState>,
    private val currentSession: () -> AaSession?,
    private val currentState: () -> CarSessionState,
    private val projectionLayout: () -> ProjectionLayout,
    private val offerFrame: (timestampMicros: Long, h264: ByteArray) -> Unit,
    private val sendCodecConfig: (ByteArray) -> Unit,
) {
    private var videoJob: Job? = null

    @Volatile
    private var refreshToken = 0L

    fun requestRefresh() {
        refreshToken++
    }

    fun ensure(source: AaSession) {
        synchronized(lock) {
            if (videoJob != null) return
            if (currentSession() !== source || currentState() !is CarSessionState.Projecting) return
            val layout = projectionLayout()
            driveUi.update { it.copy(videoError = "") }
            videoJob = scope.launch(Dispatchers.Default) {
                val pipeline = VideoPipeline(
                    width = layout.width,
                    height = layout.height,
                    layout = layout,
                    resources = com.thelightphone.sdk.LightSdkApplication.appContext.resources,
                    stateProvider = { driveUi.value },
                    onFrame = { timestamp, data -> offerFrame(timestamp, data) },
                    onCodecConfig = { config -> sendCodecConfig(config) },
                    refreshToken = { refreshToken },
                    onError = { message ->
                        driveUi.update { it.copy(videoError = message) }
                        CarLog.report(CarLogLevel.Error, "Video pipeline: $message")
                    },
                )
                pipeline.start()
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable + Dispatchers.Default) {
                        pipeline.stop()
                    }
                }
            }
        }
    }

    fun stop() {
        val old = synchronized(lock) {
            val current = videoJob
            videoJob = null
            current
        }
        old?.cancel()
    }
}
