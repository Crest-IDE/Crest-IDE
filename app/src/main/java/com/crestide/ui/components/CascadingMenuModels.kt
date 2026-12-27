package com.crestide.ui.components

import androidx.compose.ui.graphics.vector.ImageVector
import com.crestide.icons.CrestIcons

/**
 * Declarative content for the top-bar cascading menu.
 *
 * Hierarchy and separators mirror Zed's desktop application menus
 * (`crates/zed/src/zed/app_menus.rs`), adapted to Crest's categories.
 *
 * An entry carries a [CascadingMenuAction] only when functionality that
 * already exists in Crest backs it (a top-bar callback, a command-registry
 * command that actually executes, or existing MainActivity view state).
 * Entries without an action are visual-only placeholders: they render
 * disabled and dispatch nothing. No entry invents a new capability.
 */
enum class CascadingMenuCategory(val label: String, val icon: ImageVector) {
    Crest("Crest", CrestIcons.Info),
    File("File", CrestIcons.Files),
    Edit("Edit", CrestIcons.Pencil),
    Selection("Selection", CrestIcons.CursorIBeam),
    View("View", CrestIcons.Eye),
    Go("Go", CrestIcons.ArrowRight),
    Run("Run", CrestIcons.PlayFilled),
    Terminal("Terminal", CrestIcons.Terminal),
    Help("Help", CrestIcons.CircleHelp)
}

/**
 * A submenu entry backed by functionality that already exists in Crest.
 * Null-action entries are placeholders and stay disabled.
 */
enum class CascadingMenuAction {
    Save,
    Undo,
    Redo,
    Settings,
    SettingsFile,
    Extensions,
    SelectTheme,
    CloseEditor,
    ToggleLineComment,
    FindInProject,
    SelectAll,
    ToggleLeftDock,
    ProjectPanel,
    OutlinePanel,
    ToggleTerminalPanel,
    GitPanel,
    CommandPalette,
    GoToFile,
    GoToLine,
    OpenTerminalInTab
}

sealed interface CascadingMenuEntry {
    /**
     * Menu entry. [action] is non-null only when an existing Crest capability
     * backs this entry; null entries render disabled and dispatch nothing.
     * No shortcut is shown on any entry in this phase.
     */
    data class Item(
        val label: String,
        val icon: ImageVector? = null,
        val shortcut: String? = null,
        val action: CascadingMenuAction? = null
    ) : CascadingMenuEntry {
        /** Only entries backed by an existing Crest capability are interactive. */
        val enabled: Boolean get() = action != null
    }

    data object Separator : CascadingMenuEntry
}

object CascadingMenuData {

