package com.crestide.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ViewModel-level regression tests for independent terminals.
 *
 * The bug these pin down: "Open Terminal in Tab" used to MOVE the split
 * panel's terminal into the tab (shared session, panel hidden, reopening
 * the panel converted the tab back). The required behaviour:
 *  - the split panel keeps its own terminal/session/header, untouched when
 *    a tab terminal is created, shown, hidden or closed;
 *  - opening a terminal in a tab creates a NEW instance (distinct id, hence
 *    distinct session in `TerminalSessionManager`) and repeated opening
 *    reuses that instance instead of replacing it;
 *  - reopening/hiding the panel never replaces, converts or attaches to a
 *    tab terminal;
 *  - each pane's tab is independent: both can show at once, and closing
 *    one returns (and terminates) only its own instance id.
 *
 * Session objects themselves live in `TerminalSessionManager` keyed by
 * instance id; the ViewModel-level contract tested here is that the ids —
 * and therefore the bindings — are never shared, swapped or clobbered.
 */
class MainViewModelTerminalTabTest {

    private fun pane(viewModel: MainViewModel, id: Int) =
        viewModel.panes.value.first { it.id == id }

    @Test
    fun `openTerminalInTab creates a new instance and leaves the panel visible`() {
        val viewModel = MainViewModel()
        viewModel.setShowTerminal(true)

        val instanceId = viewModel.openTerminalInTab()

        assertTrue(instanceId != null)
        // Panel not hidden, not converted: still shown, still its own host.
        assertTrue(viewModel.showTerminal.value)
        val p = pane(viewModel, 0)
        assertEquals(instanceId, p.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
        // Both terminals are now showing: panel (showTerminal) + tab.
        assertTrue(viewModel.showTerminal.value && TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `openTerminalInTab with the panel hidden creates the tab without showing the panel`() {
        val viewModel = MainViewModel()
        assertFalse(viewModel.showTerminal.value)

        val instanceId = viewModel.openTerminalInTab()

        assertTrue(instanceId != null)
        assertFalse(viewModel.showTerminal.value)
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))
    }

    @Test
    fun `opening the tab terminal again reuses the same instance`() {
        val viewModel = MainViewModel()

        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()
        val third = viewModel.activateTerminalTab(paneId = 0)

        assertEquals(first, second)
        assertEquals(first, third)
        assertEquals(first, pane(viewModel, 0).terminalTabInstanceId)
    }

    @Test
    fun `reopening or hiding the split panel never converts the tab terminal`() {
        val viewModel = MainViewModel()
        val instanceId = viewModel.openTerminalInTab()
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))

        // Reopen the panel (Terminal button behaviour): the tab instance and
        // its active display must be exactly as they were.
        viewModel.setShowTerminal(true)
        var p = pane(viewModel, 0)
        assertTrue(viewModel.showTerminal.value)
        assertEquals(instanceId, p.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))

        // Hide the panel again: still untouched.
        viewModel.setShowTerminal(false)
        p = pane(viewModel, 0)
        assertFalse(viewModel.showTerminal.value)
        assertEquals(instanceId, p.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `closing the tab terminal removes only that instance and leaves the panel alone`() {
        val viewModel = MainViewModel()
        viewModel.setShowTerminal(true)
        val instanceId = viewModel.openTerminalInTab()

        val closedId = viewModel.closeTerminalTab(paneId = 0)

        assertEquals(instanceId, closedId)
        val p = pane(viewModel, 0)
        assertNull(p.terminalTabInstanceId)
        assertFalse(p.terminalTabActive)
        // Panel state untouched by the tab close (its session is a
        // different instance id in the manager).
        assertTrue(viewModel.showTerminal.value)
        // Closing again is a no-op returning null.
        assertNull(viewModel.closeTerminalTab(paneId = 0))
    }

    @Test
    fun `tab close entry points clear the instance`() {
        val viewModel = MainViewModel()
        viewModel.openTerminalInTab()

        viewModel.requestCloseTab(TerminalTabPlan.TERMINAL_TAB_ID, null, paneId = 0)
        assertNull(pane(viewModel, 0).terminalTabInstanceId)

        viewModel.openTerminalInTab()
        viewModel.closeTab(TerminalTabPlan.TERMINAL_TAB_ID, null, paneId = 0)
        assertNull(pane(viewModel, 0).terminalTabInstanceId)
    }

    @Test
    fun `unknown pane operations are no-ops`() {
        val viewModel = MainViewModel()

        assertNull(viewModel.openTerminalInTab(paneId = 99))
        assertNull(viewModel.activateTerminalTab(paneId = 99))
        assertNull(viewModel.closeTerminalTab(paneId = 99))
        assertNull(pane(viewModel, 0).terminalTabInstanceId)
        assertFalse(viewModel.showTerminal.value)
    }

    @Test
    fun `each pane owns a distinct terminal instance and both can show at once`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)

        viewModel.splitEditor()
        assertNull(pane(viewModel, 1).terminalTabInstanceId)

        val paneOneInstance = viewModel.openTerminalInTab(paneId = 1)

        assertTrue(paneZeroInstance != null && paneOneInstance != null)
        assertNotEquals(paneZeroInstance, paneOneInstance)
        // Coexistence: both panes show their own terminal tab simultaneously.
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 1)))
        assertEquals(paneZeroInstance, pane(viewModel, 0).terminalTabInstanceId)
        assertEquals(paneOneInstance, pane(viewModel, 1).terminalTabInstanceId)
    }

    @Test
    fun `closing one pane's terminal tab does not affect the other pane's`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)
        viewModel.splitEditor()
        val paneOneInstance = viewModel.openTerminalInTab(paneId = 1)

        val closedId = viewModel.closeTerminalTab(paneId = 1)

        assertEquals(paneOneInstance, closedId)
        assertNull(pane(viewModel, 1).terminalTabInstanceId)
        // Pane 0's instance and display are exactly as before.
        val p0 = pane(viewModel, 0)
        assertEquals(paneZeroInstance, p0.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p0))
        // Re-activating pane 0 returns its original instance, not pane 1's.
        assertEquals(paneZeroInstance, viewModel.activateTerminalTab(paneId = 0))
    }

    @Test
    fun `splitting a pane hosting a terminal tab does not share its instance`() {
        val viewModel = MainViewModel()
        val instanceId = viewModel.openTerminalInTab()

        viewModel.splitEditor()

        assertEquals(2, viewModel.panes.value.size)
        assertEquals(instanceId, pane(viewModel, 0).terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))
        assertNull(pane(viewModel, 1).terminalTabInstanceId)
        assertFalse(pane(viewModel, 1).terminalTabActive)
    }

    @Test
    fun `collapsing a split keeps the primary instance and drops the closing one with its pane`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)
        viewModel.splitEditor()
        viewModel.openTerminalInTab(paneId = 1)

        viewModel.closeSplitPane(paneId = 1)

        assertEquals(1, viewModel.panes.value.size)
        val p0 = pane(viewModel, 0)
        assertEquals(paneZeroInstance, p0.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p0))
        assertTrue(viewModel.showTerminal.value == false)
    }
}
