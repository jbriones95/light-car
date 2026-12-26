package dev.jbrio.lightcar.car

/** Named Android Auto session timeouts, shared by the session, handler and watchdog. */
internal object AaTimeouts {
    /** How long a fresh link may stay silent before the head unit's version request. */
    const val PRE_HANDSHAKE_MS = 8_000L

    /** Version request received, TLS handshake not complete. */
    const val TLS_HANDSHAKE_MS = 15_000L

    /** TLS complete, waiting for AUTH_COMPLETE. */
    const val AUTH_AFTER_TLS_MS = 10_000L

    /** Authenticated, waiting for SERVICE_DISCOVERY_RESPONSE. */
    const val SERVICE_DISCOVERY_MS = 10_000L

    /** Waiting for one sensor request response before trying the next. */
    const val SENSOR_RESPONSE_MS = 2_000L

    /** A WAIT media config starts anyway after this grace period, like AARE. */
    const val MEDIA_START_GRACE_MS = 2_000L

    /** Watchdog poll cadence. */
    const val WATCHDOG_TICK_MS = 250L

    /** Silence limit before the head unit has shown any ping evidence. */
    const val SILENCE_FALLBACK_MS = 60_000L

    /** Clamp for the ping interval the head unit negotiates. */
    const val PING_INTERVAL_MIN_MS = 250
    const val PING_INTERVAL_MAX_MS = 5_000

    /** Floor for the negotiated silence timeout (three missed ping timeouts). */
    const val SILENCE_MIN_MS = 20_000L
}
