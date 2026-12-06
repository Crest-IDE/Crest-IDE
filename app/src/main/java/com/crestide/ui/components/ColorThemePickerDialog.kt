package com.crestide.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.text.input.TextFieldValue
import com.crestide.core.commands.QuickPickEntry
import com.crestide.core.commands.QuickPickIcon
import com.crestide.core.extensions.contributions.RegisteredTheme

/**
 * VS Code-style Color Theme QuickPick (`Preferences: Color Theme`) powered by [QuickPickShell].
 * Groups themes into dark, light, and high-contrast sections.
 */
@Composable
fun ColorThemePickerDialog(
    themes: List<RegisteredTheme>,
    activeThemeId: String,
    onSelectTheme: (RegisteredTheme) -> Unit,
    onDismiss: () -> Unit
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

    val initialSelectedIndex = remember(entries, activeThemeId) {
        entries.filterIsInstance<QuickPickEntry.Item>()
            .indexOfFirst { it.id == activeThemeId }
            .coerceAtLeast(0)
    }

    QuickPickShell(
        value = textFieldValue,
        onValueChange = { textFieldValue = it },
        placeholder = "Select Color Theme...",
        entries = entries,
        emptyMessage = "No matching color themes found",
        onDismiss = onDismiss,
        initialSelectedIndex = initialSelectedIndex
    )
}
