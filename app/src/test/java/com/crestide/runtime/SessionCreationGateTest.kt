package com.crestide.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for serialized terminal-session creation.
 *
 * Two terminals exist (split panel + per-pane tabs), each with its own
 * session — but creation is still serialized because first-time rootfs
 * bootstrap may run only once. The gate must guarantee: only one creation
 * in flight at a time, deferred instances are granted the gate FIFO after
 * the active creation ends, and a deferred instance is never handed the
 * active instance's slot (it creates its own session next).
 */
class SessionCreationGateTest {

    @Test
    fun `only one creation holds the gate at a time`() {
        val gate = SessionCreationGate()

        assertTrue(gate.tryBegin("panel"))
        assertFalse(gate.tryBegin("terminal-tab-1"))
        assertFalse(gate.tryBegin("panel")) // already active
    }

    @Test
    fun `ending by a non-active id does not release the gate`() {
        val gate = SessionCreationGate()
        gate.tryBegin("panel")
        gate.defer("terminal-tab-1")

        assertNull(gate.end("terminal-tab-1"))
        // "panel" still holds it; nothing else may begin.
        assertFalse(gate.tryBegin("terminal-tab-2"))
    }

    @Test
    fun `deferred instances are granted FIFO as creations end`() {
        val gate = SessionCreationGate()
        gate.tryBegin("panel")
        gate.defer("terminal-tab-1")
        gate.defer("terminal-tab-2")

        assertEquals("terminal-tab-1", gate.end("panel"))
        assertFalse(gate.tryBegin("terminal-tab-3")) // granted instance holds it now
        assertEquals("terminal-tab-2", gate.end("terminal-tab-1"))
        assertNull(gate.end("terminal-tab-2"))
        assertTrue(gate.tryBegin("terminal-tab-3"))
    }

    @Test
    fun `deferring the same instance twice queues it once`() {
        val gate = SessionCreationGate()
        gate.tryBegin("panel")
        gate.defer("terminal-tab-1")
        gate.defer("terminal-tab-1")

        assertEquals("terminal-tab-1", gate.end("panel"))
        assertNull(gate.end("terminal-tab-1"))
    }

    @Test
    fun `cancelling a waiting instance skips it`() {
        val gate = SessionCreationGate()
        gate.tryBegin("panel")
        gate.defer("terminal-tab-1")
        gate.defer("terminal-tab-2")

        gate.cancelWaiting("terminal-tab-1")

        assertEquals("terminal-tab-2", gate.end("panel"))
        assertNull(gate.end("terminal-tab-2"))
    }

    @Test
    fun `an ended gate with nobody waiting can be begun again`() {
        val gate = SessionCreationGate()

        assertTrue(gate.tryBegin("panel"))
        assertNull(gate.end("panel"))
        assertTrue(gate.tryBegin("terminal-tab-1"))
        assertNull(gate.end("terminal-tab-1"))
    }
}
