package com.crestide.ui

import com.crestide.ui.components.CrestTabItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the INDEPENDENT terminal tab (per-pane instance).
 *
 * The bug these pin down: "Open Terminal in Tab" used to convert the split
 * panel's terminal into the tab (one shared session, panel <-> tab hosts).
 * The tab must instead be a new instance with its own id/session, coexisting
 * with the panel terminal:
 *  - opening a pane's terminal tab mints a new instance id exactly once;
 *    re-opening/activating reuses it (never replaces its session);
 *  - switching editor <-> terminal keeps the same instance id;
 *  - closing the tab clears only that pane's instance;
 *  - split/collapse copy/merge file tabs only and never move or adopt a
 *    terminal instance;
 *  - persistence sees file tabs only, exactly as before this feature.
 */
class TerminalTabPlanTest {

    private val fileA = CrestTabItem(id = "/w/a.kt", title = "a.kt")
    private val fileB = CrestTabItem(id = "/w/b.kt", title = "b.kt", isModified = true)

    private fun pane(
        tabs: List<CrestTabItem> = listOf(fileA, fileB),
        activeTabId: String = fileA.id,
        terminalTabInstanceId: String? = null,
        terminalTabActive: Boolean = false
    ) = EditorPaneState(
        id = 0,
        tabs = tabs,
        activeTabId = activeTabId,
        activeLanguage = "kotlin",
        terminalTabInstanceId = terminalTabInstanceId,
        terminalTabActive = terminalTabActive
    )

    // ---------------------------------------------------------------- display

    @Test
    fun `terminal tab is appended alongside the file tabs when the pane has an instance`() {
        val opened = pane(terminalTabInstanceId = "terminal-tab-1", terminalTabActive = true)

        assertEquals(
            listOf(fileA, fileB, TerminalTabPlan.terminalTabItem()),
            TerminalTabPlan.displayTabs(opened)
        )
        assertEquals(TerminalTabPlan.TERMINAL_TAB_ID, TerminalTabPlan.displayActiveTabId(opened))
        assertTrue(TerminalTabPlan.isTabShowing(opened))
    }

