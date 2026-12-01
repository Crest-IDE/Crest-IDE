package com.crestide.core.commands

import com.crestide.ui.components.CrestTabItem
import com.crestide.ui.components.FileTreeItem

/**
 * Builds QuickPick entries for Commands, Go to Line, Help, View, and fallback File search.
 */
internal fun buildQuickPickEntries(
    mode: QuickAccessMode,
    param: String,
    commandRegistry: CommandRegistry,
    fileTreeItems: List<FileTreeItem>,
    openTabs: List<CrestTabItem>,
    currentLineCount: Int,
    activeExcludeRegexes: List<Regex> = emptyList(),
    onCommandExecute: (CommandItem) -> Unit,
    onOpenFile: ((path: String, line: Int?, col: Int?) -> Unit)?,
    onNavigateLine: ((line: Int, col: Int) -> Unit)?,
    onOpenView: ((viewId: String) -> Unit)?,
    onSwitchMode: (prefix: String) -> Unit
): List<QuickPickEntry> {
    return when (mode) {
        QuickAccessMode.COMMANDS -> buildCommandEntries(param.trim(), commandRegistry, onCommandExecute)
        QuickAccessMode.GOTO_LINE -> buildGotoLineEntries(param.trim(), currentLineCount, onNavigateLine)
        QuickAccessMode.HELP -> buildHelpEntries(param.trim(), onSwitchMode)
        QuickAccessMode.VIEW -> buildViewEntries(param.trim(), onOpenView)
        QuickAccessMode.FILES -> {
            val lineSuffixMatch = Regex("^(.*?)(?::(\\d+)(?:[,:](\\d+))?)?$").matchEntire(param)
            val fileQuery = lineSuffixMatch?.groupValues?.getOrNull(1)?.trim() ?: param.trim()
            val targetLine = lineSuffixMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
            val targetCol = lineSuffixMatch?.groupValues?.getOrNull(3)?.toIntOrNull()
            performFallbackFileSearch(
                fileQuery = fileQuery,
                fileTreeItems = fileTreeItems,
                openTabs = openTabs,
                openTabIds = openTabs.map { it.id }.toSet(),
                activeExcludeRegexes = activeExcludeRegexes,
                targetLine = targetLine,
                targetCol = targetCol,
                onOpenFile = onOpenFile
            )
        }
    }
}

private fun buildCommandEntries(
    query: String,
    commandRegistry: CommandRegistry,
    onCommandExecute: (CommandItem) -> Unit
): List<QuickPickEntry> {
    val result = mutableListOf<QuickPickEntry>()
    val commands = commandRegistry.getCommands()
    val recentIds = commandRegistry.getRecentCommandIds()

    if (query.isEmpty()) {
        val recentList = recentIds.mapNotNull { id -> commands.find { it.id == id } }
        if (recentList.isNotEmpty()) {
            result.add(QuickPickEntry.Header("recently used"))
            recentList.forEach { cmd -> result.add(commandToEntry(cmd, emptyList(), onCommandExecute)) }
        }

        val otherList = commands.filter { cmd -> !recentIds.contains(cmd.id) }.sortedBy { it.title }
        if (otherList.isNotEmpty()) {
            if (recentList.isNotEmpty()) result.add(QuickPickEntry.Header("other commands"))
            otherList.forEach { cmd -> result.add(commandToEntry(cmd, emptyList(), onCommandExecute)) }
        }
        return result
    }

    data class ScoredCommand(val cmd: CommandItem, val score: Int, val matchIndices: List<Int>)
    val scored = mutableListOf<ScoredCommand>()

    for (cmd in commands) {
        val match = QuickAccessFuzzyScorer.score(cmd.title, query)
        if (match != null) {
            scored.add(ScoredCommand(cmd, match.score, match.matchIndices))
        } else {
            val combined = "${cmd.category}: ${cmd.title}"
            val combMatch = QuickAccessFuzzyScorer.score(combined, query)
            if (combMatch != null) {
                scored.add(ScoredCommand(cmd, combMatch.score - 100, emptyList()))
            }
        }
    }

    scored.sortByDescending { it.score }
    scored.forEach { sc -> result.add(commandToEntry(sc.cmd, sc.matchIndices, onCommandExecute)) }
    return result
}

