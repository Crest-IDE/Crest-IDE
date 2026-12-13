package com.crestide.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the session-ready callback queue.
 *
 * Scenario: a terminal session is still initializing when its host changes
 * (split panel -> editor tab). The new host's `getOrCreateSession` call used
 * to be dropped, so its `TerminalView` never attached and stayed blank even
 * though the session became ready. Callbacks registered mid-initialization
 * must now fire, in registration order, exactly once — and never fire for a
 * creation that fails or is terminated.
 */
class PendingReadyCallbacksTest {

    @Test
    fun `drain fires queued callbacks in registration order with the ready value`() {
        val pending = PendingReadyCallbacks<String>()
        val fired = mutableListOf<String>()

        pending.add { fired += "panel:$it" }
        pending.add { fired += "tab:$it" }
        val drained = pending.drain()

        assertEquals(2, drained.size)
        drained.forEach { it("session-1") }
        assertEquals(listOf("panel:session-1", "tab:session-1"), fired)
    }

    @Test
    fun `drain is exactly-once - a second drain is empty`() {
        val pending = PendingReadyCallbacks<String>()
        pending.add { }

        assertEquals(1, pending.drain().size)
        assertTrue(pending.drain().isEmpty())
    }

    @Test
    fun `clear drops queued callbacks so a failed creation never fires them`() {
        val pending = PendingReadyCallbacks<String>()
        var fired = false
        pending.add { fired = true }

        pending.clear()

        assertTrue(pending.drain().isEmpty())
        assertTrue(!fired)
    }

    @Test
    fun `callbacks added after a drain start a fresh queue`() {
        val pending = PendingReadyCallbacks<String>()
        val fired = mutableListOf<String>()

        pending.add { fired += "first:$it" }
        pending.drain().forEach { it("s1") }
        pending.add { fired += "second:$it" }
        pending.drain().forEach { it("s2") }

        assertEquals(listOf("first:s1", "second:s2"), fired)
    }
}
