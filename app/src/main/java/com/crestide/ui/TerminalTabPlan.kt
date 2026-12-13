package com.crestide.ui

import com.crestide.ui.components.CrestTabItem

/**
 * Pure pane/tab transitions for the *independent* terminal hosted as an
 * editor tab.
 *
 * There are two unrelated terminals in the workspace:
 *  - the split-panel terminal (shown/hidden by the existing Terminal
 *    button, session key `panel` in `TerminalSessionManager`), and
 *  - one terminal tab per editor pane (created by "Open Terminal in Tab",
 *    identified by [EditorPaneState.terminalTabInstanceId]).
 *
 * They coexist: opening one never converts, replaces, hides or attaches to
 * the other. Each owns its own `TerminalSession`/`NativeTerminalClient`
 * binding under its own instance id; this plan only decides tab presence
 * and activation, never session creation or panel visibility.
 *
 * The terminal tab is deliberately NOT an entry in [EditorPaneState.tabs]:
 * every entry there is a file path, and consumers such as persistence,
 * content sync, save/auto-save, rename/delete and split adoption all rely
 * on that invariant. The tab strip synthesizes the terminal tab from the
 * instance id instead (see [displayTabs]).
 *
 * Plain Kotlin over the existing data classes (same style as
 * [AdoptionPlan]) so the transitions are unit-testable without Android.
 */
object TerminalTabPlan {

    /** Display sentinel for the synthesized terminal tab within one pane's tab strip. File tab ids are absolute paths, so this cannot collide with one. (Session ownership uses the per-pane instance id, not this.) */
    const val TERMINAL_TAB_ID = "crest://terminal"

    const val TERMINAL_TAB_TITLE = "Terminal"

    fun isTerminalTabId(tabId: String): Boolean = tabId == TERMINAL_TAB_ID

    fun terminalTabItem(): CrestTabItem =
        CrestTabItem(id = TERMINAL_TAB_ID, title = TERMINAL_TAB_TITLE)

    /** File tabs plus the synthesized terminal tab at the end, when this pane has a terminal tab instance. */
    fun displayTabs(pane: EditorPaneState): List<CrestTabItem> =
        if (pane.terminalTabInstanceId != null) pane.tabs + terminalTabItem() else pane.tabs

    /** Tab-strip active id: the terminal sentinel while this pane's terminal tab is active, else the active file tab. */
    fun displayActiveTabId(pane: EditorPaneState): String =
        if (isTabShowing(pane)) TERMINAL_TAB_ID else pane.activeTabId

    /**
     * Whether this pane currently displays its terminal tab. Independent of
     * the split panel: panel and tab terminals are separate instances and
     * may be visible at the same time.
     */
    fun isTabShowing(pane: EditorPaneState): Boolean =
        pane.terminalTabActive && pane.terminalTabInstanceId != null

    /**
     * Opens this pane's terminal tab with a NEW instance ([newInstanceId])
     * when the pane has none, or re-activates the existing instance when it
     * already has one. Re-opening therefore never replaces the pane's
     * terminal session. File-tab state is untouched, and no other pane (nor
     * the split panel) is affected.
     */
    fun withTerminalTabOpened(pane: EditorPaneState, newInstanceId: String): EditorPaneState =
        pane.copy(
            terminalTabInstanceId = pane.terminalTabInstanceId ?: newInstanceId,
            terminalTabActive = true
        )

    /** Makes the pane's existing terminal tab instance the active display. No-op when the pane has no instance. */
    fun withTerminalTabActivated(pane: EditorPaneState): EditorPaneState =
        if (pane.terminalTabInstanceId != null) pane.copy(terminalTabActive = true) else pane

    /** Hides this pane's terminal tab content without removing the instance; its session keeps running. */
    fun withTerminalTabDeactivated(pane: EditorPaneState): EditorPaneState =
        if (pane.terminalTabActive) pane.copy(terminalTabActive = false) else pane

    /** Activating an editor (file) tab reveals the editor again; the terminal tab instance stays in the strip. */
    fun withEditorTabActivated(pane: EditorPaneState): EditorPaneState =
        withTerminalTabDeactivated(pane)

    /**
     * Removes this pane's terminal tab instance (the caller terminates that
     * instance's session). The underlying editor tab stays active; no editor
     * buffer is closed, and no other terminal is affected.
     */
    fun withTerminalTabClosed(pane: EditorPaneState): EditorPaneState =
        pane.copy(terminalTabInstanceId = null, terminalTabActive = false)

