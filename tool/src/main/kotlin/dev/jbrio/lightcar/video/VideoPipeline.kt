package dev.jbrio.lightcar.video

import dev.jbrio.lightcar.DriveUiState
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
    private val stateProvider: () -> DriveUiState,
    private val onFrame: (timestampMicros: Long, h264: ByteArray) -> Unit,
    private val onCodecConfig: (ByteArray) -> Unit = {},
    private val fps: Int = 10,
    private val onError: (String) -> Unit = {},
) {
    private var thread: Thread? = null

    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "lightcar-video").apply { start() }
    }

    fun stop() {
        running = false
        val current = thread
        thread = null
        current?.interrupt()
        if (current != null && current !== Thread.currentThread()) {
            runCatching { current.join(2_000) }
        }
    }

    private fun loop() {
        val renderer = CarCanvasRenderer(layout)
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
                    }
                    val bitmap = renderer.render(stateProvider())
                    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                    val i420 = YuvConverter.argbToI420(pixels, width, height)
                    val presentationTimeUs = (System.nanoTime() - sessionStartNanos) / 1_000
                    current.encode(i420, presentationTimeUs) { timestamp, data ->
                        if (running) onFrame(timestamp, data)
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
