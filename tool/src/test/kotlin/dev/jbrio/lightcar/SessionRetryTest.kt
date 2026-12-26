package dev.jbrio.lightcar

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SessionRetryTest {
    @Test
    fun `armed retry fires once for the current session`() {
        val retry = SessionRetry()
        val session = Any()
        var fired = 0
        retry.arm(session) { fired++ }

        val first = retry.consume(session, retryableFailure = true)
        assertNotNull(first)
        first()

        assertEquals(1, fired)
        assertNull(retry.consume(session, retryableFailure = true))
        assertEquals(1, fired)
    }

    @Test
    fun `non-retryable failure consumes the hook without firing`() {
        val retry = SessionRetry()
        val session = Any()
        var fired = 0
        retry.arm(session) { fired++ }

        assertNull(retry.consume(session, retryableFailure = false))
        assertNull(retry.consume(session, retryableFailure = true))
        assertEquals(0, fired)
    }

    @Test
    fun `a stale session cannot fire a newer session's retry`() {
        val retry = SessionRetry()
        val older = Any()
        val newer = Any()
        var fired = 0
        retry.arm(older) { fired += 100 }
        retry.arm(newer) { fired++ }

        assertNull(retry.consume(older, retryableFailure = true))
        assertEquals(0, fired)

        val action = retry.consume(newer, retryableFailure = true)
        assertNotNull(action)
        action()
        assertEquals(1, fired)
    }

    @Test
    fun `disconnect clears the hook`() {
        val retry = SessionRetry()
        val session = Any()
        retry.arm(session) { error("must not fire") }

        retry.clear()

        assertNull(retry.consume(session, retryableFailure = true))
    }
}
