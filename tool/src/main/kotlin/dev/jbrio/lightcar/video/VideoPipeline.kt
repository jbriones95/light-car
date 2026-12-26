package dev.jbrio.lightcar.video

import android.content.res.Resources
import dev.jbrio.lightcar.DriveUiState
import dev.jbrio.lightcar.LightCarThreads
import dev.jbrio.lightcar.car.ProjectionLayout

/**
 * Renders the projected UI, encodes it and hands access units to the AA
 * session. Runs on its own thread because both drawing and MediaCodec are
 * blocking and the session's reader loop must stay responsive.
 */
class VideoPipeline(
    private val width: Int,
    private val height: Int,
    private val layout: ProjectionLayout = ProjectionLayout.full(width, height),
    private val resources: Resources,
    private val stateProvider: () -> DriveUiState,
    private val onFrame: (timestampMicros: Long, h264: ByteArray) -> Unit,
    private val onCodecConfig: (ByteArray) -> Unit = {},
    private val refreshToken: () -> Long = { 0L },
    private val fps: Int = 10,
    private val onError: (String) -> Unit = {},
) {
    private var thread: Thread? = null

    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        thread = LightCarThreads.thread("lightcar-video") { loop() }.also { it.start() }
    }

    fun stop() {
        running = false
        val current = thread
        thread = null
        LightCarThreads.stop(current, joinTimeoutMs = 2_000L)
    }

    private fun loop() {
        val renderer = CarCanvasRenderer(layout, resources)
        var encoder: H264Encoder? = null
        val pixels = IntArray(width * height)
        val sessionStartNanos = System.nanoTime()
        var lastErrorAt = 0L
        fun report(message: String) {
            val now = System.nanoTime()
            if (lastErrorAt == 0L || now - lastErrorAt > 3_000_000_000L) {
                lastErrorAt = now
                runCatching { onError(message) }
            }
        }
        var lastState: DriveUiState? = null
        var lastMinute = Long.MIN_VALUE
        var lastRefreshToken = Long.MIN_VALUE
        var firstFrame = true
        try {
            while (running) {
                try {
                    val current = encoder ?: H264Encoder(
                        width,
                        height,
                        fps = fps,
                        onCodecConfig = onCodecConfig,
                    ).also {
                        it.start()
                        encoder = it
                        firstFrame = true
                    }
                    val state = stateProvider()
                    val nowNanos = System.nanoTime()
                    val minute = System.currentTimeMillis() / 60_000L
                    val refresh = refreshToken()
                    val changed = firstFrame || state != lastState || minute != lastMinute ||
                        refresh != lastRefreshToken
                    if (changed) {
                        val bitmap = renderer.render(state)
                        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                        val presentationTimeUs = (nowNanos - sessionStartNanos) / 1_000
                        val queued = current.encodeArgb(pixels, presentationTimeUs) { timestamp, data ->
                            if (running) onFrame(timestamp, data)
                        }
                        if (queued) {
                            lastState = state
                            lastMinute = minute
                            lastRefreshToken = refresh
                            firstFrame = false
                        }
                    } else {
                        // Output can lag the input frame; keep draining it even
                        // when there is no new UI state to render.
                        current.drainOutput { timestamp, data ->
                            if (running) onFrame(timestamp, data)
                        }
                    }
                } catch (interrupted: InterruptedException) {
                    throw interrupted
                } catch (error: Throwable) {
                    if (!running) break
                    // Keep the projection alive: one bad frame, decode or
                    // MediaCodec hiccup should recover instead of freezing the
                    // car on a black screen until disconnect.
                    report(error.message ?: error::class.simpleName ?: "Video pipeline failed")
                    runCatching { encoder?.stop() }
                    encoder = null
                    firstFrame = true
                    try {
                        Thread.sleep(250)
                    } catch (interrupted: InterruptedException) {
                        throw interrupted
                    }
                    continue
                }
                if (!running) break
                try {
                    Thread.sleep((1_000L / fps).coerceAtLeast(1L))
                } catch (_: InterruptedException) {
                    break
                }
            }
        } catch (_: InterruptedException) {
            // Normal stop path.
        } catch (e: Throwable) {
            if (running) report(e.message ?: e::class.simpleName ?: "Video pipeline failed")
        } finally {
            runCatching { encoder?.stop() }
        }
    }
}
