package dev.jbrio.lightcar

/**
 * Named daemon threads for the tool's long-lived work, with one stop policy:
 * interrupt, then optionally join for a bounded time. Tool threads are all
 * daemons so a stopped session never keeps the process alive.
 */
internal object LightCarThreads {
    fun thread(name: String, body: Runnable): Thread =
        Thread(body, name).apply { isDaemon = true }

    fun thread(name: String, body: () -> Unit): Thread = thread(name, Runnable(body))

    /**
     * Interrupts [thread] and, when [joinTimeoutMs] is positive, waits for it
     * to exit. Never joins the calling thread.
     */
    fun stop(thread: Thread?, joinTimeoutMs: Long = 0L) {
        if (thread == null) return
        thread.interrupt()
        if (joinTimeoutMs > 0 && thread !== Thread.currentThread()) {
            runCatching { thread.join(joinTimeoutMs) }
        }
    }
}
