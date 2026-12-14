package com.crestide.ui

import com.crestide.ui.components.CrestTabItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the INDEPENDENT terminal tabs (per-pane instances).
 *
 * The bug these pin down: "Open Terminal in Tab" used to convert the split
 * panel's terminal into the tab (one shared session, panel <-> tab hosts),
 * and a pane could only ever host ONE terminal tab, addressed by a shared
 * sentinel id. The required behaviour:
 *  - a pane hosts any number of terminal tabs, each with its own instance
 *    id/session, coexisting with the panel terminal;
 *  - creating a terminal tab always mints a NEW instance (existing ones
 *    are preserved, never reused/replaced);
 *  - the display tab id IS the instance id, so select/close target the
 *    exact instance;
 *  - closing the active instance selects the last remaining one, or
 *    resumes the editor when none remain;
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
        terminalTabInstanceIds: List<String> = emptyList(),
        activeTerminalTabInstanceId: String? = null
    ) = EditorPaneState(
        id = 0,
        tabs = tabs,
        activeTabId = activeTabId,
        activeLanguage = "kotlin",
        terminalTabInstanceIds = terminalTabInstanceIds,
        activeTerminalTabInstanceId = activeTerminalTabInstanceId
    )

    // ---------------------------------------------------------------- display

    @Test
    fun `terminal tabs are appended alongside the file tabs, one item per instance`() {
        val opened = pane(
            terminalTabInstanceIds = listOf("terminal-tab-1", "terminal-tab-2"),
            activeTerminalTabInstanceId = "terminal-tab-2"
        )

        assertEquals(
            listOf(
                fileA, fileB,
                TerminalTabPlan.terminalTabItem("terminal-tab-1"),
                TerminalTabPlan.terminalTabItem("terminal-tab-2")
            ),
            TerminalTabPlan.displayTabs(opened)
        )
        // Display ids are the instance ids themselves: distinct per tab.
        assertEquals(
            listOf("terminal-tab-1", "terminal-tab-2"),
            TerminalTabPlan.displayTabs(opened).drop(2).map { it.id }
        )
        assertEquals("terminal-tab-2", TerminalTabPlan.displayActiveTabId(opened))
        assertTrue(TerminalTabPlan.isTabShowing(opened))
    }

    @Test
    fun `without instances the display lists are the file tabs unchanged`() {
        val p = pane()

        assertEquals(p.tabs, TerminalTabPlan.displayTabs(p))
        assertEquals(p.activeTabId, TerminalTabPlan.displayActiveTabId(p))
        assertFalse(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `inactive terminal instances stay in the strip but show the editor`() {
        val p = pane(
            terminalTabInstanceIds = listOf("terminal-tab-3"),
            activeTerminalTabInstanceId = null
        )

        assertEquals(
            p.tabs + TerminalTabPlan.terminalTabItem("terminal-tab-3"),
            TerminalTabPlan.displayTabs(p)
        )
        assertEquals(p.activeTabId, TerminalTabPlan.displayActiveTabId(p))
        assertFalse(TerminalTabPlan.isTabShowing(p))
    }

    @Test
    fun `isTerminalTabId matches instance ids only`() {
        assertTrue(TerminalTabPlan.isTerminalTabId("terminal-tab-1"))
        assertTrue(TerminalTabPlan.isTerminalTabId("terminal-tab-42"))
        assertFalse(TerminalTabPlan.isTerminalTabId("/w/a.kt"))
        assertFalse(TerminalTabPlan.isTerminalTabId("panel"))
        assertFalse(TerminalTabPlan.isTerminalTabId("crest://terminal"))
    }

    // ------------------------------------------------------------- create

    @Test
    fun `creating appends a new instance and makes it active`() {
        val opened = TerminalTabPlan.withTerminalTabCreated(pane(), newInstanceId = "terminal-tab-1")

        assertEquals(listOf("terminal-tab-1"), opened.terminalTabInstanceIds)
        assertEquals("terminal-tab-1", opened.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(opened))
        // File-tab state untouched.
        assertEquals(listOf(fileA, fileB), opened.tabs)
        assertEquals(fileA.id, opened.activeTabId)
    }

    @Test
    fun `creating again appends another instance instead of reusing the existing one`() {
        val existing = pane(
            terminalTabInstanceIds = listOf("terminal-tab-7"),
            activeTerminalTabInstanceId = null
        )

        val created = TerminalTabPlan.withTerminalTabCreated(existing, newInstanceId = "terminal-tab-99")

        // The previously created instance (and therefore its session) survives.
        assertEquals(listOf("terminal-tab-7", "terminal-tab-99"), created.terminalTabInstanceIds)
        assertEquals("terminal-tab-99", created.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(created))
    }

    // ------------------------------------------------------------ switching

    @Test
    fun `activating a specific instance switches the display and keeps the list`() {
        val p = pane(
            terminalTabInstanceIds = listOf("terminal-tab-1", "terminal-tab-2"),
            activeTerminalTabInstanceId = "terminal-tab-2"
        )

        val activated = TerminalTabPlan.withTerminalTabActivated(p, "terminal-tab-1")

        assertEquals(listOf("terminal-tab-1", "terminal-tab-2"), activated.terminalTabInstanceIds)
        assertEquals("terminal-tab-1", activated.activeTerminalTabInstanceId)
        assertEquals("terminal-tab-1", TerminalTabPlan.displayActiveTabId(activated))
    }

    @Test
    fun `activating an unknown instance is a no-op`() {
        val p = pane(
            terminalTabInstanceIds = listOf("terminal-tab-1"),
            activeTerminalTabInstanceId = "terminal-tab-1"
        )

        val activated = TerminalTabPlan.withTerminalTabActivated(p, "terminal-tab-999")

        assertEquals(p, activated)

        val noTerminal = TerminalTabPlan.withTerminalTabActivated(pane(), "terminal-tab-999")
        assertEquals(emptyList<String>(), noTerminal.terminalTabInstanceIds)
        assertNull(noTerminal.activeTerminalTabInstanceId)
        assertFalse(TerminalTabPlan.isTabShowing(noTerminal))
    }

    @Test
    fun `switching terminal to editor and back keeps the same instances`() {
        val terminal = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5", "terminal-tab-6"),
            activeTerminalTabInstanceId = "terminal-tab-5"
        )

        val editor = TerminalTabPlan.withEditorTabActivated(terminal)
        assertEquals(listOf("terminal-tab-5", "terminal-tab-6"), editor.terminalTabInstanceIds)
        assertNull(editor.activeTerminalTabInstanceId)
        assertFalse(TerminalTabPlan.isTabShowing(editor))
        assertEquals(fileA.id, editor.activeTabId)

        val back = TerminalTabPlan.withTerminalTabActivated(editor, "terminal-tab-5")
        assertEquals(terminal, back)
    }

    // --------------------------------------------------------------- closing

    @Test
    fun `closing the active instance selects the last remaining instance`() {
        val opened = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5", "terminal-tab-6"),
            activeTerminalTabInstanceId = "terminal-tab-6"
        )

        val closed = TerminalTabPlan.withTerminalTabClosed(opened, "terminal-tab-6")

        assertEquals(listOf("terminal-tab-5"), closed.terminalTabInstanceIds)
        assertEquals("terminal-tab-5", closed.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(closed))
        assertEquals(listOf(fileA, fileB), closed.tabs)
        assertEquals(fileA.id, closed.activeTabId)
        assertEquals(closed.tabs + TerminalTabPlan.terminalTabItem("terminal-tab-5"),
            TerminalTabPlan.displayTabs(closed))
    }

    @Test
    fun `closing an inactive instance leaves the active display untouched`() {
        val opened = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5", "terminal-tab-6"),
            activeTerminalTabInstanceId = "terminal-tab-6"
        )

        val closed = TerminalTabPlan.withTerminalTabClosed(opened, "terminal-tab-5")

        assertEquals(listOf("terminal-tab-6"), closed.terminalTabInstanceIds)
        assertEquals("terminal-tab-6", closed.activeTerminalTabInstanceId)
    }

    @Test
    fun `closing the only instance resumes the editor display`() {
        val opened = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5"),
            activeTerminalTabInstanceId = "terminal-tab-5"
        )

        val closed = TerminalTabPlan.withTerminalTabClosed(opened, "terminal-tab-5")

        assertEquals(emptyList<String>(), closed.terminalTabInstanceIds)
        assertNull(closed.activeTerminalTabInstanceId)
        assertFalse(TerminalTabPlan.isTabShowing(closed))
        assertEquals(listOf(fileA, fileB), closed.tabs)
        assertEquals(fileA.id, closed.activeTabId)
        assertEquals(closed.tabs, TerminalTabPlan.displayTabs(closed))
    }

    @Test
    fun `closing an unknown instance is a no-op`() {
        val opened = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5"),
            activeTerminalTabInstanceId = "terminal-tab-5"
        )

        assertEquals(opened, TerminalTabPlan.withTerminalTabClosed(opened, "terminal-tab-999"))
    }

    // ----------------------------------------------------------- persistence

    @Test
    fun `persistence projection contains file tabs only, even while terminal tabs show`() {
        val opened = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5", "terminal-tab-6"),
            activeTerminalTabInstanceId = "terminal-tab-6"
        )

        assertEquals(listOf(fileA.id, fileB.id), TerminalTabPlan.persistableTabIds(opened))
        assertEquals(fileA.id, TerminalTabPlan.persistableActiveTabId(opened))
    }

    // ----------------------------------------------------------------- split

    @Test
    fun `splitting a pane whose terminal tab shows copies the file and mints a new terminal instance`() {
        val source = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5", "terminal-tab-55"),
            activeTerminalTabInstanceId = "terminal-tab-55"
        )

        val secondary = TerminalTabPlan.newSplitPane(
            source, generation = 7, newTerminalInstanceId = "terminal-tab-6"
        )

        assertEquals(1, secondary.id)
        assertEquals(listOf(fileA), secondary.tabs)
        assertEquals(fileA.id, secondary.activeTabId)
        assertEquals(7, secondary.editorGeneration)
        // Mirrored display, but a NEW independent instance — never a source id.
        assertEquals(listOf("terminal-tab-6"), secondary.terminalTabInstanceIds)
        assertEquals("terminal-tab-6", secondary.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(secondary))
        // Source keeps its own instances untouched.
        assertEquals(listOf("terminal-tab-5", "terminal-tab-55"), source.terminalTabInstanceIds)
        assertEquals("terminal-tab-55", source.activeTerminalTabInstanceId)
    }

    @Test
    fun `splitting a terminal-only pane creates a secondary with its own active terminal`() {
        val source = pane(
            tabs = emptyList(),
            activeTabId = "",
            terminalTabInstanceIds = listOf("terminal-tab-5"),
            activeTerminalTabInstanceId = "terminal-tab-5"
        )

        val secondary = TerminalTabPlan.newSplitPane(
            source, generation = 7, newTerminalInstanceId = "terminal-tab-6"
        )

        assertEquals(emptyList<CrestTabItem>(), secondary.tabs)
        assertEquals("", secondary.activeTabId)
        assertEquals(listOf("terminal-tab-6"), secondary.terminalTabInstanceIds)
        assertTrue(TerminalTabPlan.isTabShowing(secondary))
    }

    @Test
    fun `splitting does not clone an inactive or absent terminal tab`() {
        val inactiveSource = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5"),
            activeTerminalTabInstanceId = null
        )
        val noTerminalSource = pane()

        val fromInactive = TerminalTabPlan.newSplitPane(
            inactiveSource, generation = 7, newTerminalInstanceId = "terminal-tab-6"
        )
        assertEquals(emptyList<String>(), fromInactive.terminalTabInstanceIds)
        assertNull(fromInactive.activeTerminalTabInstanceId)
        assertEquals(listOf(fileA), fromInactive.tabs)

        val fromNone = TerminalTabPlan.newSplitPane(
            noTerminalSource, generation = 7, newTerminalInstanceId = "terminal-tab-6"
        )
        assertEquals(emptyList<String>(), fromNone.terminalTabInstanceIds)
        assertNull(fromNone.activeTerminalTabInstanceId)
        assertEquals(listOf(fileA), fromNone.tabs)
    }

    @Test
    fun `splitting a showing terminal without a candidate id creates no terminal`() {
        val source = pane(
            terminalTabInstanceIds = listOf("terminal-tab-5"),
            activeTerminalTabInstanceId = "terminal-tab-5"
        )

        val secondary = TerminalTabPlan.newSplitPane(source, generation = 7)

        // Default (no mint): plain file-copy pane, same as before this feature.
        assertEquals(emptyList<String>(), secondary.terminalTabInstanceIds)
        assertNull(secondary.activeTerminalTabInstanceId)
        assertEquals(listOf(fileA), secondary.tabs)
    }

    @Test
    fun `collapsing a split merges files but never adopts the closing pane's terminal instances`() {
        val primary = pane(
            terminalTabInstanceIds = listOf("terminal-tab-1"),
            activeTerminalTabInstanceId = "terminal-tab-1"
        )
        val closing = EditorPaneState(
            id = 1,
            tabs = listOf(fileB.copy(isModified = false), CrestTabItem(id = "/w/c.kt", title = "c.kt")),
            activeTabId = "/w/c.kt",
            activeLanguage = "kotlin",
            terminalTabInstanceIds = listOf("terminal-tab-2", "terminal-tab-3"),
            activeTerminalTabInstanceId = "terminal-tab-3"
        )

        val merged = TerminalTabPlan.mergeClosingPaneIntoPrimary(primary, closing)

        assertEquals(listOf(fileA, fileB, CrestTabItem(id = "/w/c.kt", title = "c.kt")), merged.tabs)
        assertEquals(fileA.id, merged.activeTabId)
        // Primary's own instances survive; the closing pane's are gone with it.
        assertEquals(listOf("terminal-tab-1"), merged.terminalTabInstanceIds)
        assertEquals("terminal-tab-1", merged.activeTerminalTabInstanceId)
    }

    @Test
    fun `collapsing onto an empty primary inherits the closing file tab, not its terminal instances`() {
        val primary = EditorPaneState(id = 0)
        val closing = EditorPaneState(
            id = 1,
            tabs = listOf(fileA),
            activeTabId = fileA.id,
            activeLanguage = "kotlin",
            terminalTabInstanceIds = listOf("terminal-tab-9"),
            activeTerminalTabInstanceId = "terminal-tab-9"
        )

        val merged = TerminalTabPlan.mergeClosingPaneIntoPrimary(primary, closing)

        assertEquals(listOf(fileA), merged.tabs)
        assertEquals(fileA.id, merged.activeTabId)
        assertEquals(emptyList<String>(), merged.terminalTabInstanceIds)
        assertNull(merged.activeTerminalTabInstanceId)
    }

    // ------------------------------------------- last-file-close successor

    @Test
    fun `after last file closed an existing terminal instance becomes the display successor`() {
        val p = pane(
            tabs = listOf(fileA),
            activeTabId = fileA.id,
            terminalTabInstanceIds = listOf("terminal-tab-4"),
            activeTerminalTabInstanceId = null
        )

        val next = TerminalTabPlan.paneAfterLastFileClosed(p)

        assertEquals(emptyList<CrestTabItem>(), next.tabs)
        assertEquals("", next.activeTabId)
        assertEquals(listOf("terminal-tab-4"), next.terminalTabInstanceIds)
        assertEquals("terminal-tab-4", next.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(next))
        assertEquals("terminal-tab-4", TerminalTabPlan.displayActiveTabId(next))
    }

    @Test
    fun `after last file closed with multiple instances the last instance becomes the successor`() {
        val p = pane(
            tabs = listOf(fileA),
            activeTabId = fileA.id,
            terminalTabInstanceIds = listOf("terminal-tab-4", "terminal-tab-5"),
            activeTerminalTabInstanceId = "terminal-tab-4"
        )

        val next = TerminalTabPlan.paneAfterLastFileClosed(p)

        assertEquals(emptyList<CrestTabItem>(), next.tabs)
        assertEquals(listOf("terminal-tab-4", "terminal-tab-5"), next.terminalTabInstanceIds)
        assertEquals("terminal-tab-5", next.activeTerminalTabInstanceId)
        assertTrue(TerminalTabPlan.isTabShowing(next))
    }

    @Test
    fun `after last file closed without a terminal instance the pane is simply empty`() {
        val p = pane(tabs = listOf(fileA), activeTabId = fileA.id)

        val next = TerminalTabPlan.paneAfterLastFileClosed(p)

        assertEquals(emptyList<CrestTabItem>(), next.tabs)
        assertEquals("", next.activeTabId)
        assertEquals(emptyList<String>(), next.terminalTabInstanceIds)
        assertNull(next.activeTerminalTabInstanceId)
        assertFalse(TerminalTabPlan.isTabShowing(next))
    }

    @Test
    fun `secondary collapse after file close requires a genuinely empty pane`() {
        val secondaryWithTerminals = EditorPaneState(
            id = 1,
            tabs = listOf(fileA),
            activeTabId = fileA.id,
            terminalTabInstanceIds = listOf("terminal-tab-2", "terminal-tab-3"),
            activeTerminalTabInstanceId = "terminal-tab-3"
        )
        val secondaryPlain = secondaryWithTerminals.copy(
            terminalTabInstanceIds = emptyList(), activeTerminalTabInstanceId = null
        )
        val primary = secondaryWithTerminals.copy(
            id = 0, terminalTabInstanceIds = emptyList(), activeTerminalTabInstanceId = null
        )

        // Last file closes, terminal instances present: keep the pane.
        assertFalse(
            TerminalTabPlan.shouldCollapseSecondaryAfterFileClose(secondaryWithTerminals, 0, paneCount = 2)
        )
        // Last file closes, no terminal: existing collapse behaviour.
        assertTrue(
            TerminalTabPlan.shouldCollapseSecondaryAfterFileClose(secondaryPlain, 0, paneCount = 2)
        )
        // Files remain: never collapse.
        assertFalse(
            TerminalTabPlan.shouldCollapseSecondaryAfterFileClose(secondaryPlain, 1, paneCount = 2)
        )
        // Primary pane never collapses; single-pane layout has nothing to collapse.
        assertFalse(
            TerminalTabPlan.shouldCollapseSecondaryAfterFileClose(primary, 0, paneCount = 2)
        )
        assertFalse(
            TerminalTabPlan.shouldCollapseSecondaryAfterFileClose(secondaryPlain, 0, paneCount = 1)
        )
    }

    @Test
    fun `genuinely empty secondary detection covers terminal-close collapse`() {
        val emptySecondary = EditorPaneState(id = 1)
        val secondaryWithTerminals = emptySecondary.copy(
            terminalTabInstanceIds = listOf("terminal-tab-3", "terminal-tab-4"),
            activeTerminalTabInstanceId = "terminal-tab-4"
        )
        val secondaryWithFile = emptySecondary.copy(tabs = listOf(fileA), activeTabId = fileA.id)

        assertTrue(TerminalTabPlan.isGenuinelyEmptySecondary(emptySecondary, paneCount = 2))
        assertFalse(TerminalTabPlan.isGenuinelyEmptySecondary(secondaryWithTerminals, paneCount = 2))
        assertFalse(TerminalTabPlan.isGenuinelyEmptySecondary(secondaryWithFile, paneCount = 2))
        assertFalse(
            TerminalTabPlan.isGenuinelyEmptySecondary(
                emptySecondary.copy(id = 0), paneCount = 2
            )
        )
        assertFalse(TerminalTabPlan.isGenuinelyEmptySecondary(emptySecondary, paneCount = 1))
    }

    // ------------------------------------------------------------ tab titles

    @Test
    fun `display tabs show each instance's own session title`() {
        val p = pane(
            terminalTabInstanceIds = listOf("terminal-tab-1", "terminal-tab-2"),
            activeTerminalTabInstanceId = "terminal-tab-2"
        )
        val titles = mapOf(
            "terminal-tab-1" to "vim — a.kt",
            "terminal-tab-2" to "htop"
        )

        assertEquals(
            listOf(
                fileA, fileB,
                CrestTabItem(id = "terminal-tab-1", title = "vim — a.kt"),
                CrestTabItem(id = "terminal-tab-2", title = "htop")
            ),
            TerminalTabPlan.displayTabs(p, titles)
        )
    }

    @Test
    fun `missing or blank session title falls back to the fixed label`() {
        val p = pane(
            terminalTabInstanceIds = listOf("terminal-tab-1", "terminal-tab-2", "terminal-tab-3"),
            activeTerminalTabInstanceId = "terminal-tab-1"
        )
        val titles = mapOf(
            "terminal-tab-1" to "   ",
            "terminal-tab-2" to ""
            // terminal-tab-3 has no entry at all.
        )

        assertEquals(
            listOf("Terminal", "Terminal", "Terminal"),
            TerminalTabPlan.displayTabs(p, titles).drop(2).map { it.title }
        )
        // And with no titles supplied at all, every tab uses the fallback.
        assertEquals(
            listOf("Terminal", "Terminal", "Terminal"),
            TerminalTabPlan.displayTabs(p).drop(2).map { it.title }
        )
    }

    @Test
    fun `titles stay attached to their instance when switching and never leak from other instances`() {
        val p = pane(
            terminalTabInstanceIds = listOf("terminal-tab-1", "terminal-tab-2"),
            activeTerminalTabInstanceId = "terminal-tab-2"
        )
        val titles = mapOf(
            "terminal-tab-1" to "make build",
            "terminal-tab-2" to "ssh server",
            "terminal-tab-99" to "other pane's terminal",
            "panel" to "panel title"
        )

        // Switching the active instance must not move titles between tabs:
        // each title follows its instance id, not its position/active state.
        val switched = TerminalTabPlan.withTerminalTabActivated(p, "terminal-tab-1")
        assertEquals(
            listOf("make build", "ssh server"),
            TerminalTabPlan.displayTabs(switched, titles).drop(2).map { it.title }
        )
        assertEquals("terminal-tab-1", TerminalTabPlan.displayActiveTabId(switched))
    }
}
