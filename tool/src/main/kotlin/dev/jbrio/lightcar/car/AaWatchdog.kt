package dev.jbrio.lightcar.car

import dev.jbrio.lightcar.LightCarThreads

/**
 * Keepalive and silence watchdog for one session.
 *
 * On Wi-Fi the phone originates pings (as the official phone does); on USB it
 * only answers the head unit's pings. Once the head unit has shown it pings,
 * the negotiated silence timeout applies; otherwise a long fallback applies.
 */
internal class AaWatchdog(
    private val sendPings: Boolean,
    private val running: () -> Boolean,
    private val onPing: () -> Unit,
    private val onSilent: (Long) -> Unit,
) {
    @Volatile
    private var lastInboundMs = System.currentTimeMillis()

    @Volatile
    private var lastPingMs = 0L

    @Volatile
    private var pingsInFlight = 0

    @Volatile
    private var pingEvidence = false

    @Volatile
    private var pingIntervalMs = 1_000L

    @Volatile
    private var deadAfterMs = 20_000L

    private val lock = Any()
    private var thread: Thread? = null

    fun markInbound() {
        lastInboundMs = System.currentTimeMillis()
    }

    fun onPingRequest() {
        pingEvidence = true
    }

    fun onPingResponse() {
        pingEvidence = true
        pingsInFlight = (pingsInFlight - 1).coerceAtLeast(0)
    }

    fun configure(pingIntervalMs: Int, pingTimeoutMs: Int) {
        this.pingIntervalMs = pingIntervalMs.toLong()
            .coerceIn(AaTimeouts.PING_INTERVAL_MIN_MS.toLong(), AaTimeouts.PING_INTERVAL_MAX_MS.toLong())
        if (pingTimeoutMs > 0) {
            deadAfterMs = maxOf(pingTimeoutMs.toLong() * 3, AaTimeouts.SILENCE_MIN_MS)
        }
    }

    fun start() {
        if (!running()) return
        lastPingMs = System.currentTimeMillis()
        val worker = LightCarThreads.thread("lightcar-ping") { loop() }
        val alreadyStopped = synchronized(lock) {
            if (!running()) {
                true
            } else {
                thread = worker
                false
            }
        }
        if (!alreadyStopped) worker.start()
    }

    fun stop() {
        val current = synchronized(lock) {
            val existing = thread
            thread = null
            existing
        }
        LightCarThreads.stop(current)
    }

    private fun loop() {
        while (running()) {
            try {
                Thread.sleep(AaTimeouts.WATCHDOG_TICK_MS)
            } catch (_: InterruptedException) {
                return
            }
            val now = System.currentTimeMillis()
            val silent = now - lastInboundMs
            val silenceLimit = if (pingEvidence) deadAfterMs else AaTimeouts.SILENCE_FALLBACK_MS
            if (silent > silenceLimit) {
                onSilent(silent)
                return
            }
            // On USB the phone only answers the head unit's pings, as the
            // phone side of Android Auto does (AARE SessionOptions.sendPings).
            if (sendPings && now - lastPingMs >= pingIntervalMs && pingsInFlight < 10) {
                lastPingMs = now
                pingsInFlight++
                runCatching { onPing() }
            }
        }
    }
}
