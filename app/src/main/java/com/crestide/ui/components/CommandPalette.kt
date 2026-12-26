package com.crestide.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.crestide.core.commands.*
import com.crestide.core.filesystem.GlobMatcher
import com.crestide.workspace.IndexedFile
import com.crestide.workspace.ProjectFileIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun CommandPalette(
    initialQuery: String = ">",
    commandRegistry: CommandRegistry,
    fileTreeItems: List<FileTreeItem> = emptyList(),
    projectFileIndex: ProjectFileIndex? = null,
    openTabs: List<CrestTabItem> = emptyList(),
    activeTabId: String = "",
    currentLineCount: Int = 1,
    effectiveExcludes: Map<String, Boolean>? = null,
    onDismiss: () -> Unit,
    onCommandExecute: (CommandItem) -> Unit,
    onOpenFile: ((path: String, line: Int?, col: Int?) -> Unit)? = null,
    onNavigateLine: ((line: Int, col: Int) -> Unit)? = null,
    onOpenView: ((viewId: String) -> Unit)? = null,
    /** Whether the extra keys toolbar is on screen; keeps its strip tappable. */
    extraKeysVisible: Boolean = true,
    /** Whether the workbench status bar is on screen; keeps its strip tappable. */
    editorStatusBarVisible: Boolean = true
) {
    val resolvedExcludes = remember(effectiveExcludes) {
        effectiveExcludes ?: emptyMap()
    }

    val activeExcludeRegexes = remember(resolvedExcludes) {
        resolvedExcludes.filter { it.value }.keys.map { GlobMatcher.globToRegex(it) }
    }

    var textFieldValue by remember {
        mutableStateOf(TextFieldValue(text = initialQuery, selection = TextRange(initialQuery.length)))
    }

    val rawQuery = textFieldValue.text
    val (mode, queryParam) = remember(rawQuery) { QuickAccessMode.resolve(rawQuery) }

    var previousFileQuery by remember { mutableStateOf("") }
    var candidatePool by remember { mutableStateOf<List<IndexedFile>?>(null) }
    var asyncFileEntries by remember { mutableStateOf<List<QuickPickEntry>>(emptyList()) }

    LaunchedEffect(rawQuery, mode, queryParam, projectFileIndex, fileTreeItems, openTabs, activeExcludeRegexes) {
        if (mode != QuickAccessMode.FILES) {
            candidatePool = null
            previousFileQuery = ""
            return@LaunchedEffect
        }

        val lineSuffixMatch = Regex("^(.*?)(?::(\\d+)(?:[,:](\\d+))?)?$").matchEntire(queryParam)
        val fileQuery = lineSuffixMatch?.groupValues?.getOrNull(1)?.trim() ?: queryParam.trim()
        val targetLine = lineSuffixMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
        val targetCol = lineSuffixMatch?.groupValues?.getOrNull(3)?.toIntOrNull()
        val openTabIds = openTabs.map { it.id }.toSet()

        if (fileQuery.isEmpty()) {
            candidatePool = null
            previousFileQuery = ""
            asyncFileEntries = buildInitialFileEntries(
                openTabs = openTabs,
                openTabIds = openTabIds,
                projectFileIndex = projectFileIndex,
                fileTreeItems = fileTreeItems,
                activeExcludeRegexes = activeExcludeRegexes,
                targetLine = targetLine,
                targetCol = targetCol,
                onOpenFile = onOpenFile
            )
            return@LaunchedEffect
        }

        delay(40)
        val results = withContext(Dispatchers.Default) {
            val currentCandidates = if (previousFileQuery.isNotEmpty() &&
                fileQuery.startsWith(previousFileQuery) &&
                candidatePool != null
            ) candidatePool else null

            if (projectFileIndex != null) {
                val searchResult = projectFileIndex.search(fileQuery, currentCandidates, topK = 50)
                candidatePool = searchResult.matchedCandidates
                previousFileQuery = fileQuery

                searchResult.matches.map { m ->
                    val file = m.file
                    val isOpen = openTabIds.contains(file.path)
                    val openTab = if (isOpen) openTabs.find { it.id == file.path } else null
                    QuickPickEntry.Item(
                        id = "search_file_${file.path}",
                        label = file.name,
                        description = file.relativePath.ifEmpty { file.path },
                        shortcut = if (isOpen) "OPEN" else null,
                        isModified = openTab?.isModified == true,
                        icon = QuickPickIcon.FILE,
                        labelMatchIndices = m.matchIndices,
                        onExecute = { onOpenFile?.invoke(file.path, targetLine, targetCol) }
                    )
                }
            } else {
                candidatePool = null
                previousFileQuery = fileQuery
                performFallbackFileSearch(
                    fileQuery = fileQuery,
                    fileTreeItems = fileTreeItems,
                    openTabs = openTabs,
                    openTabIds = openTabIds,
                    activeExcludeRegexes = activeExcludeRegexes,
                    targetLine = targetLine,
                    targetCol = targetCol,
                    onOpenFile = onOpenFile
                )
            }
        }
        asyncFileEntries = results
    }

    val nonFileEntries = remember(rawQuery, mode, queryParam, commandRegistry, openTabs, currentLineCount) {
        if (mode != QuickAccessMode.FILES) {
            buildQuickPickEntries(
                mode = mode,
                param = queryParam,
                commandRegistry = commandRegistry,
                fileTreeItems = emptyList(),
                openTabs = openTabs,
                currentLineCount = currentLineCount,
                onCommandExecute = onCommandExecute,
                onOpenFile = onOpenFile,
                onNavigateLine = onNavigateLine,
                onOpenView = onOpenView,
                onSwitchMode = { newPrefix ->
                    textFieldValue = TextFieldValue(text = newPrefix, selection = TextRange(newPrefix.length))
                }
            )
        } else {
            emptyList()
        }
    }

    // Memoize entries to avoid unnecessary recomposition that could reset scroll position
    val entries = remember(mode, asyncFileEntries, nonFileEntries) {
        if (mode == QuickAccessMode.FILES) asyncFileEntries else nonFileEntries
    }
    val emptyMessage = when (mode) {
        QuickAccessMode.COMMANDS -> "No matching commands found"
        QuickAccessMode.FILES -> "No matching files found"
        QuickAccessMode.GOTO_LINE -> "Invalid line number"
        QuickAccessMode.VIEW -> "No matching views found"
        QuickAccessMode.HELP -> "No help entries available"
    }

    QuickPickShell(
        value = textFieldValue,
        onValueChange = { textFieldValue = it },
        placeholder = mode.placeholder,
        entries = entries,
        emptyMessage = emptyMessage,
        onDismiss = onDismiss,
        extraKeysVisible = extraKeysVisible,
        editorStatusBarVisible = editorStatusBarVisible
    )
}