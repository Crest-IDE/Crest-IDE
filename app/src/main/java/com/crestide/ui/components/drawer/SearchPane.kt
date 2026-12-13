package com.crestide.ui.components.drawer

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.crestide.core.settings.SettingsManager
import com.crestide.ui.components.FileTreeItem
import com.crestide.ui.components.SearchBar
import com.crestide.ui.theme.LocalCrestColors
import com.crestide.workspace.TextSearchOptions
import com.crestide.workspace.TextSearchSummary
import com.crestide.workspace.WorkspaceTextSearch
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * VS Code-style Search View Pane.
 * Coordinates search query state, debounced workspace text search execution,
 * search controls, and grouped file/match results rendering.
 */
@Composable
fun SearchPane(
    settingsManager: SettingsManager,
    fileList: List<FileTreeItem>,
    workspaceRootPath: String? = null,
    @Suppress("UNUSED_PARAMETER") onFileSelect: (FileTreeItem) -> Unit = {},
    onMatchSelect: (path: String, line: Int, col: Int) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current
    val settingsState by settingsManager.settingsState.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    var wholeWord by remember { mutableStateOf(false) }
    var useRegex by remember { mutableStateOf(false) }

    var showDetails by remember { mutableStateOf(false) }
    var filesToInclude by remember { mutableStateOf("") }
    var filesToExclude by remember { mutableStateOf("") }
    val useExcludeSettings = (settingsState[SettingsManager.KEY_SEARCH_USE_IGNORE_FILES] as? Boolean) ?: true

    var isSearching by remember { mutableStateOf(false) }
    var searchSummary by remember { mutableStateOf(TextSearchSummary(emptyList(), 0, false)) }
    var searchTrigger by remember { mutableLongStateOf(0L) }
    var collapsedFiles by remember(searchSummary.fileResults) { mutableStateOf<Set<String>>(emptySet()) }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val dismissKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    val searchListState = rememberLazyListState()
    val searchNestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (abs(available.y) > 1f || abs(available.x) > 1f) {
                    dismissKeyboard()
                }
                return Offset.Zero
            }
        }
    }

    val effectiveExcludes = remember(useExcludeSettings) {
        if (useExcludeSettings) settingsManager.getEffectiveSearchExcludes() else emptyMap()
    }

    val allCollapsed = searchSummary.fileResults.isNotEmpty() &&
        collapsedFiles.size >= searchSummary.fileResults.size

    val resultRows = remember(searchSummary.fileResults, collapsedFiles) {
        buildList {
            for (fileResult in searchSummary.fileResults) {
                val isExpanded = !collapsedFiles.contains(fileResult.filePath)
                add(SearchResultRow.FileHeader(fileResult = fileResult, isExpanded = isExpanded))
                if (isExpanded) {
                    fileResult.matches.forEachIndexed { index, match ->
                        add(
                            SearchResultRow.MatchLine(
                                filePath = fileResult.filePath,
                                match = match,
                                matchIndexInFile = index
                            )
                        )
                    }
                }
            }
        }
    }

    val toggleCollapseAll: () -> Unit = {
        collapsedFiles = if (allCollapsed) {
            emptySet()
        } else {
            searchSummary.fileResults.mapTo(HashSet()) { it.filePath }
        }
    }

    val clearSearch: () -> Unit = {
        searchQuery = ""
        searchSummary = TextSearchSummary(emptyList(), 0, false)
        isSearching = false
        collapsedFiles = emptySet()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .nestedScroll(searchNestedScrollConnection)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { dismissKeyboard() })
            }
    ) {
        SearchHeaderBar(
            canRefresh = searchQuery.isNotBlank(),
            canClear = searchQuery.isNotEmpty() || searchSummary.fileResults.isNotEmpty(),
            hasResults = searchSummary.fileResults.isNotEmpty(),
            allCollapsed = allCollapsed,
            showDetails = showDetails,
            onRefresh = { searchTrigger = System.currentTimeMillis() },
            onClear = clearSearch,
            onToggleCollapseAll = toggleCollapseAll,
            onToggleDetails = { showDetails = !showDetails }
        )

        SearchBar(
            query = searchQuery,
            onQueryChange = {
                searchQuery = it
                searchTrigger = 0L
            },
            placeholder = "Search",
            onSearch = { searchTrigger = System.currentTimeMillis() },
            onClear = clearSearch,
            trailingActions = {
                SearchOptionsRow(
                    caseSensitive = caseSensitive,
                    wholeWord = wholeWord,
                    useRegex = useRegex,
                    onToggleCaseSensitive = {
                        caseSensitive = !caseSensitive
                        searchTrigger = System.currentTimeMillis()
                    },
                    onToggleWholeWord = {
                        wholeWord = !wholeWord
                        searchTrigger = System.currentTimeMillis()
                    },
                    onToggleUseRegex = {
                        useRegex = !useRegex
                        searchTrigger = System.currentTimeMillis()
                    }
                )
            }
        )

        searchSummary.invalidRegexError?.let { errorMsg ->
            SearchRegexErrorBanner(errorMessage = errorMsg)
        }

        SearchDetailsSection(
            visible = showDetails,
            filesToInclude = filesToInclude,
            onFilesToIncludeChange = {
                filesToInclude = it
                searchTrigger = 0L
            },
            filesToExclude = filesToExclude,
            onFilesToExcludeChange = {
                filesToExclude = it
                searchTrigger = 0L
            },
            useExcludeSettings = useExcludeSettings,
            onToggleUseExcludeSettings = {
                val current = settingsManager.getOrDefault(SettingsManager.KEY_SEARCH_USE_IGNORE_FILES, true)
                settingsManager.set(SettingsManager.KEY_SEARCH_USE_IGNORE_FILES, !current)
                searchTrigger = System.currentTimeMillis()
            }
        )

        LaunchedEffect(
            searchQuery,
            caseSensitive,
            wholeWord,
            useRegex,
            filesToInclude,
            filesToExclude,
            useExcludeSettings,
            fileList,
            workspaceRootPath,
            searchTrigger
        ) {
            if (searchQuery.isBlank()) {
                searchSummary = TextSearchSummary(emptyList(), 0, false)
                isSearching = false
                return@LaunchedEffect
            }

            isSearching = true
            if (searchTrigger == 0L) {
                delay(150)
            }

            searchSummary = WorkspaceTextSearch.search(
                query = searchQuery,
                fileList = fileList,
                options = TextSearchOptions(
                    caseSensitive = caseSensitive,
                    wholeWord = wholeWord,
                    useRegex = useRegex
                ),
                activeExcludes = effectiveExcludes,
                includeGlob = filesToInclude,
                excludeGlob = filesToExclude,
                workspaceRootPath = workspaceRootPath
            )
            isSearching = false
        }

        if (isSearching) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(2.dp),
                color = colors.focusBorder,
                trackColor = Color.Transparent
            )
        } else {
            Spacer(modifier = Modifier.height(8.dp))
        }

        SearchResultsSection(
            searchQuery = searchQuery,
            searchSummary = searchSummary,
            isSearching = isSearching,
            allCollapsed = allCollapsed,
            resultRows = resultRows,
            listState = searchListState,
            onToggleCollapseAll = toggleCollapseAll,
            onToggleFileExpand = { path, isExpanded ->
                collapsedFiles = if (isExpanded) collapsedFiles + path else collapsedFiles - path
            },
            onMatchClick = { path, line, col ->
                dismissKeyboard()
                onMatchSelect(path, line, col)
            },
            onEmptyAreaTap = dismissKeyboard
        )
    }
}
