package com.crestide.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.text.input.TextFieldValue
import com.crestide.core.commands.QuickPickEntry
import com.crestide.core.commands.QuickPickIcon
import com.crestide.core.extensions.contributions.RegisteredTheme

/**
 * VS Code-style Color Theme QuickPick (`Preferences: Color Theme`) powered by [QuickPickShell].
 * Groups themes into dark, light, and high-contrast sections.
 *
 * Like VS Code, the highlighted theme is *previewed live*: move the highlight
 * (arrow keys, or filter the list) and the whole IDE + editor recolor
 * immediately. Enter / tapping a row commits it; Escape or tapping outside
 * restores the theme that was active before the picker opened.
 */
@Composable
fun ColorThemePickerDialog(
    themes: List<RegisteredTheme>,
    activeThemeId: String,
    onSelectTheme: (RegisteredTheme) -> Unit,
    onPreviewTheme: (RegisteredTheme) -> Unit = {},
    onDismiss: () -> Unit,
    /** Whether the extra keys toolbar is on screen; keeps its strip tappable. */
    extraKeysVisible: Boolean = true,
    /** Whether the workbench status bar is on screen; keeps its strip tappable. */
    editorStatusBarVisible: Boolean = true
) {
    var textFieldValue by remember { mutableStateOf(TextFieldValue("")) }

    val entries = remember(themes, textFieldValue.text, activeThemeId) {
        val q = textFieldValue.text.trim()
        val filtered = if (q.isEmpty()) themes else themes.filter {
            it.label.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true)
        }
        val dark = filtered.filter { it.uiTheme.equals("dark", ignoreCase = true) || it.uiTheme.equals("vs-dark", ignoreCase = true) }
        val light = filtered.filter { it.uiTheme.equals("light", ignoreCase = true) || it.uiTheme.equals("vs", ignoreCase = true) }
        val hc = filtered.filter { it !in dark && it !in light }

        fun RegisteredTheme.toQuickPickItem(): QuickPickEntry.Item = QuickPickEntry.Item(
            id = id,
            label = label,
            description = if (extensionId != null) "extension" else null,
            shortcut = if (id == activeThemeId) "active" else null,
            icon = QuickPickIcon.COMMAND,
            onExecute = {
                onSelectTheme(this)
                onDismiss()
            }
        )

        buildList {
            if (dark.isNotEmpty()) {
                add(QuickPickEntry.Header("dark themes"))
                dark.forEach { add(it.toQuickPickItem()) }
            }
            if (light.isNotEmpty()) {
                add(QuickPickEntry.Header("light themes"))
                light.forEach { add(it.toQuickPickItem()) }
            }
            if (hc.isNotEmpty()) {
                add(QuickPickEntry.Header("high contrast themes"))
                hc.forEach { add(it.toQuickPickItem()) }
            }
        }
    }

    // Highlight whichever theme is currently applied (including a live preview),
    // so the list follows the UI when the user filters or the preview changes.
    val initialSelectedIndex = remember(entries, activeThemeId) {
        entries.filterIsInstance<QuickPickEntry.Item>()
            .indexOfFirst { it.id == activeThemeId }
            .coerceAtLeast(0)
    }

    val themeById = remember(themes) { themes.associateBy { it.id } }

    QuickPickShell(
        value = textFieldValue,
        onValueChange = { textFieldValue = it },
        placeholder = "Select Color Theme... (arrow keys preview live)",
        entries = entries,
        emptyMessage = "No matching color themes found",
        onDismiss = onDismiss,
        initialSelectedIndex = initialSelectedIndex,
        onPreviewItem = { item -> themeById[item.id]?.let(onPreviewTheme) },
        extraKeysVisible = extraKeysVisible,
        editorStatusBarVisible = editorStatusBarVisible
    )
}
