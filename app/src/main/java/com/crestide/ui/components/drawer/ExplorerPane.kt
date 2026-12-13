package com.crestide.ui.components.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.ExplorerUiState
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.CrestTabItem
import com.crestide.ui.components.menuTriggerHighlight
import com.crestide.ui.components.FileClipboardItem
import com.crestide.ui.components.FileTreeItem
import com.crestide.ui.theme.LocalCrestColors
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import kotlin.math.roundToInt

/**
 * VS Code Primary Explorer Pane.
 * Coordinates workspace header actions, tree expansion state, inline creation/rename rows,
 * and context menus for file rows and empty workspace background.
 */
@Composable
fun ExplorerPane(
    projectName: String = "Crest Project",
    fileList: List<FileTreeItem> = emptyList(),
    openTabs: List<CrestTabItem> = emptyList(),
    outlineSymbols: List<OutlineSymbolEntry> = emptyList(),
    activeTabId: String = "",
    workspaceDir: File? = null,
    fileClipboard: FileClipboardItem? = null,
    onFileSelect: (FileTreeItem) -> Unit = {},
    onSymbolSelect: (OutlineSymbolEntry) -> Unit = {},
    onCreateItem: (parentDir: File?, name: String, isFolder: Boolean) -> Unit = { _, _, _ -> },
    onRenameItem: (item: FileTreeItem, newName: String) -> Unit = { _, _ -> },
    onCutItem: (FileTreeItem) -> Unit = {},
    onCopyItem: (FileTreeItem) -> Unit = {},
    onPasteItem: (targetDir: File?) -> Unit = {},
    onRefreshClick: () -> Unit = {},
    onDeleteClick: (FileTreeItem) -> Unit = {},
    onTerminalClick: () -> Unit = {},
    explorerState: ExplorerUiState = ExplorerUiState(),
    workspaceTreeLoaded: Boolean = false,
    onExplorerStateChange: ((ExplorerUiState) -> ExplorerUiState) -> Unit = {},
    onTreeScrollChanged: (index: Int, offset: Int) -> Unit = { _, _ -> },
    onConsumeTreeScrollRestore: (inlineActive: Boolean) -> Pair<Int, Int>? = { null },
    modifier: Modifier = Modifier
) {
    // Persisted drawer state is owned by the ViewModel (disk-backed via
    // WorkspaceStateStore); these are read-only views of it. Transient state
    // below (context menus, inline create/rename) stays local and non-persistent.
    val isProjectCollapsed = explorerState.projectCollapsed
    val expandedPaths = explorerState.expandedPaths
    val activeFolderTreePath = explorerState.activeFolderPath

    // Transient View Options menu state; not persisted (only visibility values are).
    var showViewOptions by remember { mutableStateOf(false) }

    fun updateExpanded(expanded: Set<String>, activeFolder: String?) {
        onExplorerStateChange { it.copy(expandedPaths = expanded, activeFolderPath = activeFolder) }
    }
    var contextMenuItem by remember { mutableStateOf<FileTreeItem?>(null) }
    var contextMenuFromButton by remember { mutableStateOf(false) }
    var showEmptyAreaMenu by remember { mutableStateOf(false) }
    var inlineOpState by remember { mutableStateOf<InlineOpState?>(null) }
    val explorerListState = rememberLazyListState()
    val density = LocalDensity.current
    var touchOffset by remember { mutableStateOf(DpOffset.Zero) }
    var emptyPressPos by remember { mutableStateOf(IntOffset.Zero) }

    fun startInlineCreation(isFolder: Boolean, parentPath: String? = null) {
        if (parentPath != null) {
            updateExpanded(expandedPaths + parentPath, parentPath)
        }
        inlineOpState = InlineOpState.Create(isFolder, parentPath)
    }

    fun startInlineRename(item: FileTreeItem) {
        inlineOpState = InlineOpState.Rename(item)
    }

    fun handlePasteInto(item: FileTreeItem) {
        val targetDir = if (item.isDirectory) {
            if (fileClipboard?.path != item.path) {
                updateExpanded(expandedPaths + item.path, item.path)
            }
            File(item.path)
        } else {
            File(item.path).parentFile ?: workspaceDir
        }
        onPasteItem(targetDir)
    }

    fun handleRowTap(item: FileTreeItem) {
        if (inlineOpState != null) {
            inlineOpState = null
            return
        }
        if (item.isDirectory) {
            if (expandedPaths.contains(item.path)) {
                val newExpanded = expandedPaths - item.path
                val activeMatchesSubtree = activeFolderTreePath == item.path ||
                    (activeFolderTreePath != null && activeFolderTreePath!!.startsWith("${item.path}${File.separator}"))
                val newActiveFolder = if (activeMatchesSubtree) {
                    val parentPath = item.path.substringBeforeLast(File.separatorChar, "")
                    if (parentPath.isNotEmpty() && newExpanded.contains(parentPath)) parentPath else null
                } else {
                    activeFolderTreePath
                }
                updateExpanded(newExpanded, newActiveFolder)
            } else {
                updateExpanded(expandedPaths + item.path, item.path)
            }
        } else {
            onFileSelect(item)
            val parentPath = item.path.substringBeforeLast(File.separatorChar, "")
            if (parentPath.isNotEmpty() && expandedPaths.contains(parentPath)) {
                onExplorerStateChange { it.copy(activeFolderPath = parentPath) }
            }
        }
    }

    LaunchedEffect(activeTabId, fileList) {
        if (activeFolderTreePath == null && activeTabId.isNotEmpty()) {
            val parentPath = activeTabId.substringBeforeLast(File.separatorChar, "")
            if (parentPath.isNotEmpty() && expandedPaths.contains(parentPath) && fileList.any { it.path == parentPath && it.isDirectory }) {
                onExplorerStateChange { it.copy(activeFolderPath = parentPath) }
            }
        }
    }

    val colors = LocalCrestColors.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "EXPLORER",
                color = colors.sideBarTitle,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp
            )
            Spacer(modifier = Modifier.weight(1f))
            Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                IconButton(
                    onClick = { showViewOptions = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Ellipsis,
                        contentDescription = "View Options",
                        tint = if (showViewOptions) colors.textActive else colors.textPrimary,
                        modifier = Modifier
                            .menuTriggerHighlight(showViewOptions)
                            .size(18.dp)
                    )
                }

                ContextMenu(
                    expanded = showViewOptions,
                    onDismissRequest = { showViewOptions = false },
                    offset = DpOffset.Zero
                ) {
                    ContextMenuItem(
                        text = "Active Files",
                        icon = CrestIcons.Book,
                        isChecked = explorerState.activeFilesVisible,
                        showCheckOnRight = true,
                        onClick = {
                            showViewOptions = false
                            onExplorerStateChange { it.copy(activeFilesVisible = !it.activeFilesVisible) }
                        }
                    )
                    ContextMenuItem(
                        text = "Outline",
                        icon = CrestIcons.Code,
                        isChecked = explorerState.outlineVisible,
                        showCheckOnRight = true,
                        onClick = {
                            showViewOptions = false
                            onExplorerStateChange { it.copy(outlineVisible = !it.outlineVisible) }
                        }
                    )
                }
            }
        }

        if (explorerState.activeFilesVisible) {
            OpenEditorsSection(
                openTabs = openTabs,
                activeTabId = activeTabId,
                isCollapsed = explorerState.openEditorsCollapsed,
                onToggleCollapse = {
                    onExplorerStateChange { it.copy(openEditorsCollapsed = !it.openEditorsCollapsed) }
                },
                onEditorClick = { tab ->
                    onFileSelect(
                        FileTreeItem(id = tab.id, name = tab.title, isDirectory = false)
                    )
                }
            )
        }

        ExplorerProjectHeader(
            projectName = projectName,
            isCollapsed = isProjectCollapsed,
            onToggleCollapse = {
                onExplorerStateChange { it.copy(projectCollapsed = !it.projectCollapsed) }
            },
            onNewFile = { startInlineCreation(isFolder = false, parentPath = null) },
            onNewFolder = { startInlineCreation(isFolder = true, parentPath = null) },
            onRefresh = onRefreshClick,
            onCollapseAll = {
                updateExpanded(emptySet(), null)
            }
        )

        if (!isProjectCollapsed) {
            val visibleFiles = remember(fileList, expandedPaths) {
                filterVisibleFiles(fileList, expandedPaths)
            }
            val activeFolderItem = remember(activeFolderTreePath, visibleFiles, expandedPaths) {
                activeFolderTreePath?.let { activePath ->
                    visibleFiles.find { it.path == activePath && it.isDirectory }
                        ?.takeIf { expandedPaths.contains(it.path) }
                }
            }
            val activeFolderPrefix = remember(activeFolderItem) {
                activeFolderItem?.let {
                    if (it.path.endsWith(File.separator)) it.path else "${it.path}${File.separator}"
                }
            }
            val explorerRowItems = remember(visibleFiles, inlineOpState) {
                buildExplorerRowItems(visibleFiles, inlineOpState)
            }

            // LazyColumn only composes visible items, and the inline create/rename
            // row can land below the fold (deep folder, many root folders expanded,
            // viewport shrunk by the Open Editors/Outline sections). Without this
            // scroll the row is never composed, so its focus request never runs and
            // tapping New File / Rename appears to do nothing. Scrolling to the top
            // also keeps the row clear of the soft keyboard (window is adjustNothing).
            LaunchedEffect(inlineOpState, explorerRowItems) {
                val inlineIndex = explorerRowItems.indexOfFirst {
                    it is ExplorerRowItem.InlineCreate || it is ExplorerRowItem.InlineRename
                }
                if (inlineIndex >= 0) {
                    explorerListState.scrollToItem(inlineIndex)
                }
            }

            // One-shot persisted scroll restore. Gated on the FULL tree list
            // being published (root fast-path indices differ from full-list
            // indices) and consumed at most once per process (ViewModel-side),
            // so drawer reopen / recomposition can never re-yank the scroll.
            var scrollRestoreAttempted by remember { mutableStateOf(false) }
            LaunchedEffect(workspaceTreeLoaded, explorerRowItems) {
                if (workspaceTreeLoaded && !scrollRestoreAttempted) {
                    scrollRestoreAttempted = true
                    val target = onConsumeTreeScrollRestore(inlineOpState != null)
                    if (target != null && explorerRowItems.isNotEmpty()) {
                        val index = target.first.coerceIn(0, explorerRowItems.lastIndex)
                        explorerListState.scrollToItem(index, target.second.coerceAtLeast(0))
                    }
                }
            }

            // Persist scroll position (debounced disk write in the ViewModel).
            // Gated on the restore attempt so the initial (0,0) emission can
            // never overwrite the stored position before it is consumed.
            LaunchedEffect(scrollRestoreAttempted) {
                if (!scrollRestoreAttempted) return@LaunchedEffect
                snapshotFlow {
                    explorerListState.firstVisibleItemIndex to
                        explorerListState.firstVisibleItemScrollOffset
                }.distinctUntilChanged().collect { (index, offset) ->
                    onTreeScrollChanged(index, offset)
                }
            }

            LazyColumn(
                state = explorerListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
            ) {
                items(explorerRowItems, key = { row ->
                    when (row) {
                        is ExplorerRowItem.Existing -> row.item.path
                        is ExplorerRowItem.InlineCreate -> "__inline_create__"
                        is ExplorerRowItem.InlineRename -> "__inline_rename_${row.item.path}__"
                    }
                }) { row ->
                    when (row) {
                        is ExplorerRowItem.InlineCreate -> {
                            val targetDir = if (row.parentPath != null) File(row.parentPath) else workspaceDir
                            InlineTreeInputRow(
                                initialText = "",
                                isFolder = row.isFolder,
                                level = row.level,
                                targetDir = targetDir,
                                isRename = false,
                                onCommit = { name ->
                                    onCreateItem(targetDir, name, row.isFolder)
                                    inlineOpState = null
                                },
                                onCancel = { inlineOpState = null }
                            )
                        }
                        is ExplorerRowItem.InlineRename -> {
                            InlineTreeInputRow(
                                initialText = row.item.name,
                                isFolder = row.item.isDirectory,
                                level = row.item.level,
                                targetDir = File(row.item.path).parentFile,
                                isRename = true,
                                onCommit = { newName ->
                                    onRenameItem(row.item, newName)
                                    inlineOpState = null
                                },
                                onCancel = { inlineOpState = null }
                            )
                        }
                        is ExplorerRowItem.Existing -> {
                            val item = row.item
                            val isCutPending = fileClipboard?.isCut == true && (
                                item.path == fileClipboard.path ||
                                    (fileClipboard.isDirectory && item.path.startsWith(fileClipboard.path + File.separator))
                            )
                            val isInsideActiveTree = activeFolderPrefix != null && item.path.startsWith(activeFolderPrefix)

                            ExplorerFileRow(
                                item = item,
                                isExpanded = expandedPaths.contains(item.path),
                                isActive = !item.isDirectory && item.path == activeTabId,
                                isCutPending = isCutPending,
                                activeIndentLevel = if (isInsideActiveTree) activeFolderItem?.level else null,
                                inlineOpState = inlineOpState,
                                isMenuOpen = contextMenuItem?.path == item.path,
                                isMenuFromButton = contextMenuFromButton,
                                touchOffset = touchOffset,
                                workspaceDir = workspaceDir,
                                canPaste = fileClipboard != null,
                                onTap = { handleRowTap(item) },
                                onLongPress = { offset ->
                                    if (inlineOpState != null) inlineOpState = null
                                    touchOffset = DpOffset(
                                        x = with(density) { offset.x.toDp() },
                                        y = with(density) { offset.y.toDp() } - 32.dp
                                    )
                                    contextMenuFromButton = false
                                    contextMenuItem = item
                                },
                                onMoreButtonClick = {
                                    contextMenuFromButton = true
                                    contextMenuItem = item
                                },
                                onDismissMenu = { contextMenuItem = null },
                                onNewFile = { startInlineCreation(isFolder = false, parentPath = item.path) },
                                onNewFolder = { startInlineCreation(isFolder = true, parentPath = item.path) },
                                onCut = { onCutItem(item) },
                                onCopy = { onCopyItem(item) },
                                onPaste = { handlePasteInto(item) },
                                onRename = { startInlineRename(item) },
                                onDelete = { onDeleteClick(item) }
                            )
                        }
                    }
                }

                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 400.dp)
                            .pointerInput(inlineOpState) {
                                detectTapGestures(
                                    onTap = {
                                        if (inlineOpState != null) inlineOpState = null
                                    },
                                    onLongPress = { offset ->
                                        if (inlineOpState != null) inlineOpState = null
                                        emptyPressPos = IntOffset(
                                            x = offset.x.roundToInt(),
                                            y = offset.y.roundToInt()
                                        )
                                        showEmptyAreaMenu = true
                                    }
                                )
                            }
                    ) {
                        if (showEmptyAreaMenu) {
                            // Zero-size anchor at the exact press point so the popup opens
                            // right above/below the finger instead of jumping to the top of the box.
                            Box(
                                modifier = Modifier
                                    .offset { emptyPressPos }
                                    .size(0.dp)
                            ) {
                                ExplorerEmptyAreaMenu(
                                    offset = DpOffset.Zero,
                                    workspaceDir = workspaceDir,
                                    canPaste = fileClipboard != null,
                                    onDismiss = { showEmptyAreaMenu = false },
                                    onNewFile = { startInlineCreation(isFolder = false, parentPath = null) },
                                    onNewFolder = { startInlineCreation(isFolder = true, parentPath = null) },
                                    onPaste = { onPasteItem(workspaceDir) },
                                    onTerminalClick = onTerminalClick
                                )
                            }
                        }
                    }
                }
            }
        }

        if (isProjectCollapsed) {
            Spacer(modifier = Modifier.weight(1f))
        }

        if (explorerState.outlineVisible) {
            OutlineSection(
                symbols = outlineSymbols,
                onSymbolSelect = onSymbolSelect,
                isCollapsed = explorerState.outlineCollapsed,
                onToggleCollapse = {
                    onExplorerStateChange { it.copy(outlineCollapsed = !it.outlineCollapsed) }
                }
            )
        }
    }
}

