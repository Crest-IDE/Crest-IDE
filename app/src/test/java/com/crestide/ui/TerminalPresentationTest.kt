package com.crestide.ui

import com.crestide.ui.components.CascadingMenuCategory
import com.crestide.ui.components.CascadingMenuData
import com.crestide.ui.components.CascadingMenuEntry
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
 *    (the `CascadingMenu` Terminal category), never in the split
 *    terminal's header.
 *
 * The header-visibility function and the cascading-menu content are the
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
    fun `Open Terminal in Tab is in the top-bar menu exactly once with its exact label`() {
        val allLabels = CascadingMenuCategory.entries.flatMap { category ->
            CascadingMenuData.entriesFor(category)
                .filterIsInstance<CascadingMenuEntry.Item>()
                .map { it.label }
        }

        assertEquals(1, allLabels.count { it == "Open Terminal in Tab" })
    }

    @Test
    fun `Open Terminal in Tab lives in the Terminal category only`() {
        val terminalLabels = CascadingMenuData.entriesFor(CascadingMenuCategory.Terminal)
            .filterIsInstance<CascadingMenuEntry.Item>()
            .map { it.label }
        assertTrue("Open Terminal in Tab" in terminalLabels)

        CascadingMenuCategory.entries
            .filter { it != CascadingMenuCategory.Terminal }
            .forEach { category ->
                val labels = CascadingMenuData.entriesFor(category)
                    .filterIsInstance<CascadingMenuEntry.Item>()
                    .map { it.label }
                assertFalse("Open Terminal in Tab" in labels)
            }
    }
}
