package com.crestide.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ViewModel-level regression tests for "Open Terminal in Tab".
 *
 * These pin the wiring that the pure [TerminalTabPlan] tests cannot: the
 * split panel and the terminal tab are mutually exclusive hosts, opening
 * the terminal in a tab hides (but does not recreate) the split panel, and
 * closing the terminal tab goes through the tab-close entry points without
 * touching file tabs. Terminal *sessions* are never created or terminated
 * by any of these calls (that stays with `TerminalSessionManager`), so
 * switching between the panel, the terminal tab and editor tabs re-attaches
 * the same session instead of recreating it.
 */
class MainViewModelTerminalTabTest {

    @Test
    fun `openTerminalInTab activates the tab in the active pane and hides the panel`() {
        val viewModel = MainViewModel()
        viewModel.setShowTerminal(true)

        viewModel.openTerminalInTab()

        val pane = viewModel.panes.value.single()
        assertTrue(pane.hasTerminalTab)
        assertTrue(pane.terminalTabActive)
        assertFalse(viewModel.showTerminal.value)
        assertEquals(
            TerminalTabPlan.TERMINAL_TAB_ID,
            TerminalTabPlan.displayActiveTabId(pane)
        )
        assertEquals(
            TerminalTabPlan.Host.TAB,
            TerminalTabPlan.host(pane, panelVisible = viewModel.showTerminal.value)
        )
    }

    @Test
    fun `showing the split panel deactivates the terminal tab but keeps it in the strip`() {
        val viewModel = MainViewModel()
        viewModel.openTerminalInTab()

        viewModel.setShowTerminal(true)

        val pane = viewModel.panes.value.single()
        assertTrue(viewModel.showTerminal.value)
        assertTrue(pane.hasTerminalTab)
        assertFalse(pane.terminalTabActive)
        // Existing Terminal-button behaviour: the panel is the one host now.
        assertEquals(
            TerminalTabPlan.Host.PANEL,
            TerminalTabPlan.host(pane, panelVisible = viewModel.showTerminal.value)
        )
    }

    @Test
    fun `closing the terminal tab through the tab-close entry points keeps file state`() {
        val viewModel = MainViewModel()
        viewModel.openTerminalInTab()
        val before = viewModel.panes.value.single()

        // Both entry points the tab strip uses must handle the sentinel tab.
        viewModel.requestCloseTab(TerminalTabPlan.TERMINAL_TAB_ID, null, paneId = 0)
        var pane = viewModel.panes.value.single()
        assertFalse(pane.hasTerminalTab)
        assertFalse(pane.terminalTabActive)
        assertEquals(before.tabs, pane.tabs)
        assertEquals(before.activeTabId, pane.activeTabId)

        viewModel.openTerminalInTab()
        viewModel.closeTab(TerminalTabPlan.TERMINAL_TAB_ID, null, paneId = 0)
        pane = viewModel.panes.value.single()
        assertFalse(pane.hasTerminalTab)
        assertFalse(pane.terminalTabActive)
        assertEquals(before.tabs, pane.tabs)
        assertEquals(before.activeTabId, pane.activeTabId)
    }

    @Test
    fun `activating a terminal tab in an unknown pane is a no-op`() {
        val viewModel = MainViewModel()

        viewModel.activateTerminalTab(paneId = 99)
        viewModel.closeTerminalTab(paneId = 99)

        val pane = viewModel.panes.value.single()
        assertFalse(pane.hasTerminalTab)
        assertFalse(pane.terminalTabActive)
    }

    @Test
    fun `splitting a pane hosting the terminal keeps the terminal in the source pane`() {
        val viewModel = MainViewModel()
        viewModel.openTerminalInTab()

        viewModel.splitEditor()

        val panes = viewModel.panes.value
        assertEquals(2, panes.size)
        val primary = panes.first { it.id == 0 }
        val secondary = panes.first { it.id == 1 }
        // Source pane still hosts the (single) terminal; the new split pane
        // is a plain editor pane and does not host a second terminal view.
        assertTrue(primary.hasTerminalTab)
        assertTrue(primary.terminalTabActive)
        assertEquals(TerminalTabPlan.Host.TAB, TerminalTabPlan.host(primary, panelVisible = false))
        assertFalse(secondary.hasTerminalTab)
        assertFalse(secondary.terminalTabActive)
    }

    @Test
    fun `only one pane hosts the terminal at a time`() {
        val viewModel = MainViewModel()
        viewModel.openTerminalInTab()
        viewModel.splitEditor()

        // Opening/activating the terminal in the secondary pane moves the
        // host there; the primary keeps its (now inactive) terminal tab.
        viewModel.activateTerminalTab(paneId = 1)

        val panes = viewModel.panes.value
        assertEquals(1, panes.count { it.terminalTabActive })
        assertTrue(panes.first { it.id == 1 }.terminalTabActive)
        assertTrue(panes.first { it.id == 0 }.hasTerminalTab)
        assertFalse(panes.first { it.id == 0 }.terminalTabActive)
        assertEquals(1, viewModel.activePaneId.value)
    }
}