    fun entriesFor(category: CascadingMenuCategory): List<CascadingMenuEntry> = when (category) {
        CascadingMenuCategory.Crest -> listOf(
            item("About Crest"),
            CascadingMenuEntry.Separator,
            item("Settings", CascadingMenuAction.Settings),
            item("Settings File", CascadingMenuAction.SettingsFile),
            CascadingMenuEntry.Separator,
            item("Keymap"),
            CascadingMenuEntry.Separator,
            item("Extensions", CascadingMenuAction.Extensions),
            CascadingMenuEntry.Separator,
            item("Select Theme...", CascadingMenuAction.SelectTheme),
            item("Select Icon Theme...")
        )

        CascadingMenuCategory.File -> listOf(
            item("New"),
            item("New Window"),
            CascadingMenuEntry.Separator,
            item("Open File..."),
            item("Open Folder..."),
            item("Open Recent..."),
            item("Open Remote..."),
            CascadingMenuEntry.Separator,
            item("Add Folder to Project..."),
            CascadingMenuEntry.Separator,
            item("Save", CascadingMenuAction.Save),
            item("Save As..."),
            item("Save All"),
            CascadingMenuEntry.Separator,
            item("Close Editor", CascadingMenuAction.CloseEditor),
            item("Close Project"),
            item("Close Window")
        )

        CascadingMenuCategory.Edit -> listOf(
            item("Undo", CascadingMenuAction.Undo),
            item("Redo", CascadingMenuAction.Redo),
            CascadingMenuEntry.Separator,
            item("Cut"),
            item("Copy"),
            item("Copy and Trim"),
            item("Paste"),
            CascadingMenuEntry.Separator,
            item("Find"),
            item("Find in Project", CascadingMenuAction.FindInProject),
            CascadingMenuEntry.Separator,
            item("Toggle Line Comment", CascadingMenuAction.ToggleLineComment)
        )

        CascadingMenuCategory.Selection -> listOf(
            item("Select All", CascadingMenuAction.SelectAll),
            item("Expand Selection"),
            item("Shrink Selection"),
            item("Select Next Sibling"),
            item("Select Previous Sibling"),
            CascadingMenuEntry.Separator,
            item("Add Cursor Above"),
            item("Add Cursor Below"),
            item("Select Next Occurrence"),
            item("Select Previous Occurrence"),
            item("Select All Occurrences"),
            CascadingMenuEntry.Separator,
            item("Move Line Up"),
            item("Move Line Down"),
            item("Duplicate Selection")
        )

        CascadingMenuCategory.View -> listOf(
            item("Zoom In"),
            item("Zoom Out"),
            item("Reset Zoom"),
            item("Reset All Zoom"),
            CascadingMenuEntry.Separator,
            item("Toggle Left Dock", CascadingMenuAction.ToggleLeftDock),
            item("Toggle Right Dock"),
            item("Toggle Bottom Dock"),
            item("Toggle All Docks"),
            CascadingMenuEntry.Separator,
            item("Split Up"),
            item("Split Down"),
            item("Split Left"),
            item("Split Right"),
            CascadingMenuEntry.Separator,
            item("Project Panel", CascadingMenuAction.ProjectPanel),
            item("Outline Panel", CascadingMenuAction.OutlinePanel),
            item("Collab Panel"),
            item("Terminal Panel", CascadingMenuAction.ToggleTerminalPanel),
            item("Debugger Panel"),
            item("Agent Panel"),
            item("Git Panel", CascadingMenuAction.GitPanel),
            CascadingMenuEntry.Separator,
            item("Diagnostics")
        )

        CascadingMenuCategory.Go -> listOf(
            item("Back"),
            item("Forward"),
            CascadingMenuEntry.Separator,
            item("Command Palette...", CascadingMenuAction.CommandPalette),
            CascadingMenuEntry.Separator,
            item("Go to File...", CascadingMenuAction.GoToFile),
            item("Go to Symbol in Editor..."),
            item("Go to Line/Column...", CascadingMenuAction.GoToLine),
            CascadingMenuEntry.Separator,
            item("Go to Definition"),
            item("Go to Declaration"),
            item("Go to Type Definition"),
            item("Find All References"),
            item("Show Incoming Calls"),
            item("Show Outgoing Calls"),
            CascadingMenuEntry.Separator,
            item("Next Problem"),
            item("Previous Problem")
        )

        CascadingMenuCategory.Run -> listOf(
            item("Spawn Task"),
            item("Start Debugger"),
            CascadingMenuEntry.Separator,
            item("Edit tasks.json..."),
            item("Edit debug.json..."),
            CascadingMenuEntry.Separator,
            item("Continue"),
            item("Step Over"),
            item("Step Into"),
            item("Step Out"),
            CascadingMenuEntry.Separator,
            item("Toggle Breakpoint"),
            item("Edit Breakpoint"),
            item("Clear All Breakpoints")
        )

        CascadingMenuCategory.Terminal -> listOf(
            item("New Terminal"),
            item("New Center Terminal"),
            item("Open Terminal in Tab", CascadingMenuAction.OpenTerminalInTab),
            CascadingMenuEntry.Separator,
            item("Toggle Terminal Panel", CascadingMenuAction.ToggleTerminalPanel)
        )

        CascadingMenuCategory.Help -> listOf(
            item("Documentation"),
            item("Keyboard Shortcuts"),
            CascadingMenuEntry.Separator,
            item("About Crest"),
            item("View Release Notes"),
            CascadingMenuEntry.Separator,
            item("File Bug Report..."),
            item("Request Feature..."),
            item("Email Us...")
        )
    }

    private fun item(label: String, action: CascadingMenuAction? = null) =
        CascadingMenuEntry.Item(label = label, action = action)
}
