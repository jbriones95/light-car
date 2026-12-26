package dev.jbrio.lightcar

/**
 * One-shot retry for a session that failed before the head unit started its
 * handshake. The owner (the session controller) guards it with its lock.
 *
 * A retry belongs to one session. Re-arming for a newer session replaces the
 * old hook, so a stale session's terminal state can never fire it, and
 * [consume] takes the action so it runs at most once.
 */
internal class SessionRetry {
    private var owner: Any? = null
    private var action: (() -> Unit)? = null

    fun arm(owner: Any, action: (() -> Unit)?) {
        this.owner = owner
        this.action = action
    }

    fun clear() {
        owner = null
        action = null
    }

    /**
     * Returns the pending action when [owner] is still the current session and
     * [retryableFailure] says the link failed before the handshake. The hook is
     * consumed either way, so it never fires twice.
     */
    fun consume(owner: Any, retryableFailure: Boolean): (() -> Unit)? {
        if (this.owner !== owner) return null
        val pending = action
        clear()
        return if (retryableFailure) pending else null
    }
}