@Composable
private fun ExplorerProjectHeader(
    projectName: String,
    isCollapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onRefresh: () -> Unit,
    onCollapseAll: () -> Unit
) {
    val colors = LocalCrestColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .background(colors.sectionHeaderBg)
            .padding(start = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onToggleCollapse),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isCollapsed) CrestIcons.ChevronRight else CrestIcons.ChevronDown,
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = projectName.uppercase(),
                color = colors.textPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onNewFile, modifier = Modifier.size(28.dp)) {
                Icon(CrestIcons.NewFile, "New File", tint = colors.textPrimary, modifier = Modifier.size(19.dp))
            }
            IconButton(onClick = onNewFolder, modifier = Modifier.size(28.dp)) {
                Icon(CrestIcons.NewFolder, "New Folder", tint = colors.textPrimary, modifier = Modifier.size(19.dp))
            }
            IconButton(onClick = onRefresh, modifier = Modifier.size(28.dp)) {
                Icon(CrestIcons.Refresh, "Refresh Explorer", tint = colors.textPrimary, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onCollapseAll, modifier = Modifier.size(28.dp)) {
                Icon(CrestIcons.CollapseAll, "Collapse Folders", tint = colors.textPrimary, modifier = Modifier.size(19.dp))
            }
        }
    }
}

