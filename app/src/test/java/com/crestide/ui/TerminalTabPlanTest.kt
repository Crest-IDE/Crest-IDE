package com.crestide.ui

import com.crestide.ui.TerminalTabPlan.Host
import com.crestide.ui.components.CrestTabItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the terminal hosted as an editor tab.
 *
 * Invariants pinned here:
 *  - the terminal tab is synthesized alongside the pane's file tabs; the
 *    file-tab state underneath (ids, active file, dirty flags) is never
 *    rewritten by opening, switching to, or closing the terminal tab;
 *  - switching editor <-> terminal only flips which display is active, so
 *    neither the editor buffer nor (by construction — these transitions
 *    never touch `TerminalSessionManager`) the terminal session is
 *    terminated or recreated;
 *  - at most one host (split panel OR tab) shows the terminal at a time,
 *    with the existing split panel taking precedence;
 *  - persistence sees file tabs only, exactly as before this feature;
 *  - editor split/collapse keeps working unchanged when a terminal tab is
 *    involved (the new pane copies the active file, the terminal stays with
 *    its own pane, and collapsing never adopts the closing pane's terminal).
 */
class TerminalTabPlanTest {

    private val fileA = CrestTabItem(id = "/w/a.kt", title = "a.kt")
    private val fileB = CrestTabItem(id = "/w/b.kt", title = "b.kt", isModified = true)

    private fun pane(
        tabs: List<CrestTabItem> = listOf(fileA, fileB),
        activeTabId: String = fileA.id,
        hasTerminalTab: Boolean = false,
        terminalTabActive: Boolean = false
    ) = EditorPaneState(
        id = 0,
        tabs = tabs,
        activeTabId = activeTabId,
        activeLanguage = "kotlin",
        hasTerminalTab = hasTerminalTab,
        terminalTabActive = terminalTabActive
    )

    // ---------------------------------------------------------------- display

    @Test
    fun `terminal tab is appended alongside the file tabs`() {
        val opened = TerminalTabPlan.withTerminalTabActivated(pane())

        assertEquals(
            listOf(fileA, fileB, TerminalTabPlan.terminalTabItem()),
            TerminalTabPlan.displayTabs(opened)
        )
        assertEquals(TerminalTabPlan.TERMINAL_TAB_ID, TerminalTabPlan.displayActiveTabId(opened))
        // The terminal tab is identified by sentinel id, not by title.
        assertTrue(TerminalTabPlan.isTerminalTabId(TerminalTabPlan.displayTabs(opened).last().id))
        assertFalse(TerminalTabPlan.isTerminalTabId(fileA.id))
    }

    @Test
    fun `without a terminal tab the display lists are the file tabs unchanged`() {
        val p = pane()

        assertEquals(p.tabs, TerminalTabPlan.displayTabs(p))
        assertEquals(p.activeTabId, TerminalTabPlan.displayActiveTabId(p))
    }

    @Test
    fun `activating the terminal tab does not rewrite file-tab state`() {
        val p = pane()
        val opened = TerminalTabPlan.withTerminalTabActivated(p)

        assertEquals(p.tabs, opened.tabs)
        assertEquals(p.activeTabId, opened.activeTabId)
        assertEquals(p.activeLanguage, opened.activeLanguage)
    }

    // ------------------------------------------------------------ switching

    @Test
    fun `switching terminal to editor and back preserves all pane state`() {
        val p = pane()
        val terminal = TerminalTabPlan.withTerminalTabActivated(p)

        // Selecting an editor tab (the openFile path in MainViewModel).
        val editor = TerminalTabPlan.withEditorTabActivated(terminal)
        assertFalse(editor.terminalTabActive)
        assertTrue(editor.hasTerminalTab) // tab stays in the strip
        assertEquals(p.tabs, editor.tabs)
        assertEquals(p.activeTabId, editor.activeTabId)
        assertEquals(Host.NONE, TerminalTabPlan.host(editor, panelVisible = false))
        assertEquals(p.activeTabId, TerminalTabPlan.displayActiveTabId(editor))

        // Back to the terminal tab: identical file state, terminal active again.
        val back = TerminalTabPlan.withTerminalTabActivated(editor)
        assertEquals(terminal, back)
    }

    @Test
    fun `closing the terminal tab reveals the same active file tab`() {
        val opened = TerminalTabPlan.withTerminalTabActivated(pane())
        val closed = TerminalTabPlan.withTerminalTabClosed(opened)

        assertFalse(closed.hasTerminalTab)
        assertFalse(closed.terminalTabActive)
        // Untouched: no editor buffer is closed or cleared by this transition.
        assertEquals(listOf(fileA, fileB), closed.tabs)
        assertEquals(fileA.id, closed.activeTabId)
        assertEquals(closed.tabs, TerminalTabPlan.displayTabs(closed))
    }

    @Test
    fun `closing the terminal tab when it is not active keeps the tab strip intact`() {
        val inactive = pane(hasTerminalTab = true, terminalTabActive = false)
        val closed = TerminalTabPlan.withTerminalTabClosed(inactive)

        assertFalse(closed.hasTerminalTab)
        assertEquals(listOf(fileA, fileB), closed.tabs)
        assertEquals(fileA.id, closed.activeTabId)
    }

    // ------------------------------------------------------------------ host

    @Test
    fun `the split panel takes precedence over the terminal tab`() {
        val opened = pane(hasTerminalTab = true, terminalTabActive = true)

        assertEquals(Host.PANEL, TerminalTabPlan.host(opened, panelVisible = true))
        assertEquals(Host.TAB, TerminalTabPlan.host(opened, panelVisible = false))
    }

    @Test
    fun `no host when the terminal tab exists but is not active`() {
        val inactive = pane(hasTerminalTab = true, terminalTabActive = false)

        assertEquals(Host.NONE, TerminalTabPlan.host(inactive, panelVisible = false))
        assertEquals(Host.PANEL, TerminalTabPlan.host(inactive, panelVisible = true))
    }

    @Test
    fun `a stray active flag without a terminal tab hosts nothing`() {
        val stray = pane(hasTerminalTab = false, terminalTabActive = true)

        assertEquals(Host.NONE, TerminalTabPlan.host(stray, panelVisible = false))
        // And it does not surface a phantom active tab in the strip.
        assertEquals(stray.activeTabId, TerminalTabPlan.displayActiveTabId(stray))
        assertEquals(stray.tabs, TerminalTabPlan.displayTabs(stray))
    }

    // ----------------------------------------------------------- persistence

    @Test
    fun `persistence projection contains file tabs only, even while terminal is active`() {
        val opened = TerminalTabPlan.withTerminalTabActivated(pane())

        assertEquals(listOf(fileA.id, fileB.id), TerminalTabPlan.persistableTabIds(opened))
        // The persisted active tab remains the underlying file, so a restart
        // restores the editor exactly as before this feature existed.
        assertEquals(fileA.id, TerminalTabPlan.persistableActiveTabId(opened))
    }

    // ----------------------------------------------------------------- split

    @Test
    fun `splitting a pane whose terminal tab is active copies the file, not the terminal`() {
        val source = TerminalTabPlan.withTerminalTabActivated(pane())

        val secondary = TerminalTabPlan.newSplitPane(source, generation = 7)

        assertEquals(1, secondary.id)
        assertEquals(listOf(fileA), secondary.tabs)
        assertEquals(fileA.id, secondary.activeTabId)
        assertEquals("kotlin", secondary.activeLanguage)
        assertEquals(7, secondary.editorGeneration)
        // The terminal tab stays with the source pane.
        assertFalse(secondary.hasTerminalTab)
        assertFalse(secondary.terminalTabActive)
        assertTrue(source.hasTerminalTab && source.terminalTabActive)
    }

    @Test
    fun `splitting a pane with no active file creates an empty secondary pane`() {
        val source = pane(tabs = emptyList(), activeTabId = "", hasTerminalTab = true, terminalTabActive = true)

        val secondary = TerminalTabPlan.newSplitPane(source, generation = 3)

        assertEquals(1, secondary.id)
        assertEquals(emptyList<CrestTabItem>(), secondary.tabs)
        assertEquals("", secondary.activeTabId)
        assertEquals("-", secondary.activeLanguage)
        assertFalse(secondary.hasTerminalTab)
    }

    @Test
    fun `collapsing a split merges files but never adopts the closing pane's terminal tab`() {
        val primary = pane(hasTerminalTab = true, terminalTabActive = false)
        val closing = EditorPaneState(
            id = 1,
            tabs = listOf(fileB.copy(isModified = false), CrestTabItem(id = "/w/c.kt", title = "c.kt")),
            activeTabId = "/w/c.kt",
            activeLanguage = "kotlin",
            hasTerminalTab = true,
            terminalTabActive = true
        )

        val merged = TerminalTabPlan.mergeClosingPaneIntoPrimary(primary, closing)

        // Existing merge behaviour: deduped by id, primary's active tab kept.
        assertEquals(listOf(fileA, fileB, CrestTabItem(id = "/w/c.kt", title = "c.kt")), merged.tabs)
        assertEquals(fileA.id, merged.activeTabId)
        // Terminal state is the primary's own; the closing pane's active
        // terminal tab does not leak into the surviving pane.
        assertTrue(merged.hasTerminalTab)
        assertFalse(merged.terminalTabActive)
    }

    @Test
    fun `collapsing onto an empty primary inherits the closing file tab, not its terminal`() {
        val primary = EditorPaneState(id = 0)
        val closing = EditorPaneState(
            id = 1,
            tabs = listOf(fileA),
            activeTabId = fileA.id,
            activeLanguage = "kotlin",
            hasTerminalTab = true,
            terminalTabActive = true
        )

        val merged = TerminalTabPlan.mergeClosingPaneIntoPrimary(primary, closing)

        assertEquals(listOf(fileA), merged.tabs)
        assertEquals(fileA.id, merged.activeTabId)
        assertFalse(merged.hasTerminalTab)
        assertFalse(merged.terminalTabActive)
    }
}
