package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.crestide.core.commands.*
import com.crestide.core.filesystem.GlobMatcher
import com.crestide.core.settings.SettingsManager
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
    onOpenView: ((viewId: String) -> Unit)? = null
) {
    val context = LocalContext.current
    val resolvedExcludes = remember(effectiveExcludes) {
        effectiveExcludes ?: run {
            val sm = SettingsManager(context)
            if (sm.isSearchUseIgnoreFiles()) sm.getEffectiveSearchExcludes() else emptyMap()
        }
    }

    val activeExcludeRegexes = remember(resolvedExcludes) {
        resolvedExcludes.filter { it.value }.keys.map { GlobMatcher.globToRegex(it) }
    }

    var textFieldValue by remember {
        mutableStateOf(TextFieldValue(text = initialQuery, selection = TextRange(initialQuery.length)))
    }
    val focusRequester = remember { FocusRequester() }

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

    val entries = if (mode == QuickAccessMode.FILES) asyncFileEntries else nonFileEntries
    val selectableItems = remember(entries) { entries.filterIsInstance<QuickPickEntry.Item>() }

    var selectedIndex by remember(entries) { mutableStateOf(0) }
    val listState = rememberLazyListState()
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) keyboardController?.hide()
    }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex > 0 && selectedIndex in selectableItems.indices) {
            val visualIndex = entries.indexOf(selectableItems[selectedIndex])
            if (visualIndex >= 0) listState.animateScrollToItem(visualIndex)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { dialogWindow?.setDimAmount(0f) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Transparent)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss() },
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth(0.92f)
                    .widthIn(max = 560.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { /* Consume click inside modal */ }
                    .shadow(
                        elevation = 14.dp,
                        shape = RoundedCornerShape(6.dp),
                        spotColor = Color(0x80000000),
                        ambientColor = Color(0x80000000)
                    )
                    .background(QuickPickTokens.Bg, RoundedCornerShape(6.dp))
                    .border(1.dp, QuickPickTokens.Border, RoundedCornerShape(6.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 7.dp)
                        .height(34.dp)
                        .background(QuickPickTokens.InputBoxBg, RoundedCornerShape(3.dp))
                        .border(1.dp, QuickPickTokens.FocusBorder, RoundedCornerShape(3.dp))
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        if (rawQuery.isEmpty()) {
                            Text(
                                text = mode.placeholder,
                                color = QuickPickTokens.ShortcutColor,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        BasicTextField(
                            value = textFieldValue,
                            onValueChange = {
                                textFieldValue = it
                                selectedIndex = 0
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .onPreviewKeyEvent { event ->
                                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (event.key) {
                                        Key.DirectionDown -> {
                                            if (selectableItems.isNotEmpty()) {
                                                selectedIndex = (selectedIndex + 1).coerceAtMost(selectableItems.size - 1)
                                            }
                                            true
                                        }
                                        Key.DirectionUp -> {
                                            if (selectableItems.isNotEmpty()) {
                                                selectedIndex = (selectedIndex - 1).coerceAtLeast(0)
                                            }
                                            true
                                        }
                                        Key.Enter -> {
                                            selectableItems.getOrNull(selectedIndex)?.onExecute?.invoke()
                                            true
                                        }
                                        Key.Escape -> {
                                            onDismiss()
                                            true
                                        }
                                        else -> false
                                    }
                                },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = QuickPickTokens.TextActive,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Default
                            ),
                            cursorBrush = SolidColor(QuickPickTokens.FocusBorder)
                        )
                    }
                }

                HorizontalDivider(color = QuickPickTokens.Border, thickness = 1.dp)

                if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when (mode) {
                                QuickAccessMode.COMMANDS -> "No matching commands found"
                                QuickAccessMode.FILES -> "No matching files found"
                                QuickAccessMode.GOTO_LINE -> "Invalid line number"
                                QuickAccessMode.VIEW -> "No matching views found"
                                QuickAccessMode.HELP -> "No help entries available"
                            },
                            color = QuickPickTokens.ShortcutColor,
                            fontSize = 12.5.sp
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .padding(vertical = 4.dp, horizontal = 4.dp)
                    ) {
                        itemsIndexed(
                            items = entries,
                            key = { index, entry ->
                                when (entry) {
                                    is QuickPickEntry.Header -> "header_${entry.title}_$index"
                                    is QuickPickEntry.Item -> "item_${entry.id}_$index"
                                }
                            }
                        ) { _, entry ->
                            when (entry) {
                                is QuickPickEntry.Header -> QuickPickHeaderRow(entry.title)
                                is QuickPickEntry.Item -> {
                                    val isSelected = selectableItems.getOrNull(selectedIndex) == entry
                                    QuickPickItemRow(
                                        entry = entry,
                                        isSelected = isSelected,
                                        onClick = { entry.onExecute() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
