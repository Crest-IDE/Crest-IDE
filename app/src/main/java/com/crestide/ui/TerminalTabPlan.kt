package com.crestide.ui

import com.crestide.ui.components.CrestTabItem

/**
 * Pure pane/tab transitions for the terminal hosted as an editor tab.
 *
 * The terminal tab is deliberately NOT an entry in [EditorPaneState.tabs]:
 * every entry there is a file path, and consumers such as persistence,
 * content sync, save/auto-save, rename/delete and split adoption all rely on
 * that invariant. A terminal entry mixed into that list would have to be
 * special-cased at each of those sites. Instead the pane keeps two extra
 * booleans ([EditorPaneState.hasTerminalTab] /
 * [EditorPaneState.terminalTabActive]) and the tab strip synthesizes the
 * terminal tab from them (see [displayTabs]).
 *
 * Session lifecycle is intentionally absent here: none of these transitions
 * create, terminate or restart a terminal session. The session is owned by
 * the `TerminalSessionManager` singleton, and a presentation only decides
 * which host (split panel below the editor, or tab inside a pane) displays
 * it. Switching hosts therefore re-attaches the same session to a new
 * `TerminalView` instead of recreating it. [host] pins the rule that at
 * most one host displays the terminal at a time, with the split panel
 * taking precedence.
 *
 * Plain Kotlin over the existing data classes (same style as
 * [AdoptionPlan]) so the transitions are unit-testable without Android.
 */
object TerminalTabPlan {

    /** Sentinel tab id for the synthesized terminal tab. File tab ids are absolute paths, so this can never collide with one. */
    const val TERMINAL_TAB_ID = "crest://terminal"

    const val TERMINAL_TAB_TITLE = "Terminal"

    /** Which presentation, if any, is currently showing the terminal. */
    enum class Host {
        NONE,
        PANEL,
        TAB
    }

    fun isTerminalTabId(tabId: String): Boolean = tabId == TERMINAL_TAB_ID

    fun terminalTabItem(): CrestTabItem =
        CrestTabItem(id = TERMINAL_TAB_ID, title = TERMINAL_TAB_TITLE)

    /** File tabs plus the synthesized terminal tab at the end, when the pane has one. */
    fun displayTabs(pane: EditorPaneState): List<CrestTabItem> =
        if (pane.hasTerminalTab) pane.tabs + terminalTabItem() else pane.tabs

    /** Tab-strip active id: the terminal sentinel while the terminal tab is active, else the active file tab. */
    fun displayActiveTabId(pane: EditorPaneState): String =
        if (pane.terminalTabActive && pane.hasTerminalTab) TERMINAL_TAB_ID else pane.activeTabId

    /** Opens the terminal tab (if absent) and makes it the pane's active display. File-tab state is untouched. */
    fun withTerminalTabActivated(pane: EditorPaneState): EditorPaneState =
        pane.copy(hasTerminalTab = true, terminalTabActive = true)

    /** Hides the terminal tab content without removing the tab; the session is untouched. */
    fun withTerminalTabDeactivated(pane: EditorPaneState): EditorPaneState =
        if (pane.terminalTabActive) pane.copy(terminalTabActive = false) else pane

    /** Activating an editor (file) tab reveals the editor again; the terminal tab itself stays in the strip. */
    fun withEditorTabActivated(pane: EditorPaneState): EditorPaneState =
        withTerminalTabDeactivated(pane)

    /** Removes the terminal tab from the strip. The underlying editor tab stays active; no editor buffer is closed. */
    fun withTerminalTabClosed(pane: EditorPaneState): EditorPaneState =
        pane.copy(hasTerminalTab = false, terminalTabActive = false)

    /**
     * The single host that may display the terminal for [pane]. The split
     * panel wins over the tab so the two presentations never compose two
     * `TerminalView`s attached to the one session at the same time.
     */
    fun host(pane: EditorPaneState, panelVisible: Boolean): Host = when {
        panelVisible -> Host.PANEL
        pane.terminalTabActive && pane.hasTerminalTab -> Host.TAB
        else -> Host.NONE
    }

    /** Absolute file-tab ids to persist. The terminal tab is runtime-only and is never persisted. */
    fun persistableTabIds(pane: EditorPaneState): List<String> = pane.tabs.map { it.id }

    /** Active file-tab id to persist; unaffected by the terminal tab being active. */
    fun persistableActiveTabId(pane: EditorPaneState): String = pane.activeTabId

    /**
     * The secondary pane created by splitting [source]. It copies the
     * source's active *file* tab (the terminal tab, if any, stays with the
     * source pane: one session has exactly one host at a time).
     */
    fun newSplitPane(source: EditorPaneState, generation: Int): EditorPaneState {
        val activeTab = source.tabs.find { it.id == source.activeTabId }
        return if (activeTab != null) {
            EditorPaneState(
                id = 1,
                // Keep the dirty flag: the in-memory buffer is seeded from the source
                // pane (including unsaved edits), so the new pane is not "clean".
                tabs = listOf(activeTab.copy()),
                activeTabId = activeTab.id,
                activeLanguage = source.activeLanguage,
                editorGeneration = generation
            )
        } else {
            EditorPaneState(id = 1, editorGeneration = generation)
        }
    }

    /**
     * [primary] with [closing]'s file tabs merged in (deduplicated by id).
     * Terminal-tab state is the primary's own: a terminal tab hosted by the
     * closing pane disappears with that pane instead of silently becoming
     * active in the primary.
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