/**
 * Shared collapsible section header for the Explorer's Open Editors and
 * Outline sections, styled after [ExplorerProjectHeader].
 */
@Composable
internal fun ExplorerSectionHeader(
    title: String,
    isCollapsed: Boolean,
    onToggleCollapse: () -> Unit
) {
    val colors = LocalCrestColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .background(colors.sectionHeaderBg)
            .padding(start = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleCollapse),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isCollapsed) CrestIcons.ChevronRight else CrestIcons.ChevronDown,
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun OpenEditorsSection(
    openTabs: List<CrestTabItem>,
    activeTabId: String,
    isCollapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onEditorClick: (CrestTabItem) -> Unit
) {

    Column(modifier = Modifier.fillMaxWidth()) {
        ExplorerSectionHeader(
            title = "OPEN EDITORS",
            isCollapsed = isCollapsed,
            onToggleCollapse = onToggleCollapse
        )

        if (!isCollapsed) {
            // Capped, scrollable list: an unbounded Column here grows by 32dp per
            // open tab and, being measured before the weighted file tree, can
            // squeeze the tree (and the inline create/rename rows inside it) to
            // zero height once enough files are open.
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 160.dp)
                    .padding(vertical = 2.dp)
            ) {
                items(openTabs, key = { it.id }) { tab ->
                    OpenEditorRow(
                        tab = tab,
                        isActive = tab.id == activeTabId,
                        onClick = { onEditorClick(tab) }
                    )
                }
            }
        }
    }
}

@Composable
private fun OpenEditorRow(
    tab: CrestTabItem,
    isActive: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalCrestColors.current
    val activeRowText = if (colors.isDark) colors.textActive else Color.White
    val iconData = com.crestide.core.model.FileTypeRegistry.getFileIcon(tab.title)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .background(if (isActive) colors.selectionBg else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 8.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = iconData.first,
            contentDescription = null,
            tint = iconData.second,
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = tab.title,
            color = if (isActive) activeRowText else colors.textPrimary,
            fontSize = 13.sp,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (tab.isModified) colors.accentOrange else Color.Transparent)
        )
    }
}
