package com.crestide.ui.components

import androidx.compose.ui.graphics.vector.ImageVector
import com.crestide.icons.CrestIcons

/**
 * Declarative content for the top-bar cascading menu.
 *
 * Hierarchy and separators mirror Zed's desktop application menus
 * (`crates/zed/src/zed/app_menus.rs`), adapted to Crest's categories.
 * This phase is UI-only: every [CascadingMenuEntry.Item] is a placeholder
 * (`enabled = false`, no shortcut displayed) and dispatches nothing.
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

sealed interface CascadingMenuEntry {
    /** Visual-only placeholder entry. No shortcut is shown until command wiring exists. */
    data class Item(
        val label: String,
        val icon: ImageVector? = null,
        val shortcut: String? = null,
        val enabled: Boolean = false
    ) : CascadingMenuEntry

    data object Separator : CascadingMenuEntry
}

object CascadingMenuData {

    fun entriesFor(category: CascadingMenuCategory): List<CascadingMenuEntry> = when (category) {
        CascadingMenuCategory.Crest -> listOf(
            item("About Crest"),
            CascadingMenuEntry.Separator,
            item("Settings"),
            item("Settings File"),
            CascadingMenuEntry.Separator,
            item("Keymap"),
            CascadingMenuEntry.Separator,
            item("Extensions"),
            CascadingMenuEntry.Separator,
            item("Select Theme..."),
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
            item("Save"),
            item("Save As..."),
            item("Save All"),
            CascadingMenuEntry.Separator,
            item("Close Editor"),
            item("Close Project"),
            item("Close Window")
        )

        CascadingMenuCategory.Edit -> listOf(
            item("Undo"),
            item("Redo"),
            CascadingMenuEntry.Separator,
            item("Cut"),
            item("Copy"),
            item("Copy and Trim"),
            item("Paste"),
            CascadingMenuEntry.Separator,
            item("Find"),
            item("Find in Project"),
            CascadingMenuEntry.Separator,
            item("Toggle Line Comment")
        )

        CascadingMenuCategory.Selection -> listOf(
            item("Select All"),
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
            item("Toggle Left Dock"),
            item("Toggle Right Dock"),
            item("Toggle Bottom Dock"),
            item("Toggle All Docks"),
            CascadingMenuEntry.Separator,
            item("Split Up"),
            item("Split Down"),
            item("Split Left"),
            item("Split Right"),
            CascadingMenuEntry.Separator,
            item("Project Panel"),
            item("Outline Panel"),
            item("Collab Panel"),
            item("Terminal Panel"),
            item("Debugger Panel"),
            item("Agent Panel"),
            item("Git Panel"),
            CascadingMenuEntry.Separator,
            item("Diagnostics")
        )

        CascadingMenuCategory.Go -> listOf(
            item("Back"),
            item("Forward"),
            CascadingMenuEntry.Separator,
            item("Command Palette..."),
            CascadingMenuEntry.Separator,
            item("Go to File..."),
            item("Go to Symbol in Editor..."),
            item("Go to Line/Column..."),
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
            item("Open Terminal in Tab"),
            CascadingMenuEntry.Separator,
            item("Toggle Terminal Panel")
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

    private fun item(label: String) = CascadingMenuEntry.Item(label = label)
}
