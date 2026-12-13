package com.crestide.ui

import com.crestide.ui.components.CrestTabItem
import kotlinx.coroutines.flow.MutableStateFlow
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
        // Splitting while pane 0's terminal is active already minted pane 1's
        // own independent instance (distinct from pane 0's).
        val splitMintedInstance = pane(viewModel, 1).terminalTabInstanceId
        assertTrue(splitMintedInstance != null)
        assertNotEquals(paneZeroInstance, splitMintedInstance)

        val paneOneInstance = viewModel.openTerminalInTab(paneId = 1)
        // Re-opening reuses the split-minted instance instead of replacing it.
        assertEquals(splitMintedInstance, paneOneInstance)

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
        // Pane 1 held no files, so losing its terminal leaves it genuinely
        // empty and it collapses (existing empty-secondary behaviour).
        assertEquals(1, viewModel.panes.value.size)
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
        // The new pane mirrors the active terminal display with its own NEW
        // independent instance — distinct id, hence a distinct session.
        val secondary = pane(viewModel, 1)
        assertTrue(secondary.terminalTabInstanceId != null)
        assertNotEquals(instanceId, secondary.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(secondary))
    }

    @Test
    fun `splitting a terminal-only pane gives the secondary its own active terminal`() {
        val viewModel = MainViewModel()
        val sourceInstance = viewModel.openTerminalInTab(paneId = 0)
        assertTrue(pane(viewModel, 0).tabs.isEmpty())
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))

        viewModel.splitEditor()

        assertEquals(2, viewModel.panes.value.size)
        val secondary = pane(viewModel, 1)
        assertEquals(emptyList<CrestTabItem>(), secondary.tabs)
        assertTrue(secondary.terminalTabInstanceId != null)
        assertNotEquals(sourceInstance, secondary.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(secondary))
        // Source untouched.
        assertEquals(sourceInstance, pane(viewModel, 0).terminalTabInstanceId)
    }

    @Test
    fun `splitting with an inactive terminal tab does not clone it`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(
                    id = 0,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    activeLanguage = "kotlin",
                    terminalTabInstanceId = "terminal-tab-1",
                    terminalTabActive = false
                )
            )
        )
        viewModel.setActivePane(0)

        viewModel.splitEditor()

        assertEquals(2, viewModel.panes.value.size)
        val secondary = pane(viewModel, 1)
        assertNull(secondary.terminalTabInstanceId)
        assertFalse(secondary.terminalTabActive)
        // Existing file-copy behaviour preserved.
        assertEquals(listOf(fileA), secondary.tabs)
        assertEquals(fileA.id, secondary.activeTabId)
    }

    @Test
    fun `already-split splitEditor only toggles focus and creates no new terminal`() {
        val viewModel = MainViewModel()
        val sourceInstance = viewModel.openTerminalInTab()
        viewModel.splitEditor()
        val secondaryInstance = pane(viewModel, 1).terminalTabInstanceId
        assertTrue(secondaryInstance != null)
        assertEquals(1, viewModel.activePaneId.value)

        viewModel.splitEditor()

        // Focus toggled to the other pane; no third pane, no new instance.
        assertEquals(2, viewModel.panes.value.size)
        assertEquals(0, viewModel.activePaneId.value)
        assertEquals(sourceInstance, pane(viewModel, 0).terminalTabInstanceId)
        assertEquals(secondaryInstance, pane(viewModel, 1).terminalTabInstanceId)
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

    // ------------------------------------------- last-file-close lifecycle

    /**
     * Seeds pane state directly (no public synchronous API sets file tabs,
     * and `openFile` needs a Main dispatcher). Pane state is the unit under
     * test for close successors; bridge calls in `closeTab` are null-safe.
     */
    @Suppress("UNCHECKED_CAST")
    private fun seedPanes(viewModel: MainViewModel, panes: List<EditorPaneState>) {
        val field = MainViewModel::class.java.getDeclaredField("_panes")
        field.isAccessible = true
        (field.get(viewModel) as MutableStateFlow<List<EditorPaneState>>).value = panes
    }

    private val fileA = CrestTabItem(id = "/w/a.kt", title = "a.kt")
    private val fileB = CrestTabItem(id = "/w/b.kt", title = "b.kt")

    @Test
    fun `closing last file in single pane activates inactive terminal tab instead of empty placeholder`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(
                    id = 0,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    activeLanguage = "kotlin",
                    terminalTabInstanceId = "terminal-tab-1",
                    terminalTabActive = false
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 0)

        val p = pane(viewModel, 0)
        assertEquals(emptyList<CrestTabItem>(), p.tabs)
        assertEquals("", p.activeTabId)
        // Same instance (session untouched), now the active display.
        assertEquals("terminal-tab-1", p.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
        assertEquals(
            TerminalTabPlan.TERMINAL_TAB_ID,
            TerminalTabPlan.displayActiveTabId(p)
        )
    }

    @Test
    fun `closing last file without a terminal leaves the pane empty as before`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(
                    id = 0,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    activeLanguage = "kotlin"
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 0)

        val p = pane(viewModel, 0)
        assertEquals(emptyList<CrestTabItem>(), p.tabs)
        assertEquals("", p.activeTabId)
        assertNull(p.terminalTabInstanceId)
        assertFalse(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `closing last file in secondary pane keeps pane and activates its terminal instead of collapsing`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(
                    id = 0,
                    tabs = listOf(fileB),
                    activeTabId = fileB.id,
                    activeLanguage = "kotlin"
                ),
                EditorPaneState(
                    id = 1,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    activeLanguage = "kotlin",
                    terminalTabInstanceId = "terminal-tab-2",
                    terminalTabActive = false
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 1)

        // No collapse, no termination of the instance: pane stays, terminal shows.
        assertEquals(2, viewModel.panes.value.size)
        val p1 = pane(viewModel, 1)
        assertEquals(emptyList<CrestTabItem>(), p1.tabs)
        assertEquals("terminal-tab-2", p1.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p1))
        // Primary pane untouched.
        val p0 = pane(viewModel, 0)
        assertEquals(listOf(fileB), p0.tabs)
        assertEquals(fileB.id, p0.activeTabId)
    }

    @Test
    fun `closing last file in secondary pane without a terminal still collapses as before`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(
                    id = 0,
                    tabs = listOf(fileB),
                    activeTabId = fileB.id,
                    activeLanguage = "kotlin"
                ),
                EditorPaneState(
                    id = 1,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    activeLanguage = "kotlin"
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 1)

        assertEquals(1, viewModel.panes.value.size)
        assertEquals(listOf(fileB), pane(viewModel, 0).tabs)
    }

    @Test
    fun `closing terminal tab in an empty secondary pane collapses that pane`() {
        val viewModel = MainViewModel()
        viewModel.splitEditor()
        val instanceId = viewModel.openTerminalInTab(paneId = 1)
        assertEquals(2, viewModel.panes.value.size)
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 1)))

        val closedId = viewModel.closeTerminalTab(paneId = 1)

        assertEquals(instanceId, closedId)
        // Genuinely empty secondary (no files, no terminal) collapses.
        assertEquals(1, viewModel.panes.value.size)
        assertNull(pane(viewModel, 0).terminalTabInstanceId)
    }

    @Test
    fun `closing terminal tab in a secondary pane with files does not collapse it`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(id = 0, tabs = listOf(fileB), activeTabId = fileB.id),
                EditorPaneState(
                    id = 1,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    terminalTabInstanceId = "terminal-tab-3",
                    terminalTabActive = true
                )
            )
        )

        val closedId = viewModel.closeTerminalTab(paneId = 1)

        assertEquals("terminal-tab-3", closedId)
        assertEquals(2, viewModel.panes.value.size)
        val p1 = pane(viewModel, 1)
        assertNull(p1.terminalTabInstanceId)
        assertEquals(listOf(fileA), p1.tabs)
        assertEquals(fileA.id, p1.activeTabId)
    }

    @Test
    fun `explicit split close still removes the secondary pane and its terminal instance`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)
        viewModel.splitEditor()
        viewModel.openTerminalInTab(paneId = 1)

        // Explicit closeSplitPane (sash X): unchanged by the file-close guard.
        viewModel.closeSplitPane(paneId = 1)

        assertEquals(1, viewModel.panes.value.size)
        val p0 = pane(viewModel, 0)
        assertEquals(paneZeroInstance, p0.terminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p0))
    }
}