    /**
     * Pane state after its last file tab closed: file tabs empty (the caller
     * already removed the closed tab's buffer), and the pane's terminal
     * instance — when one exists — becomes the active display instead of an
     * empty placeholder. Without an instance this is just the empty pane.
     */
    fun paneAfterLastFileClosed(pane: EditorPaneState): EditorPaneState =
        withTerminalTabActivated(
            pane.copy(tabs = emptyList(), activeTabId = "", activeLanguage = "-")
        )

    /**
     * Whether closing a file tab that leaves [remainingFileTabs] in [pane]
     * should collapse a secondary pane. Only a *genuinely* empty secondary
     * pane collapses: one still hosting a terminal instance stays alive and
     * shows that terminal (see [paneAfterLastFileClosed]) instead of being
     * torn down (which would also terminate its session).
     */
    fun shouldCollapseSecondaryAfterFileClose(
        pane: EditorPaneState,
        remainingFileTabs: Int,
        paneCount: Int
    ): Boolean =
        paneCount > 1 && pane.id != 0 && remainingFileTabs == 0 &&
            pane.terminalTabInstanceId == null

    /**
     * Whether [pane] is a genuinely empty secondary pane (no file tabs and
     * no terminal instance) that should collapse — e.g. after its terminal
     * tab was closed while it held no files. The primary pane (id 0) never
     * collapses, and explicit split-close is unaffected by this predicate.
     */
    fun isGenuinelyEmptySecondary(pane: EditorPaneState, paneCount: Int): Boolean =
        paneCount > 1 && pane.id != 0 && pane.tabs.isEmpty() &&
            pane.terminalTabInstanceId == null

    /** Absolute file-tab ids to persist. The terminal tab is runtime-only and is never persisted. */
    fun persistableTabIds(pane: EditorPaneState): List<String> = pane.tabs.map { it.id }

    /** Active file-tab id to persist; unaffected by the terminal tab being active. */
    fun persistableActiveTabId(pane: EditorPaneState): String = pane.activeTabId

    /**
     * The secondary pane created by splitting [source]. It copies the
     * source's active *file* tab (including its dirty flag: the in-memory
     * buffer is seeded from the source pane, so the new pane is not
     * "clean").
     *
     * Terminal mirroring: when [source]'s terminal tab is currently the
     * active display ([isTabShowing]) and the caller minted
     * [newTerminalInstanceId], the secondary pane opens with that NEW,
     * independent terminal instance active — never the source's instance
     * id, which stays solely with the source pane (independent sessions).
     * When the source terminal is merely present but inactive, or absent,
     * no terminal is cloned and the secondary is a plain editor pane.
     */
    fun newSplitPane(
        source: EditorPaneState,
        generation: Int,
        newTerminalInstanceId: String? = null
    ): EditorPaneState {
        val activeTab = source.tabs.find { it.id == source.activeTabId }
        val base = if (activeTab != null) {
            EditorPaneState(
                id = 1,
                tabs = listOf(activeTab.copy()),
                activeTabId = activeTab.id,
                activeLanguage = source.activeLanguage,
                editorGeneration = generation
            )
        } else {
            EditorPaneState(id = 1, editorGeneration = generation)
        }
        return if (newTerminalInstanceId != null && isTabShowing(source)) {
            base.copy(
                terminalTabInstanceId = newTerminalInstanceId,
                terminalTabActive = true
            )
        } else {
            base
        }
    }

    /**
     * [primary] with [closing]'s file tabs merged in (deduplicated by id).
     * Terminal-tab state is the primary's own: a terminal tab instance
     * hosted by the closing pane disappears with that pane (its session is
     * terminated by the UI close path) instead of being adopted.
     */
    fun mergeClosingPaneIntoPrimary(primary: EditorPaneState, closing: EditorPaneState): EditorPaneState {
        val mergedTabs = primary.tabs +
            closing.tabs.filter { tab -> primary.tabs.none { existing -> existing.id == tab.id } }
        return primary.copy(
            tabs = mergedTabs,
            activeTabId = primary.activeTabId.ifEmpty { closing.activeTabId },
            activeLanguage = if (primary.activeTabId.isEmpty()) closing.activeLanguage else primary.activeLanguage
        )
    }
}