    @Test
    fun `without an instance the display lists are the file tabs unchanged`() {
        val p = pane()

        assertEquals(p.tabs, TerminalTabPlan.displayTabs(p))
        assertEquals(p.activeTabId, TerminalTabPlan.displayActiveTabId(p))
        assertFalse(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `an inactive terminal tab instance stays in the strip but shows the editor`() {
        val p = pane(terminalTabInstanceId = "terminal-tab-3", terminalTabActive = false)

        assertEquals(p.tabs + TerminalTabPlan.terminalTabItem(), TerminalTabPlan.displayTabs(p))
        assertEquals(p.activeTabId, TerminalTabPlan.displayActiveTabId(p))
        assertFalse(TerminalTabPlan.isTabShowing(p))
    }

    // ------------------------------------------------- create vs reuse (key)

    @Test
    fun `opening creates a new instance id when the pane has none`() {
        val opened = TerminalTabPlan.withTerminalTabOpened(pane(), newInstanceId = "terminal-tab-1")

        assertEquals("terminal-tab-1", opened.terminalTabInstanceId)
        assertTrue(opened.terminalTabActive)
        // File-tab state untouched.
        assertEquals(listOf(fileA, fileB), opened.tabs)
        assertEquals(fileA.id, opened.activeTabId)
    }

    @Test
    fun `re-opening reuses the existing instance instead of replacing it`() {
        val existing = pane(terminalTabInstanceId = "terminal-tab-7", terminalTabActive = false)

        val reopened = TerminalTabPlan.withTerminalTabOpened(existing, newInstanceId = "terminal-tab-99")

        // The previously created instance (and therefore its session) survives.
        assertEquals("terminal-tab-7", reopened.terminalTabInstanceId)
        assertTrue(reopened.terminalTabActive)
    }

    @Test
    fun `activating without an instance does not invent one`() {
        val p = pane()

        val activated = TerminalTabPlan.withTerminalTabActivated(p)

        assertNull(activated.terminalTabInstanceId)
        assertFalse(activated.terminalTabActive)
        assertFalse(TerminalTabPlan.isTabShowing(activated))
    }

    // ------------------------------------------------------------ switching

    @Test
    fun `switching terminal to editor and back keeps the same instance`() {
        val terminal = pane(terminalTabInstanceId = "terminal-tab-5", terminalTabActive = true)

        val editor = TerminalTabPlan.withEditorTabActivated(terminal)
        assertEquals("terminal-tab-5", editor.terminalTabInstanceId)
        assertFalse(editor.terminalTabActive)
        assertFalse(TerminalTabPlan.isTabShowing(editor))
        assertEquals(fileA.id, editor.activeTabId)

        val back = TerminalTabPlan.withTerminalTabActivated(editor)
        assertEquals(terminal, back)
    }

    @Test
    fun `closing the terminal tab clears only the instance`() {
        val opened = pane(terminalTabInstanceId = "terminal-tab-5", terminalTabActive = true)
        val closed = TerminalTabPlan.withTerminalTabClosed(opened)

        assertNull(closed.terminalTabInstanceId)
        assertFalse(closed.terminalTabActive)
        assertEquals(listOf(fileA, fileB), closed.tabs)
        assertEquals(fileA.id, closed.activeTabId)
        assertEquals(closed.tabs, TerminalTabPlan.displayTabs(closed))
    }

    // ----------------------------------------------------------- persistence

    @Test
    fun `persistence projection contains file tabs only, even while terminal tab shows`() {
        val opened = pane(terminalTabInstanceId = "terminal-tab-5", terminalTabActive = true)

        assertEquals(listOf(fileA.id, fileB.id), TerminalTabPlan.persistableTabIds(opened))
        assertEquals(fileA.id, TerminalTabPlan.persistableActiveTabId(opened))
    }

    // ----------------------------------------------------------------- split

    @Test
    fun `splitting a pane whose terminal tab shows copies the file, not the terminal instance`() {
        val source = pane(terminalTabInstanceId = "terminal-tab-5", terminalTabActive = true)

        val secondary = TerminalTabPlan.newSplitPane(source, generation = 7)

        assertEquals(1, secondary.id)
        assertEquals(listOf(fileA), secondary.tabs)
        assertEquals(fileA.id, secondary.activeTabId)
        assertEquals(7, secondary.editorGeneration)
        // No terminal instance is copied or shared with the new pane.
        assertNull(secondary.terminalTabInstanceId)
        assertFalse(secondary.terminalTabActive)
        // Source keeps its instance.
        assertEquals("terminal-tab-5", source.terminalTabInstanceId)
        assertTrue(source.terminalTabActive)
    }

    @Test
    fun `collapsing a split merges files but never adopts the closing pane's terminal instance`() {
        val primary = pane(terminalTabInstanceId = "terminal-tab-1", terminalTabActive = true)
        val closing = EditorPaneState(
            id = 1,
            tabs = listOf(fileB.copy(isModified = false), CrestTabItem(id = "/w/c.kt", title = "c.kt")),
            activeTabId = "/w/c.kt",
            activeLanguage = "kotlin",
            terminalTabInstanceId = "terminal-tab-2",
            terminalTabActive = true
        )

        val merged = TerminalTabPlan.mergeClosingPaneIntoPrimary(primary, closing)

        assertEquals(listOf(fileA, fileB, CrestTabItem(id = "/w/c.kt", title = "c.kt")), merged.tabs)
        assertEquals(fileA.id, merged.activeTabId)
        // Primary's own instance survives; the closing pane's is gone with it.
        assertEquals("terminal-tab-1", merged.terminalTabInstanceId)
        assertTrue(merged.terminalTabActive)
    }

    @Test
    fun `collapsing onto an empty primary inherits the closing file tab, not its terminal instance`() {
        val primary = EditorPaneState(id = 0)
        val closing = EditorPaneState(
            id = 1,
            tabs = listOf(fileA),
            activeTabId = fileA.id,
            activeLanguage = "kotlin",
            terminalTabInstanceId = "terminal-tab-9",
            terminalTabActive = true
        )

        val merged = TerminalTabPlan.mergeClosingPaneIntoPrimary(primary, closing)

        assertEquals(listOf(fileA), merged.tabs)
        assertEquals(fileA.id, merged.activeTabId)
        assertNull(merged.terminalTabInstanceId)
        assertFalse(merged.terminalTabActive)
    }
}
