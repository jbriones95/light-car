package dev.jbrio.lightcar.video

import dev.jbrio.lightcar.DriveUiState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VideoPipelineTest {

    private class FakeEncoder(
        var queued: Boolean = true,
    ) : VideoPipelineEncoder {
        var starts: Int = 0
        var encodes: Int = 0
        var drains: Int = 0
        var stops: Int = 0
        val encodedTimestamps = mutableListOf<Long>()

        override fun start() {
            starts++
        }

        override fun encodeArgb(
            pixels: IntArray,
            presentationTimeUs: Long,
            onAccessUnit: (Long, ByteArray) -> Unit,
        ): Boolean {
            encodes++
            if (!queued) return false
            encodedTimestamps += presentationTimeUs
            onAccessUnit(presentationTimeUs, byteArrayOf(presentationTimeUs.toByte()))
            return true
        }

        override fun drainOutput(onAccessUnit: (Long, ByteArray) -> Unit) {
            drains++
        }

        override fun stop() {
            stops++
        }
    }

    private class Harness(
        private val stateProvider: () -> DriveUiState,
        private val renderer: (DriveUiState) -> IntArray,
        stopAfterSleeps: Int,
        private val onError: (String) -> Unit = {},
        private val refreshToken: () -> Long = { 0L },
        private val createEncoder: () -> FakeEncoder = { FakeEncoder() },
        private val onFrame: (Long, ByteArray) -> Unit = { _, _ -> },
    ) {
        val done = CountDownLatch(1)
        val encoders = mutableListOf<FakeEncoder>()
        val renderedStates = mutableListOf<DriveUiState>()
        val frames = mutableListOf<ByteArray>()
        private val clock = AtomicLong(0L)
        private val sleeps = AtomicInteger(0)

        val pipeline = VideoPipeline(
            width = 2,
            height = 2,
            stateProvider = stateProvider,
            onFrame = { timestamp, hash ->
                frames += hash
                onFrame(timestamp, hash)
            },
            fps = 10,
            refreshToken = refreshToken,
            onError = onError,
            rendererFactory = {
                { state ->
                    renderedStates += state
                    renderer(state)
                }
            },
            encoderFactory = {
                createEncoder().also { encoders += it }
            },
            sleeper = {
                if (sleeps.incrementAndGet() >= stopAfterSleeps) {
                    done.countDown()
                    throw InterruptedException()
                }
            },
            wallClockMs = { 0L },
            nanoTime = { clock.addAndGet(1_000_000L) },
        )
    }

    @Test
    fun `only state clock or refresh changes render and encode a new frame`() {
        val calls = AtomicInteger(0)
        val stateA = DriveUiState(connection = "A")
        val stateB = DriveUiState(connection = "B")
        val harness = Harness(
            stateProvider = { if (calls.incrementAndGet() <= 2) stateA else stateB },
            renderer = { intArrayOf(1, 2, 3, 4) },
            stopAfterSleeps = 4,
        )

        harness.pipeline.start()
        assertTrue(harness.done.await(5, TimeUnit.SECONDS), "pipeline loop did not finish")
        harness.pipeline.stop()

        assertEquals(listOf(stateA, stateB), harness.renderedStates)
        val encoder = harness.encoders.single()
        assertEquals(1, encoder.starts)
        assertEquals(2, encoder.encodes)
        assertEquals(2, encoder.drains)
        assertEquals(1, encoder.stops)
        assertEquals(2, harness.frames.size)
    }

    @Test
    fun `a frame the encoder cannot queue is rendered again on the next tick`() {
        val harness = Harness(
            stateProvider = { DriveUiState(connection = "A") },
            renderer = { intArrayOf(1, 2, 3, 4) },
            stopAfterSleeps = 3,
            createEncoder = { FakeEncoder(queued = false) },
        )

        harness.pipeline.start()
        assertTrue(harness.done.await(5, TimeUnit.SECONDS), "pipeline loop did not finish")
        harness.pipeline.stop()

        val encoder = harness.encoders.single()
        assertEquals(3, harness.renderedStates.size)
        assertEquals(3, encoder.encodes)
        assertEquals(0, encoder.drains)
        assertTrue(harness.frames.isEmpty())
    }

    @Test
    fun `renderer failure is reported and the encoder is recreated`() {
        val renderCalls = AtomicInteger(0)
        val errors = mutableListOf<String>()
        val harness = Harness(
            stateProvider = { DriveUiState(connection = "A") },
            renderer = {
                if (renderCalls.incrementAndGet() == 1) error("render exploded")
                intArrayOf(1, 2, 3, 4)
            },
            stopAfterSleeps = 3,
            onError = { errors += it },
        )

        harness.pipeline.start()
        assertTrue(harness.done.await(5, TimeUnit.SECONDS), "pipeline did not recover")
        harness.pipeline.stop()

        assertEquals(1, errors.size)
        assertTrue(errors.single().contains("render exploded"))
        assertEquals(2, harness.encoders.size)
        assertEquals(1, harness.encoders[0].stops)
        assertEquals(1, harness.encoders[1].starts)
        assertEquals(1, harness.encoders[1].encodes)
        assertEquals(1, harness.encoders[1].stops)
        assertEquals(1, harness.frames.size)
    }

    @Test
    fun `a refresh request renders and encodes an otherwise unchanged frame`() {
        val refresh = AtomicLong(0L)
        val harness = Harness(
            stateProvider = { DriveUiState(connection = "A") },
            renderer = { intArrayOf(1, 2, 3, 4) },
            stopAfterSleeps = 4,
            refreshToken = { refresh.get() },
            onFrame = { _, _ -> refresh.set(1L) },
        )

        harness.pipeline.start()
        assertTrue(harness.done.await(5, TimeUnit.SECONDS), "pipeline loop did not finish")
        harness.pipeline.stop()

        assertEquals(2, harness.renderedStates.size)
        val encoder = harness.encoders.single()
        assertEquals(2, encoder.encodes)
        assertEquals(2, encoder.drains)
        assertEquals(2, harness.frames.size)
    }
}
