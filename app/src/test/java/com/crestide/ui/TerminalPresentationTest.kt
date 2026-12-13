package com.crestide.ui

import com.crestide.ui.components.TopBarOverflowAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for presentation-specific terminal chrome.
 *
 * Required UI:
 *  - TAB presentation shows NO internal terminal header (title, status,
 *    refresh, clear, keyboard, close); the editor tab bar is the tab's
 *    header and the terminal body fills the pane.
 *  - PANEL (split) presentation keeps its internal header exactly.
 *  - "Open Terminal in Tab" lives ONLY in the app top-bar three-dot menu
 *    (`CrestTopBar` overflow), never in the split terminal's header.
 *
 * The header-visibility function and the overflow-action list are the
 * production sources of truth the composables render from, so these tests
 * pin the rendered behaviour, not a copy of it.
 */
class TerminalPresentationTest {

    @Test
    fun `PANEL presentation shows the internal terminal header`() {
        assertTrue(TerminalPresentation.PANEL.showsInternalHeader())
    }

    @Test
    fun `TAB presentation hides the internal terminal header completely`() {
        assertFalse(TerminalPresentation.TAB.showsInternalHeader())
    }

    @Test
    fun `every presentation has a defined header visibility`() {
        // Exhaustive over the enum: a future presentation must decide.
        assertEquals(
            setOf(TerminalPresentation.PANEL, TerminalPresentation.TAB),
            TerminalPresentation.entries.toSet()
        )
        TerminalPresentation.entries.forEach { presentation ->
            // Header visible iff PANEL; never the other way round.
            assertEquals(
                presentation == TerminalPresentation.PANEL,
                presentation.showsInternalHeader()
            )
        }
    }

    @Test
    fun `Open Terminal in Tab is in the top-bar overflow menu with its exact label`() {
        val actions = TopBarOverflowAction.entries

        assertEquals(1, actions.count { it == TopBarOverflowAction.OpenTerminalInTab })
        assertEquals(
            "Open Terminal in Tab",
            TopBarOverflowAction.OpenTerminalInTab.label
        )
    }

    @Test
    fun `top-bar overflow order keeps existing actions and places the terminal action before Settings`() {
        assertEquals(
            listOf("Save", "Extensions", "Open Terminal in Tab", "Settings"),
            TopBarOverflowAction.entries.map { it.label }
        )
    }
}
