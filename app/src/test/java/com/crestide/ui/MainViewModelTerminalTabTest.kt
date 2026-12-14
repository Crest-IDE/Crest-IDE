package com.crestide.ui

import com.crestide.runtime.TerminalSessionManager
import com.crestide.ui.components.CrestTabItem
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ViewModel-level regression tests for independent terminals.
 *
 * The bug these pin down: "Open Terminal in Tab" used to MOVE the split
 * panel's terminal into the tab (shared session, panel hidden, reopening
 * the panel converted the tab back), and a pane could host only one
 * terminal tab addressed by a shared sentinel. The required behaviour:
 *  - the split panel keeps its own terminal/session/header, untouched when
 *    a tab terminal is created, shown, hidden or closed;
 *  - opening a terminal in a tab always creates a NEW instance (distinct
 *    id, hence distinct session in `TerminalSessionManager`); existing
 *    instances in the pane are preserved;
 *  - reopening/hiding the panel never replaces, converts or attaches to a
 *    tab terminal;
 *  - activate/close target the exact instance id; closing the active
 *    instance selects the last remaining one;
 *  - each pane's tabs are independent: both panes can show terminals at
 *    once, and closing one instance returns (and terminates) only its id.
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

        assertNotNull(instanceId)
        // Panel not hidden, not converted: still shown, still its own host.
        assertTrue(viewModel.showTerminal.value)
        val p = pane(viewModel, 0)
        assertEquals(listOf(instanceId), p.terminalTabInstanceIds)
        assertEquals(instanceId, p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
        // Both terminals are now showing: panel (showTerminal) + tab.
        assertTrue(viewModel.showTerminal.value && TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `openTerminalInTab with the panel hidden creates the tab without showing the panel`() {
        val viewModel = MainViewModel()
        assertFalse(viewModel.showTerminal.value)

        val instanceId = viewModel.openTerminalInTab()

        assertNotNull(instanceId)
        assertFalse(viewModel.showTerminal.value)
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))
    }

    @Test
    fun `opening the tab terminal again creates a second independent instance`() {
        val viewModel = MainViewModel()

        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()

        assertNotNull(first)
        assertNotNull(second)
        assertNotEquals(first, second)
        val p = pane(viewModel, 0)
        // First instance preserved (its session is untouched); new one active.
        assertEquals(listOf(first, second), p.terminalTabInstanceIds)
        assertEquals(second, p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `activating a specific instance returns that id and makes it the display`() {
        val viewModel = MainViewModel()
        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()

        val returned = viewModel.activateTerminalTab(paneId = 0, instanceId = first)

        assertEquals(first, returned)
        val p = pane(viewModel, 0)
        assertEquals(listOf(first, second), p.terminalTabInstanceIds)
        assertEquals(first, p.activeTerminalTabInstanceId)
        // The UI routes focus to the returned id, so focus follows the tab.
        assertEquals(first, TerminalTabPlan.displayActiveTabId(p))
    }

    @Test
    fun `activating an unknown instance is a no-op`() {
        val viewModel = MainViewModel()
        val instanceId = viewModel.openTerminalInTab()

        assertNull(viewModel.activateTerminalTab(paneId = 0, instanceId = "terminal-tab-999"))
        assertNull(viewModel.activateTerminalTab(paneId = 0))

        val p = pane(viewModel, 0)
        assertEquals(listOf(instanceId), p.terminalTabInstanceIds)
        assertEquals(instanceId, p.activeTerminalTabInstanceId)
    }

    @Test
    fun `reopening or hiding the split panel never converts the tab terminals`() {
        val viewModel = MainViewModel()
        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))

        // Reopen the panel (Terminal button behaviour): the tab instances
        // and their active display must be exactly as they were.
        viewModel.setShowTerminal(true)
        var p = pane(viewModel, 0)
        assertTrue(viewModel.showTerminal.value)
        assertEquals(listOf(first, second), p.terminalTabInstanceIds)
        assertEquals(second, p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))

        // Hide the panel again: still untouched.
        viewModel.setShowTerminal(false)
        p = pane(viewModel, 0)
        assertFalse(viewModel.showTerminal.value)
        assertEquals(listOf(first, second), p.terminalTabInstanceIds)
        assertEquals(second, p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `closing the active instance removes only it and selects the last remaining`() {
        val viewModel = MainViewModel()
        viewModel.setShowTerminal(true)
        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()

        val closedId = viewModel.closeTerminalTab(paneId = 0, instanceId = second)

        assertEquals(second, closedId)
        val p = pane(viewModel, 0)
        assertEquals(listOf(first), p.terminalTabInstanceIds)
        assertEquals(first, p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
        // Panel state untouched by the tab close (its session is a
        // different instance id in the manager).
        assertTrue(viewModel.showTerminal.value)
        // Closing the same id again is a no-op returning null.
        assertNull(viewModel.closeTerminalTab(paneId = 0, instanceId = second))
    }

    @Test
    fun `closing an inactive instance leaves the active display untouched`() {
        val viewModel = MainViewModel()
        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()

        val closedId = viewModel.closeTerminalTab(paneId = 0, instanceId = first)

        assertEquals(first, closedId)
        val p = pane(viewModel, 0)
        assertEquals(listOf(second), p.terminalTabInstanceIds)
        assertEquals(second, p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `closing the last instance resumes the editor and leaves the panel alone`() {
        val viewModel = MainViewModel()
        viewModel.setShowTerminal(true)
        val instanceId = viewModel.openTerminalInTab()

        val closedId = viewModel.closeTerminalTab(paneId = 0, instanceId = instanceId)

        assertEquals(instanceId, closedId)
        val p = pane(viewModel, 0)
        assertEquals(emptyList<String>(), p.terminalTabInstanceIds)
        assertNull(p.activeTerminalTabInstanceId)
        assertFalse(TerminalTabPlan.isTabShowing(p))
        assertTrue(viewModel.showTerminal.value)
    }

    @Test
    fun `closing an unknown instance is a no-op`() {
        val viewModel = MainViewModel()
        val instanceId = viewModel.openTerminalInTab()

        assertNull(viewModel.closeTerminalTab(paneId = 0, instanceId = "terminal-tab-999"))
        assertNull(viewModel.closeTerminalTab(paneId = 0))

        val p = pane(viewModel, 0)
        assertEquals(listOf(instanceId), p.terminalTabInstanceIds)
        assertEquals(instanceId, p.activeTerminalTabInstanceId)
    }

    @Test
    fun `closing a terminal cleans up its stored title and keeps the other's tab title`() {
        val viewModel = MainViewModel()
        val first = viewModel.openTerminalInTab()!!
        val second = viewModel.openTerminalInTab()!!
        TerminalSessionManager.recordSessionTitle(first, "vim — a.kt")
        TerminalSessionManager.recordSessionTitle(second, "htop")
        try {
            assertEquals("htop", TerminalSessionManager.sessionTitles.value[second])

            val closedId = viewModel.closeTerminalTab(paneId = 0, instanceId = second)

            assertEquals(second, closedId)
            // The VM close terminates only that instance, so only its
            // title entry is cleaned up; the other's survives untouched.
            assertFalse(second in TerminalSessionManager.sessionTitles.value)
            assertEquals("vim — a.kt", TerminalSessionManager.sessionTitles.value[first])
            // Display: the closed tab (and its title) are gone; the
            // remaining tab shows its own title and is now active.
            val p = pane(viewModel, 0)
            assertEquals(first, p.activeTerminalTabInstanceId)
            assertEquals(
                listOf(CrestTabItem(id = first, title = "vim — a.kt")),
                TerminalTabPlan.displayTabs(p, TerminalSessionManager.sessionTitles.value)
            )
        } finally {
            TerminalSessionManager.terminateSession(first)
            TerminalSessionManager.terminateSession(second)
        }
    }

    @Test
    fun `tab close entry points clear only the targeted instance`() {
        val viewModel = MainViewModel()
        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()

        viewModel.requestCloseTab(first!!, null, paneId = 0)
        var p = pane(viewModel, 0)
        assertEquals(listOf(second), p.terminalTabInstanceIds)
        assertEquals(second, p.activeTerminalTabInstanceId)

        viewModel.closeTab(second!!, null, paneId = 0)
        p = pane(viewModel, 0)
        assertEquals(emptyList<String>(), p.terminalTabInstanceIds)
        assertNull(p.activeTerminalTabInstanceId)

        // A stale/unknown terminal tab id closes nothing.
        viewModel.closeTab("terminal-tab-999", null, paneId = 0)
        assertEquals(emptyList<String>(), pane(viewModel, 0).terminalTabInstanceIds)
    }

    @Test
    fun `unknown pane operations are no-ops`() {
        val viewModel = MainViewModel()

        assertNull(viewModel.openTerminalInTab(paneId = 99))
        assertNull(viewModel.activateTerminalTab(paneId = 99, instanceId = "terminal-tab-1"))
        assertNull(viewModel.closeTerminalTab(paneId = 99, instanceId = "terminal-tab-1"))
        assertEquals(emptyList<String>(), pane(viewModel, 0).terminalTabInstanceIds)
        assertNull(pane(viewModel, 0).activeTerminalTabInstanceId)
        assertFalse(viewModel.showTerminal.value)
    }

    @Test
    fun `each pane owns distinct terminal instances and both can show at once`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)

        viewModel.splitEditor()
        // Splitting while pane 0's terminal is active already minted pane 1's
        // own independent instance (distinct from pane 0's).
        val splitMintedInstance = pane(viewModel, 1).activeTerminalTabInstanceId
        assertNotNull(splitMintedInstance)
        assertNotEquals(paneZeroInstance, splitMintedInstance)
        assertEquals(listOf(splitMintedInstance), pane(viewModel, 1).terminalTabInstanceIds)

        // Opening in pane 1 always creates a fresh instance; the
        // split-minted one is preserved behind it.
        val paneOneInstance = viewModel.openTerminalInTab(paneId = 1)
        assertNotNull(paneOneInstance)
        assertNotEquals(paneZeroInstance, paneOneInstance)
        assertNotEquals(splitMintedInstance, paneOneInstance)
        assertEquals(
            listOf(splitMintedInstance, paneOneInstance),
            pane(viewModel, 1).terminalTabInstanceIds
        )
        assertEquals(paneOneInstance, pane(viewModel, 1).activeTerminalTabInstanceId)

        // Coexistence: both panes show their own terminal tab simultaneously.
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 1)))
        assertEquals(listOf(paneZeroInstance), pane(viewModel, 0).terminalTabInstanceIds)
        assertEquals(paneZeroInstance, pane(viewModel, 0).activeTerminalTabInstanceId)
    }

    @Test
    fun `closing one pane's terminal instance does not affect the other pane's`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)
        viewModel.splitEditor()
        val splitMintedInstance = pane(viewModel, 1).activeTerminalTabInstanceId
        assertNotNull(splitMintedInstance)

        val closedId = viewModel.closeTerminalTab(paneId = 1, instanceId = splitMintedInstance!!)

        assertEquals(splitMintedInstance, closedId)
        // Pane 1 held no files, so losing its last terminal leaves it
        // genuinely empty and it collapses (existing empty-secondary behaviour).
        assertEquals(1, viewModel.panes.value.size)
        // Pane 0's instances and display are exactly as before.
        val p0 = pane(viewModel, 0)
        assertEquals(listOf(paneZeroInstance), p0.terminalTabInstanceIds)
        assertTrue(TerminalTabPlan.isTabShowing(p0))
        // Re-activating pane 0 returns its original instance, not pane 1's.
        assertEquals(
            paneZeroInstance,
            viewModel.activateTerminalTab(paneId = 0, instanceId = paneZeroInstance!!)
        )
    }

    @Test
    fun `splitting a pane hosting terminal tabs does not share its instances`() {
        val viewModel = MainViewModel()
        val first = viewModel.openTerminalInTab()
        val second = viewModel.openTerminalInTab()

        viewModel.splitEditor()

        assertEquals(2, viewModel.panes.value.size)
        assertEquals(listOf(first, second), pane(viewModel, 0).terminalTabInstanceIds)
        assertEquals(second, pane(viewModel, 0).activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(pane(viewModel, 0)))
        // The new pane mirrors the active terminal display with its own NEW
        // independent instance — distinct id, hence a distinct session.
        val secondary = pane(viewModel, 1)
        assertEquals(1, secondary.terminalTabInstanceIds.size)
        val secondaryInstance = secondary.activeTerminalTabInstanceId
        assertNotNull(secondaryInstance)
        assertNotEquals(first, secondaryInstance)
        assertNotEquals(second, secondaryInstance)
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
        assertEquals(1, secondary.terminalTabInstanceIds.size)
        assertNotNull(secondary.activeTerminalTabInstanceId)
        assertNotEquals(sourceInstance, secondary.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(secondary))
        // Source untouched.
        assertEquals(listOf(sourceInstance), pane(viewModel, 0).terminalTabInstanceIds)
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
                    terminalTabInstanceIds = listOf("terminal-tab-1", "terminal-tab-2"),
                    activeTerminalTabInstanceId = null
                )
            )
        )
        viewModel.setActivePane(0)

        viewModel.splitEditor()

        assertEquals(2, viewModel.panes.value.size)
        val secondary = pane(viewModel, 1)
        assertEquals(emptyList<String>(), secondary.terminalTabInstanceIds)
        assertNull(secondary.activeTerminalTabInstanceId)
        // Existing file-copy behaviour preserved.
        assertEquals(listOf(fileA), secondary.tabs)
        assertEquals(fileA.id, secondary.activeTabId)
    }

    @Test
    fun `already-split splitEditor only toggles focus and creates no new terminal`() {
        val viewModel = MainViewModel()
        val sourceInstance = viewModel.openTerminalInTab()
        viewModel.splitEditor()
        val secondaryInstance = pane(viewModel, 1).activeTerminalTabInstanceId
        assertNotNull(secondaryInstance)
        assertEquals(1, viewModel.activePaneId.value)

        viewModel.splitEditor()

        // Focus toggled to the other pane; no third pane, no new instance.
        assertEquals(2, viewModel.panes.value.size)
        assertEquals(0, viewModel.activePaneId.value)
        assertEquals(listOf(sourceInstance), pane(viewModel, 0).terminalTabInstanceIds)
        assertEquals(listOf(secondaryInstance), pane(viewModel, 1).terminalTabInstanceIds)
    }

    @Test
    fun `collapsing a split keeps the primary instances and drops all closing pane instances`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)
        viewModel.splitEditor()
        // Pane 1 now has the split-minted instance plus a fresh one.
        viewModel.openTerminalInTab(paneId = 1)
        assertEquals(2, pane(viewModel, 1).terminalTabInstanceIds.size)

        viewModel.closeSplitPane(paneId = 1)

        assertEquals(1, viewModel.panes.value.size)
        val p0 = pane(viewModel, 0)
        assertEquals(listOf(paneZeroInstance), p0.terminalTabInstanceIds)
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
    fun `default pane carries no terminal instances`() {
        val viewModel = MainViewModel()

        val p = pane(viewModel, 0)
        assertEquals(emptyList<String>(), p.terminalTabInstanceIds)
        assertNull(p.activeTerminalTabInstanceId)
        assertEquals(emptyList<String>(), TerminalTabPlan.persistableTabIds(p))
    }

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
                    terminalTabInstanceIds = listOf("terminal-tab-1"),
                    activeTerminalTabInstanceId = null
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 0)

        val p = pane(viewModel, 0)
        assertEquals(emptyList<CrestTabItem>(), p.tabs)
        assertEquals("", p.activeTabId)
        // Same instances (sessions untouched), now the active display.
        assertEquals(listOf("terminal-tab-1"), p.terminalTabInstanceIds)
        assertEquals("terminal-tab-1", p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
        assertEquals("terminal-tab-1", TerminalTabPlan.displayActiveTabId(p))
    }

    @Test
    fun `closing last file with multiple terminals activates the last instance`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(
                    id = 0,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    activeLanguage = "kotlin",
                    terminalTabInstanceIds = listOf("terminal-tab-1", "terminal-tab-2"),
                    activeTerminalTabInstanceId = "terminal-tab-1"
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 0)

        val p = pane(viewModel, 0)
        assertEquals(emptyList<CrestTabItem>(), p.tabs)
        assertEquals(listOf("terminal-tab-1", "terminal-tab-2"), p.terminalTabInstanceIds)
        assertEquals("terminal-tab-2", p.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p))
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
        assertEquals(emptyList<String>(), p.terminalTabInstanceIds)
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
                    terminalTabInstanceIds = listOf("terminal-tab-2"),
                    activeTerminalTabInstanceId = null
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 1)

        // No collapse, no termination of the instances: pane stays, terminal shows.
        assertEquals(2, viewModel.panes.value.size)
        val p1 = pane(viewModel, 1)
        assertEquals(emptyList<CrestTabItem>(), p1.tabs)
        assertEquals(listOf("terminal-tab-2"), p1.terminalTabInstanceIds)
        assertEquals("terminal-tab-2", p1.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p1))
        // Primary pane untouched.
        val p0 = pane(viewModel, 0)
        assertEquals(listOf(fileB), p0.tabs)
        assertEquals(fileB.id, p0.activeTabId)
    }

    @Test
    fun `closing last file in secondary pane with multiple terminals activates the last and keeps the pane`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(id = 0, tabs = listOf(fileB), activeTabId = fileB.id),
                EditorPaneState(
                    id = 1,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    activeLanguage = "kotlin",
                    terminalTabInstanceIds = listOf("terminal-tab-2", "terminal-tab-3"),
                    activeTerminalTabInstanceId = null
                )
            )
        )

        viewModel.closeTab(fileA.id, null, paneId = 1)

        assertEquals(2, viewModel.panes.value.size)
        val p1 = pane(viewModel, 1)
        assertEquals(emptyList<CrestTabItem>(), p1.tabs)
        assertEquals(listOf("terminal-tab-2", "terminal-tab-3"), p1.terminalTabInstanceIds)
        assertEquals("terminal-tab-3", p1.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p1))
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

        val closedId = viewModel.closeTerminalTab(paneId = 1, instanceId = instanceId!!)

        assertEquals(instanceId, closedId)
        // Genuinely empty secondary (no files, no terminals) collapses.
        assertEquals(1, viewModel.panes.value.size)
        assertEquals(emptyList<String>(), pane(viewModel, 0).terminalTabInstanceIds)
    }

    @Test
    fun `closing active terminal in an empty secondary with another remaining keeps the pane`() {
        val viewModel = MainViewModel()
        viewModel.splitEditor()
        val first = viewModel.openTerminalInTab(paneId = 1)
        val second = viewModel.openTerminalInTab(paneId = 1)

        val closedId = viewModel.closeTerminalTab(paneId = 1, instanceId = second!!)

        assertEquals(second, closedId)
        // The remaining instance keeps the genuinely-empty pane alive.
        assertEquals(2, viewModel.panes.value.size)
        val p1 = pane(viewModel, 1)
        assertEquals(listOf(first), p1.terminalTabInstanceIds)
        assertEquals(first, p1.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(p1))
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
                    terminalTabInstanceIds = listOf("terminal-tab-3", "terminal-tab-4"),
                    activeTerminalTabInstanceId = "terminal-tab-3"
                )
            )
        )

        val closedId = viewModel.closeTerminalTab(paneId = 1, instanceId = "terminal-tab-4")

        assertEquals("terminal-tab-4", closedId)
        assertEquals(2, viewModel.panes.value.size)
        val p1 = pane(viewModel, 1)
        assertEquals(listOf("terminal-tab-3"), p1.terminalTabInstanceIds)
        assertEquals("terminal-tab-3", p1.activeTerminalTabInstanceId)
        assertEquals(listOf(fileA), p1.tabs)
        assertEquals(fileA.id, p1.activeTabId)
    }

    @Test
    fun `closing the only terminal in a secondary pane with files resumes its editor`() {
        val viewModel = MainViewModel()
        seedPanes(
            viewModel,
            listOf(
                EditorPaneState(id = 0, tabs = listOf(fileB), activeTabId = fileB.id),
                EditorPaneState(
                    id = 1,
                    tabs = listOf(fileA),
                    activeTabId = fileA.id,
                    terminalTabInstanceIds = listOf("terminal-tab-3"),
                    activeTerminalTabInstanceId = "terminal-tab-3"
                )
            )
        )

        val closedId = viewModel.closeTerminalTab(paneId = 1, instanceId = "terminal-tab-3")

        assertEquals("terminal-tab-3", closedId)
        assertEquals(2, viewModel.panes.value.size)
        val p1 = pane(viewModel, 1)
        assertEquals(emptyList<String>(), p1.terminalTabInstanceIds)
        assertNull(p1.activeTerminalTabInstanceId)
        assertEquals(listOf(fileA), p1.tabs)
        assertEquals(fileA.id, p1.activeTabId)
    }

    @Test
    fun `explicit split close still removes the secondary pane and all its terminal instances`() {
        val viewModel = MainViewModel()
        val paneZeroInstance = viewModel.openTerminalInTab(paneId = 0)
        viewModel.splitEditor()
        viewModel.openTerminalInTab(paneId = 1)
        viewModel.openTerminalInTab(paneId = 1)
        assertEquals(3, pane(viewModel, 1).terminalTabInstanceIds.size)

        // Explicit closeSplitPane (sash X): unchanged by the file-close guard.
        viewModel.closeSplitPane(paneId = 1)

        assertEquals(1, viewModel.panes.value.size)
        val p0 = pane(viewModel, 0)
        assertEquals(listOf(paneZeroInstance), p0.terminalTabInstanceIds)
        assertTrue(TerminalTabPlan.isTabShowing(p0))
    }
}
