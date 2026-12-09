package com.crestide.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression tests for editor-command routing in a split.
 *
 * Reported bug: arrow keys pressed in the focused secondary editor moved the
 * *primary* caret. Cause: every command path ended with `?: paneWebViews[0]`, so a
 * momentarily unregistered secondary surface silently redirected keys to pane 0.
 */
class PaneKeyRoutingTest {

    private val paneZero = "pane-0-surface"
    private val paneOne = "pane-1-surface"

    @Test
    fun `keys go to the focused pane`() {
        assertEquals(
            paneOne,
            PaneKeyRouting.target(1) { id -> if (id == 0) paneZero else paneOne }
        )
        assertEquals(
            paneZero,
            PaneKeyRouting.target(0) { id -> if (id == 0) paneZero else paneOne }
        )
    }

    @Test
    fun `an unavailable focused surface never falls back to the other pane`() {
        // This is the exact regression: pane 1 has no surface yet, so the command
        // must be dropped instead of being delivered to pane 0.
        assertNull(
            PaneKeyRouting.target<String>(1) { id -> if (id == 0) paneZero else null }
        )
    }
}
