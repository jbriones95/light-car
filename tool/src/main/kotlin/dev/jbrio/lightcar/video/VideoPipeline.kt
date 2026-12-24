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
        val encoder = H264Encoder(width, height, fps = fps, onCodecConfig = onCodecConfig)
        val pixels = IntArray(width * height)
        try {
            encoder.start()
            val startNanos = System.nanoTime()
            while (running) {
                val bitmap = renderer.render(stateProvider())
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                val i420 = YuvConverter.argbToI420(pixels, width, height)
                val presentationTimeUs = (System.nanoTime() - startNanos) / 1_000
                encoder.encode(i420, presentationTimeUs) { timestamp, data ->
                    if (running) onFrame(timestamp, data)
                }
                if (!running) break
                try {
                    Thread.sleep((1_000L / fps).coerceAtLeast(1L))
                } catch (_: InterruptedException) {
                    break
                }
            }
        } catch (e: Throwable) {
            // A stop interrupts the loop and closes the link; that is not a
            // pipeline error worth showing to the user.
            if (running) onError(e.message ?: e::class.simpleName ?: "Video pipeline failed")
        } finally {
            encoder.stop()
        }
    }
}
