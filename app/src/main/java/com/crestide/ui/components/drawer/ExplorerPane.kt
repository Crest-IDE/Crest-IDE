package com.crestide.ui.components.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.FileClipboardItem
import com.crestide.ui.components.FileTreeItem
import com.crestide.ui.theme.LocalCrestColors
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
    activeTabId: String = "",
    workspaceDir: File? = null,
    fileClipboard: FileClipboardItem? = null,
    onFileSelect: (FileTreeItem) -> Unit = {},
    onCreateItem: (parentDir: File?, name: String, isFolder: Boolean) -> Unit = { _, _, _ -> },
    onRenameItem: (item: FileTreeItem, newName: String) -> Unit = { _, _ -> },
    onCutItem: (FileTreeItem) -> Unit = {},
    onCopyItem: (FileTreeItem) -> Unit = {},
    onPasteItem: (targetDir: File?) -> Unit = {},
    onRefreshClick: () -> Unit = {},
    onDeleteClick: (FileTreeItem) -> Unit = {},
    onTerminalClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var isProjectCollapsed by remember { mutableStateOf(false) }
    var expandedPaths by remember { mutableStateOf(setOf<String>()) }
    var activeFolderTreePath by remember { mutableStateOf<String?>(null) }
    var contextMenuItem by remember { mutableStateOf<FileTreeItem?>(null) }
    var contextMenuFromButton by remember { mutableStateOf(false) }
    var showEmptyAreaMenu by remember { mutableStateOf(false) }
    var inlineOpState by remember { mutableStateOf<InlineOpState?>(null) }
    val density = LocalDensity.current
    var touchOffset by remember { mutableStateOf(DpOffset.Zero) }
    var emptyPressPos by remember { mutableStateOf(IntOffset.Zero) }

    fun startInlineCreation(isFolder: Boolean, parentPath: String? = null) {
        if (parentPath != null) {
            expandedPaths = expandedPaths + parentPath
            activeFolderTreePath = parentPath
        }
        inlineOpState = InlineOpState.Create(isFolder, parentPath)
    }

    fun startInlineRename(item: FileTreeItem) {
        inlineOpState = InlineOpState.Rename(item)
    }

    fun handlePasteInto(item: FileTreeItem) {
        val targetDir = if (item.isDirectory) {
            if (fileClipboard?.path != item.path) {
                expandedPaths = expandedPaths + item.path
                activeFolderTreePath = item.path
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
                expandedPaths = expandedPaths - item.path
                val activeMatchesSubtree = activeFolderTreePath == item.path ||
                    (activeFolderTreePath != null && activeFolderTreePath!!.startsWith("${item.path}${File.separator}"))
                if (activeMatchesSubtree) {
                    val parentPath = item.path.substringBeforeLast(File.separatorChar, "")
                    activeFolderTreePath = if (parentPath.isNotEmpty() && expandedPaths.contains(parentPath)) parentPath else null
                }
            } else {
                expandedPaths = expandedPaths + item.path
                activeFolderTreePath = item.path
            }
        } else {
            onFileSelect(item)
            val parentPath = item.path.substringBeforeLast(File.separatorChar, "")
            if (parentPath.isNotEmpty() && expandedPaths.contains(parentPath)) {
                activeFolderTreePath = parentPath
            }
        }
    }

    LaunchedEffect(activeTabId, fileList) {
        if (activeFolderTreePath == null && activeTabId.isNotEmpty()) {
            val parentPath = activeTabId.substringBeforeLast(File.separatorChar, "")
            if (parentPath.isNotEmpty() && expandedPaths.contains(parentPath) && fileList.any { it.path == parentPath && it.isDirectory }) {
                activeFolderTreePath = parentPath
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
        }

        ExplorerProjectHeader(
            projectName = projectName,
            isCollapsed = isProjectCollapsed,
            onToggleCollapse = { isProjectCollapsed = !isProjectCollapsed },
            onNewFile = { startInlineCreation(isFolder = false, parentPath = null) },
            onNewFolder = { startInlineCreation(isFolder = true, parentPath = null) },
            onRefresh = onRefreshClick,
            onCollapseAll = {
                expandedPaths = emptySet()
                activeFolderTreePath = null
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

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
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
