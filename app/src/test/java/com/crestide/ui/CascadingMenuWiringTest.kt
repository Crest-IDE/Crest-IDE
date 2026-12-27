package com.crestide.ui

import com.crestide.ui.components.CascadingMenuAction
import com.crestide.ui.components.CascadingMenuCategory
import com.crestide.ui.components.CascadingMenuData
import com.crestide.ui.components.CascadingMenuEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins which cascading-menu entries are backed by an existing Crest capability.
 *
 * Only entries with a [CascadingMenuAction] render enabled and dispatch; every
 * other entry must stay a disabled placeholder with a null action. Adding a
 * capability means assigning an action here on purpose, never by accident.
 */
class CascadingMenuWiringTest {

    private fun allItems(): List<CascadingMenuEntry.Item> =
        CascadingMenuCategory.entries.flatMap { category ->
            CascadingMenuData.entriesFor(category).filterIsInstance<CascadingMenuEntry.Item>()
        }

    private fun actionByLabel(): Map<String, CascadingMenuAction?> =
        allItems().associate { it.label to it.action }

    @Test
    fun `enabled exactly when an action is assigned`() {
        allItems().forEach { item ->
            assertEquals(
                "enabled must mirror action presence for '${item.label}'",
                item.action != null,
                item.enabled
            )
        }
    }

    @Test
    fun `only entries backed by existing capabilities carry an action`() {
        val expected = mapOf(
            "Settings" to CascadingMenuAction.Settings,
            "Settings File" to CascadingMenuAction.SettingsFile,
            "Extensions" to CascadingMenuAction.Extensions,
            "Select Theme..." to CascadingMenuAction.SelectTheme,
            "Save" to CascadingMenuAction.Save,
            "Close Editor" to CascadingMenuAction.CloseEditor,
            "Undo" to CascadingMenuAction.Undo,
            "Redo" to CascadingMenuAction.Redo,
            "Find in Project" to CascadingMenuAction.FindInProject,
            "Toggle Line Comment" to CascadingMenuAction.ToggleLineComment,
            "Select All" to CascadingMenuAction.SelectAll,
            "Toggle Left Dock" to CascadingMenuAction.ToggleLeftDock,
            "Project Panel" to CascadingMenuAction.ProjectPanel,
            "Outline Panel" to CascadingMenuAction.OutlinePanel,
            "Terminal Panel" to CascadingMenuAction.ToggleTerminalPanel,
            "Git Panel" to CascadingMenuAction.GitPanel,
            "Command Palette..." to CascadingMenuAction.CommandPalette,
            "Go to File..." to CascadingMenuAction.GoToFile,
            "Go to Line/Column..." to CascadingMenuAction.GoToLine,
            "Open Terminal in Tab" to CascadingMenuAction.OpenTerminalInTab,
            "Toggle Terminal Panel" to CascadingMenuAction.ToggleTerminalPanel
        )

        val wired = allItems().filter { it.action != null }
        assertEquals(21, wired.size)
        expected.forEach { (label, action) ->
            assertEquals("action for '$label'", action, actionByLabel()[label])
        }
        // ToggleTerminalPanel is the only action used twice (View + Terminal categories).
        assertEquals(
            2,
            wired.count { it.action == CascadingMenuAction.ToggleTerminalPanel }
        )
    }

    @Test
    fun `entries without an existing capability stay disabled placeholders`() {
        val byLabel = actionByLabel()
        listOf(
            "About Crest", "Keymap", "Select Icon Theme...",
            "New", "New Window", "Open File...", "Open Folder...", "Open Recent...",
            "Open Remote...", "Add Folder to Project...", "Save As...", "Save All",
            "Close Project", "Close Window",
            "Cut", "Copy", "Copy and Trim", "Paste", "Find",
            "Expand Selection", "Shrink Selection", "Select Next Sibling",
            "Select Previous Sibling", "Add Cursor Above", "Add Cursor Below",
            "Select Next Occurrence", "Select Previous Occurrence",
            "Select All Occurrences", "Move Line Up", "Move Line Down",
            "Duplicate Selection",
            "Zoom In", "Zoom Out", "Reset Zoom", "Reset All Zoom",
            "Toggle Right Dock", "Toggle Bottom Dock", "Toggle All Docks",
            "Split Up", "Split Down", "Split Left", "Split Right",
            "Collab Panel", "Debugger Panel", "Agent Panel", "Diagnostics",
            "Back", "Forward", "Go to Symbol in Editor...",
            "Go to Definition", "Go to Declaration", "Go to Type Definition",
            "Find All References", "Show Incoming Calls", "Show Outgoing Calls",
            "Next Problem", "Previous Problem",
            "New Terminal", "New Center Terminal",
            "Documentation", "Keyboard Shortcuts", "View Release Notes",
            "File Bug Report...", "Request Feature...", "Email Us..."
        ).forEach { label ->
            assertNull("'$label' must stay a disabled placeholder", byLabel[label])
        }

        // Run has no task/debugger capability at all: every entry stays disabled.
        CascadingMenuData.entriesFor(CascadingMenuCategory.Run)
            .filterIsInstance<CascadingMenuEntry.Item>()
            .forEach { item ->
                assertNull("Run entry '${item.label}' must stay disabled", item.action)
                assertTrue(item.label.isNotEmpty())
            }
    }
}
