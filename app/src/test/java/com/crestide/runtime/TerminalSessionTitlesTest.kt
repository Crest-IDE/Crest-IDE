package com.crestide.runtime

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression tests for the per-instance OSC title store backing the
 * dynamic terminal tab titles.
 *
 * The emulator already parses OSC 0/1/2 and reports title changes
 * (`TerminalSession.titleChanged` -> client `onTitleChanged` ->
 * `session.title`); `TerminalSessionManager` records each change against
 * its instance id here. These tests pin the store contract without a
 * live session: updates replace, instances are independent, blank/null
 * titles clear (so tabs fall back to "Terminal"), and termination —
 * the close path for every tab/pane removal — cleans up only that
 * instance's entry.
 */
class TerminalSessionTitlesTest {

    private val ids = listOf(
        "terminal-tab-title-a",
        "terminal-tab-title-b"
    )

    @After
    fun cleanUp() {
        ids.forEach { TerminalSessionManager.terminateSession(it) }
    }

    @Test
    fun `recorded title is stored against its instance id and updates replace it`() {
        TerminalSessionManager.recordSessionTitle(ids[0], "vim — main.kt")

        assertEquals("vim — main.kt", TerminalSessionManager.sessionTitles.value[ids[0]])

        TerminalSessionManager.recordSessionTitle(ids[0], "make test")

        assertEquals("make test", TerminalSessionManager.sessionTitles.value[ids[0]])
    }

    @Test
    fun `titles of independent instances do not overwrite each other`() {
        TerminalSessionManager.recordSessionTitle(ids[0], "first shell")
        TerminalSessionManager.recordSessionTitle(ids[1], "second shell")

        assertEquals("first shell", TerminalSessionManager.sessionTitles.value[ids[0]])
        assertEquals("second shell", TerminalSessionManager.sessionTitles.value[ids[1]])

        TerminalSessionManager.recordSessionTitle(ids[1], "htop")

        assertEquals("first shell", TerminalSessionManager.sessionTitles.value[ids[0]])
        assertEquals("htop", TerminalSessionManager.sessionTitles.value[ids[1]])
    }

    @Test
    fun `blank or null title clears the entry so the fallback label applies`() {
        TerminalSessionManager.recordSessionTitle(ids[0], "something")
        TerminalSessionManager.recordSessionTitle(ids[0], "   ")

        assertNull(TerminalSessionManager.sessionTitles.value[ids[0]])

        TerminalSessionManager.recordSessionTitle(ids[0], "something again")
        TerminalSessionManager.recordSessionTitle(ids[0], null)

        assertFalse(ids[0] in TerminalSessionManager.sessionTitles.value)
    }

    @Test
    fun `terminating an instance cleans up only its own title`() {
        TerminalSessionManager.recordSessionTitle(ids[0], "closing shell")
        TerminalSessionManager.recordSessionTitle(ids[1], "staying shell")

        // No live session entry exists in this unit test; cleanup must
        // still happen (the real close paths terminate live sessions).
        TerminalSessionManager.terminateSession(ids[0])

        assertNull(TerminalSessionManager.sessionTitles.value[ids[0]])
        assertEquals("staying shell", TerminalSessionManager.sessionTitles.value[ids[1]])
    }
}
