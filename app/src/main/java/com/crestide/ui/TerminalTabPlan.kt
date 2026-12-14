package com.crestide.ui

import com.crestide.ui.components.CrestTabItem

/**
 * Pure pane/tab transitions for the *independent* terminal tabs hosted as
 * editor tabs.
 *
 * There are two unrelated terminals in the workspace:
 *  - the split-panel terminal (shown/hidden by the existing Terminal
 *    button, session key `panel` in `TerminalSessionManager`), and
 *  - any number of terminal tabs per editor pane (created by "Open
 *    Terminal in Tab", identified by the instance ids in
 *    [EditorPaneState.terminalTabInstanceIds], at most one of them active
 *    via [EditorPaneState.activeTerminalTabInstanceId]).
 *
 * They coexist: opening one never converts, replaces, hides or attaches to
 * the other. Each owns its own `TerminalSession`/`NativeTerminalClient`
 * binding under its own instance id; this plan only decides tab presence
 * and activation, never session creation or panel visibility.
 *
 * A terminal tab's display id *is* its instance id (`terminal-tab-N`), so
 * tab select/close callbacks can target the exact instance. Terminal tabs
 * are deliberately NOT entries in [EditorPaneState.tabs]: every entry
 * there is a file path, and consumers such as persistence, content sync,
 * save/auto-save, rename/delete and split adoption all rely on that
 * invariant. The tab strip synthesizes one item per instance id instead
 * (see [displayTabs]).
 *
 * Plain Kotlin over the existing data classes (same style as
 * [AdoptionPlan]) so the transitions are unit-testable without Android.
 */
object TerminalTabPlan {

    /** Prefix of every terminal-tab instance id (session key and display tab id). File tab ids are absolute paths, so this cannot collide with one; the panel id (`panel`) never becomes a tab id. */
    const val TERMINAL_TAB_ID_PREFIX = "terminal-tab-"

    const val TERMINAL_TAB_TITLE = "Terminal"

    fun isTerminalTabId(tabId: String): Boolean = tabId.startsWith(TERMINAL_TAB_ID_PREFIX)

    /**
     * Tab item for one terminal instance. [title] is the session's current
     * OSC title when available; a missing or blank title falls back to the
     * fixed [TERMINAL_TAB_TITLE] label.
     */
    fun terminalTabItem(instanceId: String, title: String? = null): CrestTabItem =
        CrestTabItem(
            id = instanceId,
            title = title?.takeIf { it.isNotBlank() } ?: TERMINAL_TAB_TITLE
        )

    /**
     * File tabs plus one synthesized terminal tab per instance, in
     * creation order. Each terminal tab shows its instance's entry from
     * [titlesByInstanceId] (instance id -> current OSC title), falling
     * back to [TERMINAL_TAB_TITLE]; titles stored for other instances
     * (other panes, the panel) never leak into this pane.
     */
    fun displayTabs(
        pane: EditorPaneState,
        titlesByInstanceId: Map<String, String> = emptyMap()
    ): List<CrestTabItem> =
        pane.tabs + pane.terminalTabInstanceIds.map { terminalTabItem(it, titlesByInstanceId[it]) }

    /** Tab-strip active id: the active terminal instance while this pane shows a terminal tab, else the active file tab. */
    fun displayActiveTabId(pane: EditorPaneState): String =
        if (isTabShowing(pane)) pane.activeTerminalTabInstanceId!! else pane.activeTabId

    /**
     * Whether this pane currently displays a terminal tab. Independent of
     * the split panel: panel and tab terminals are separate instances and
     * may be visible at the same time.
     */
    fun isTabShowing(pane: EditorPaneState): Boolean {
        val active = pane.activeTerminalTabInstanceId
        return active != null && active in pane.terminalTabInstanceIds
    }

    /**
     * Appends a NEW terminal instance ([newInstanceId]) to this pane and
     * makes it the active display. Always creates a fresh tab; an existing
     * instance is never reused or replaced here. File-tab state is
     * untouched, and no other pane (nor the split panel) is affected.
     */
    fun withTerminalTabCreated(pane: EditorPaneState, newInstanceId: String): EditorPaneState =
        pane.copy(
            terminalTabInstanceIds = pane.terminalTabInstanceIds + newInstanceId,
            activeTerminalTabInstanceId = newInstanceId
        )