private fun commandToEntry(
    cmd: CommandItem,
    matchIndices: List<Int>,
    onCommandExecute: (CommandItem) -> Unit
): QuickPickEntry.Item = QuickPickEntry.Item(
    id = cmd.id,
    label = cmd.title,
    description = cmd.category,
    shortcut = cmd.shortcut,
    icon = QuickPickIcon.COMMAND,
    labelMatchIndices = matchIndices,
    onExecute = { onCommandExecute(cmd) }
)

private fun buildGotoLineEntries(
    text: String,
    currentLineCount: Int,
    onNavigateLine: ((line: Int, col: Int) -> Unit)?
): List<QuickPickEntry> {
    val maxLine = currentLineCount.coerceAtLeast(1)
    if (text.isEmpty()) {
        return listOf(
            QuickPickEntry.Item(
                id = "goto_line_prompt",
                label = "Type a line number between 1 and $maxLine to navigate to.",
                description = "Current buffer has $maxLine lines",
                icon = QuickPickIcon.GOTO_LINE,
                onExecute = {}
            )
        )
    }

    val parts = text.split(',', ':')
    val parsedLine = parts.getOrNull(0)?.trim()?.toIntOrNull()
    val parsedCol = parts.getOrNull(1)?.trim()?.toIntOrNull()

    return if (parsedLine != null && parsedLine > 0) {
        val targetLine = parsedLine.coerceIn(1, maxLine)
        val targetCol = (parsedCol ?: 1).coerceAtLeast(1)
        listOf(
            QuickPickEntry.Item(
                id = "goto_line_$targetLine",
                label = "Go to line $targetLine, column $targetCol",
                description = "Press Enter to navigate",
                icon = QuickPickIcon.GOTO_LINE,
                onExecute = { onNavigateLine?.invoke(targetLine, targetCol) }
            )
        )
    } else {
        listOf(
            QuickPickEntry.Item(
                id = "goto_line_invalid",
                label = "Invalid line number: $text",
                description = "Type a number from 1 to $maxLine",
                icon = QuickPickIcon.GOTO_LINE,
                onExecute = {}
            )
        )
    }
}

private fun buildHelpEntries(
    rawFilter: String,
    onSwitchMode: (prefix: String) -> Unit
): List<QuickPickEntry> {
    val helpProviders = listOf(
        Triple(">", "Show and Run Commands", "F1 / Ctrl+Shift+P"),
        Triple(":", "Go to Line / Column", "Ctrl+G"),
        Triple("view ", "Open View (Explorer, Terminal, Settings)", ""),
        Triple("?", "Show all Quick Access Providers", "")
    )
    val filter = rawFilter.lowercase()
    val result = mutableListOf<QuickPickEntry>(QuickPickEntry.Header("quick access providers"))
    helpProviders.forEach { (prefix, desc, shortcut) ->
        if (filter.isEmpty() || desc.lowercase().contains(filter) || prefix.contains(filter)) {
            result.add(
                QuickPickEntry.Item(
                    id = "help_$prefix",
                    label = prefix,
                    description = desc,
                    shortcut = shortcut.ifEmpty { null },
                    icon = QuickPickIcon.HELP,
                    onExecute = { onSwitchMode(prefix) }
                )
            )
        }
    }
    return result
}

private fun buildViewEntries(
    query: String,
    onOpenView: ((viewId: String) -> Unit)?
): List<QuickPickEntry> {
    val viewItems = listOf(
        "workbench.view.explorer" to "Explorer: Toggle Primary Side Bar",
        "workbench.view.terminal" to "Terminal: Toggle Terminal",
        "workbench.view.settings" to "Preferences: Open Settings (UI)",
        "workbench.view.reload" to "Developer: Reload Window"
    )
    val result = mutableListOf<QuickPickEntry>(QuickPickEntry.Header("views"))
    for ((id, title) in viewItems) {
        if (query.isEmpty()) {
            result.add(
                QuickPickEntry.Item(
                    id = id,
                    label = title,
                    icon = QuickPickIcon.VIEW,
                    onExecute = { onOpenView?.invoke(id) }
                )
            )
        } else {
            val match = QuickAccessFuzzyScorer.score(title, query)
            if (match != null) {
                result.add(
                    QuickPickEntry.Item(
                        id = id,
                        label = title,
                        icon = QuickPickIcon.VIEW,
                        labelMatchIndices = match.matchIndices,
                        onExecute = { onOpenView?.invoke(id) }
                    )
                )
            }
        }
    }
    return result
}