    /** Makes the given instance this pane's active display. No-op when the pane does not host that instance. */
    fun withTerminalTabActivated(pane: EditorPaneState, instanceId: String): EditorPaneState =
        if (instanceId in pane.terminalTabInstanceIds) {
            pane.copy(activeTerminalTabInstanceId = instanceId)
        } else {
            pane
        }

    /** Hides this pane's terminal tab content without removing any instance; their sessions keep running. */
    fun withTerminalTabDeactivated(pane: EditorPaneState): EditorPaneState =
        if (pane.activeTerminalTabInstanceId != null) {
            pane.copy(activeTerminalTabInstanceId = null)
        } else {
            pane
        }

    /** Activating an editor (file) tab reveals the editor again; the terminal tabs stay in the strip. */
    fun withEditorTabActivated(pane: EditorPaneState): EditorPaneState =
        withTerminalTabDeactivated(pane)

    /**
     * Removes the given terminal instance (the caller terminates that
     * instance's session). When the closed instance was the active
     * display, the last remaining instance becomes active; when none
     * remain, the editor display resumes. Closing an inactive instance
     * leaves the active display untouched. Unknown ids are a no-op. The
     * underlying editor tab stays active; no editor buffer is closed, and
     * no other terminal is affected.
     */
    fun withTerminalTabClosed(pane: EditorPaneState, instanceId: String): EditorPaneState {
        if (instanceId !in pane.terminalTabInstanceIds) return pane
        val remaining = pane.terminalTabInstanceIds.filterNot { it == instanceId }
        val nextActive = if (pane.activeTerminalTabInstanceId == instanceId) {
            remaining.lastOrNull()
        } else {
            pane.activeTerminalTabInstanceId?.takeIf { it in remaining }
        }
        return pane.copy(
            terminalTabInstanceIds = remaining,
            activeTerminalTabInstanceId = nextActive
        )
    }

    /**
     * Pane state after its last file tab closed: file tabs empty (the caller
     * already removed the closed tab's buffer), and the pane's last
     * terminal instance — when one exists — becomes the active display
     * instead of an empty placeholder. Without an instance this is just
     * the empty pane.
     */
    fun paneAfterLastFileClosed(pane: EditorPaneState): EditorPaneState =
        pane.copy(
            tabs = emptyList(),
            activeTabId = "",
            activeLanguage = "-",
            activeTerminalTabInstanceId = pane.terminalTabInstanceIds.lastOrNull()
        )

    /**
     * Whether closing a file tab that leaves [remainingFileTabs] in [pane]
     * should collapse a secondary pane. Only a *genuinely* empty secondary
     * pane collapses: one still hosting terminal instance(s) stays alive
     * and shows its last terminal (see [paneAfterLastFileClosed]) instead
     * of being torn down (which would also terminate its sessions).
     */
    fun shouldCollapseSecondaryAfterFileClose(
        pane: EditorPaneState,
        remainingFileTabs: Int,
        paneCount: Int
    ): Boolean =
        paneCount > 1 && pane.id != 0 && remainingFileTabs == 0 &&
            pane.terminalTabInstanceIds.isEmpty()

    /**
     * Whether [pane] is a genuinely empty secondary pane (no file tabs and
     * no terminal instances) that should collapse — e.g. after its last
     * terminal tab was closed while it held no files. The primary pane
     * (id 0) never collapses, and explicit split-close is unaffected by
     * this predicate.
     */
    fun isGenuinelyEmptySecondary(pane: EditorPaneState, paneCount: Int): Boolean =
        paneCount > 1 && pane.id != 0 && pane.tabs.isEmpty() &&
            pane.terminalTabInstanceIds.isEmpty()

    /** Absolute file-tab ids to persist. Terminal tabs are runtime-only and are never persisted. */
    fun persistableTabIds(pane: EditorPaneState): List<String> = pane.tabs.map { it.id }

    /** Active file-tab id to persist; unaffected by a terminal tab being active. */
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
     * independent terminal instance active — never a source instance id,
     * which stays solely with the source pane (independent sessions).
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
                terminalTabInstanceIds = listOf(newTerminalInstanceId),
                activeTerminalTabInstanceId = newTerminalInstanceId
            )
        } else {
            base
        }
    }

    /**
     * [primary] with [closing]'s file tabs merged in (deduplicated by id).
     * Terminal-tab state is the primary's own: terminal tab instances
     * hosted by the closing pane disappear with that pane (their sessions
     * are terminated by the UI close path) instead of being adopted.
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
