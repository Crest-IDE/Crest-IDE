package com.crestide.ui.components.drawer

import android.widget.Toast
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.model.FileTypeRegistry
import com.crestide.core.platform.ClipboardHelper
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.FileClipboardItem
import com.crestide.ui.components.FileTreeItem
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.ContextMenuSeparator
import java.io.File

sealed interface InlineOpState {
    data class Create(val isFolder: Boolean, val parentPath: String? = null) : InlineOpState
    data class Rename(val item: FileTreeItem) : InlineOpState
}

sealed interface ExplorerRowItem {
    data class Existing(val item: FileTreeItem) : ExplorerRowItem
    data class InlineCreate(val isFolder: Boolean, val level: Int, val parentPath: String?) : ExplorerRowItem
    data class InlineRename(val item: FileTreeItem) : ExplorerRowItem
}

/**
 * VS Code Primary Explorer Pane.
 * Handles:
 * - Upper Explorer section title.
 * - Collapsible root workspace project header with action buttons (New File, New Folder, Refresh, Collapse All).
 * - Full interactive tree list with VS Code Seti icons and indent guide lines.
 * - Inline file / folder creation and rename rows.
 * - Context menus for individual tree items and empty workspace background.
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
    var emptyAreaHeightPx by remember { mutableIntStateOf(0) }
    var inlineOpState by remember { mutableStateOf<InlineOpState?>(null) }
    val density = LocalDensity.current
    var touchOffset by remember { mutableStateOf(DpOffset.Zero) }
    var emptyAreaOffset by remember { mutableStateOf(DpOffset.Zero) }
    val context = LocalContext.current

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

    // Sync active tree with active file tab if no tree was explicitly focused yet
    LaunchedEffect(activeTabId, fileList) {
        if (activeFolderTreePath == null && activeTabId.isNotEmpty()) {
            val parentPath = activeTabId.substringBeforeLast(File.separatorChar, "")
            if (parentPath.isNotEmpty() && expandedPaths.contains(parentPath) && fileList.any { it.path == parentPath && it.isDirectory }) {
                activeFolderTreePath = parentPath
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(DrawerTheme.SideBarBg)
    ) {
        // ---------------------------------------------------------
        // 1. Explorer Header (Clean VS Code title bar)
        // ---------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "EXPLORER",
                color = DrawerTheme.SideBarTitle,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp
            )
        }

        // ---------------------------------------------------------
        // 2. Collapsible Root Project Accordion Bar (with Action Buttons)
        // ---------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .background(DrawerTheme.SectionHeaderBg)
                .padding(start = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable { isProjectCollapsed = !isProjectCollapsed },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isProjectCollapsed) CrestIcons.ChevronRight else CrestIcons.ChevronDown,
                    contentDescription = null,
                    tint = DrawerTheme.SectionHeaderFg,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = projectName.uppercase(),
                    color = DrawerTheme.SectionHeaderFg,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Action Buttons on Root Workspace Bar
            Row(verticalAlignment = Alignment.CenterVertically) {
                // New File
                IconButton(
                    onClick = { startInlineCreation(isFolder = false, parentPath = null) },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.NewFile,
                        contentDescription = "New File",
                        tint = DrawerTheme.TextPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                // New Folder
                IconButton(
                    onClick = { startInlineCreation(isFolder = true, parentPath = null) },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.NewFolder,
                        contentDescription = "New Folder",
                        tint = DrawerTheme.TextPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                // Refresh
                IconButton(
                    onClick = onRefreshClick,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Refresh,
                        contentDescription = "Refresh Explorer",
                        tint = DrawerTheme.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // Collapse All
                IconButton(
                    onClick = {
                        expandedPaths = emptySet()
                        activeFolderTreePath = null
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.CollapseAll,
                        contentDescription = "Collapse Folders",
                        tint = DrawerTheme.TextPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        // ---------------------------------------------------------
        // 3. File Tree List
        // ---------------------------------------------------------
        if (!isProjectCollapsed) {
            val visibleFiles = remember(fileList, expandedPaths) {
                if (fileList.isEmpty()) {
                    emptyList()
                } else if (expandedPaths.isEmpty()) {
                    fileList.filter { it.level == 0 }
                } else {
                    val result = ArrayList<FileTreeItem>(fileList.size.coerceAtMost(256))
                    var skipLevel = Int.MAX_VALUE
                    for (item in fileList) {
                        if (item.level <= skipLevel) {
                            skipLevel = Int.MAX_VALUE
                            result.add(item)
                            if (item.isDirectory && !expandedPaths.contains(item.path)) {
                                skipLevel = item.level
                            }
                        }
                    }
                    result
                }
            }

            val activeFolderItem = remember(activeFolderTreePath, visibleFiles, expandedPaths) {
                if (activeFolderTreePath == null) null
                else {
                    val folder = visibleFiles.find { it.path == activeFolderTreePath && it.isDirectory }
                    if (folder != null && expandedPaths.contains(folder.path)) folder else null
                }
            }

            val activeFolderPrefix = remember(activeFolderItem) {
                activeFolderItem?.let {
                    if (it.path.endsWith(File.separator)) it.path else "${it.path}${File.separator}"
                }
            }

            val explorerRowItems = remember(visibleFiles, inlineOpState) {
                val result = mutableListOf<ExplorerRowItem>()
                val op = inlineOpState
                if (op == null) {
                    visibleFiles.mapTo(result) { ExplorerRowItem.Existing(it) }
                } else {
                    when (op) {
                        is InlineOpState.Rename -> {
                            for (item in visibleFiles) {
                                if (item.path == op.item.path) {
                                    result.add(ExplorerRowItem.InlineRename(op.item))
                                } else {
                                    result.add(ExplorerRowItem.Existing(item))
                                }
                            }
                        }
                        is InlineOpState.Create -> {
                            val insertIndex: Int
                            val childLevel: Int
                            if (op.parentPath == null) {
                                childLevel = 0
                                if (op.isFolder) {
                                    insertIndex = 0
                                } else {
                                    val firstRootFileIdx = visibleFiles.indexOfFirst { it.level == 0 && !it.isDirectory }
                                    insertIndex = if (firstRootFileIdx != -1) firstRootFileIdx else visibleFiles.size
                                }
                            } else {
                                val parentIdx = visibleFiles.indexOfFirst { it.path == op.parentPath }
                                if (parentIdx != -1) {
                                    val parentItem = visibleFiles[parentIdx]
                                    childLevel = parentItem.level + 1
                                    val parentPrefix = "${op.parentPath}${File.separator}"
                                    if (op.isFolder) {
                                        insertIndex = parentIdx + 1
                                    } else {
                                        val firstChildFileIdx = visibleFiles.indexOfFirst {
                                            it.level == childLevel && !it.isDirectory && it.path.startsWith(parentPrefix)
                                        }
                                        if (firstChildFileIdx != -1) {
                                            insertIndex = firstChildFileIdx
                                        } else {
                                            var lastDescendant = parentIdx
                                            for (i in (parentIdx + 1) until visibleFiles.size) {
                                                if (visibleFiles[i].path.startsWith(parentPrefix)) {
                                                    lastDescendant = i
                                                } else {
                                                    break
                                                }
                                            }
                                            insertIndex = lastDescendant + 1
                                        }
                                    }
                                } else {
                                    childLevel = 0
                                    insertIndex = 0
                                }
                            }
                            val clampedIdx = insertIndex.coerceIn(0, visibleFiles.size)
                            for (i in 0 until clampedIdx) {
                                result.add(ExplorerRowItem.Existing(visibleFiles[i]))
                            }
                            result.add(ExplorerRowItem.InlineCreate(isFolder = op.isFolder, level = childLevel, parentPath = op.parentPath))
                            for (i in clampedIdx until visibleFiles.size) {
                                result.add(ExplorerRowItem.Existing(visibleFiles[i]))
                            }
                        }
                    }
                }
                result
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
                                onCancel = {
                                    inlineOpState = null
                                }
                            )
                        }
                        is ExplorerRowItem.InlineRename -> {
                            val targetDir = File(row.item.path).parentFile
                            InlineTreeInputRow(
                                initialText = row.item.name,
                                isFolder = row.item.isDirectory,
                                level = row.item.level,
                                targetDir = targetDir,
                                isRename = true,
                                onCommit = { newName ->
                                    onRenameItem(row.item, newName)
                                    inlineOpState = null
                                },
                                onCancel = {
                                    inlineOpState = null
                                }
                            )
                        }
                        is ExplorerRowItem.Existing -> {
                            val item = row.item
                            val isFolder = item.isDirectory
                            val isExpanded = expandedPaths.contains(item.path)
                            val isActive = !isFolder && item.path == activeTabId
                            val isCutPending = fileClipboard?.isCut == true && (
                                item.path == fileClipboard.path ||
                                    (fileClipboard.isDirectory && item.path.startsWith(fileClipboard.path + File.separator))
                            )

                            val isInsideActiveTree = activeFolderPrefix != null && item.path.startsWith(activeFolderPrefix)

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(32.dp)
                                    .alpha(if (isCutPending) 0.5f else 1f)
                                    .background(if (isActive) DrawerTheme.ListSelectionBg else Color.Transparent)
                                    .pointerInput(item.path, isExpanded, inlineOpState) {
                                        detectTapGestures(
                                            onTap = {
                                                if (inlineOpState != null) {
                                                    inlineOpState = null
                                                    return@detectTapGestures
                                                }
                                                if (isFolder) {
                                                    if (expandedPaths.contains(item.path)) {
                                                        expandedPaths = expandedPaths - item.path
                                                        if (activeFolderTreePath == item.path || (activeFolderTreePath != null && activeFolderTreePath!!.startsWith("${item.path}${File.separator}"))) {
                                                            val parentPath = item.path.substringBeforeLast(File.separatorChar, "")
                                                            val isParentExpanded = parentPath.isNotEmpty() && expandedPaths.contains(parentPath)
                                                            activeFolderTreePath = if (isParentExpanded) parentPath else null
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
                                            },
                                            onLongPress = { offset ->
                                                if (inlineOpState != null) {
                                                    inlineOpState = null
                                                }
                                                touchOffset = DpOffset(
                                                    x = with(density) { offset.x.toDp() },
                                                    y = with(density) { offset.y.toDp() } - 32.dp
                                                )
                                                contextMenuFromButton = false
                                                contextMenuItem = item
                                            }
                                        )
                                    }
                            ) {
                                // 1. VS Code Active Indent Guide Line
                                if (isInsideActiveTree && activeFolderItem != null) {
                                    val guideX = (activeFolderItem.level * 14 + 17).dp
                                    Box(
                                        modifier = Modifier
                                            .padding(start = guideX)
                                            .width(1.dp)
                                            .fillMaxHeight()
                                            .background(DrawerTheme.TreeIndentGuideActive)
                                    )
                                }

                                // 2. Tree Item Content Row
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(start = (item.level * 14 + 8).dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier.size(18.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isFolder) {
                                            Icon(
                                                imageVector = if (isExpanded) CrestIcons.ChevronDown else CrestIcons.ChevronRight,
                                                contentDescription = null,
                                                tint = DrawerTheme.ActivityBarInactive,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        } else {
                                            val iconData = FileTypeRegistry.getFileIcon(item.name)
                                            Icon(
                                                imageVector = iconData.first,
                                                contentDescription = null,
                                                tint = iconData.second,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    // Name
                                    Text(
                                        text = item.name,
                                        color = if (isActive) DrawerTheme.TextActive else DrawerTheme.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )

                                    Spacer(modifier = Modifier.width(4.dp))

                                    // Mobile touch context menu action (pinned to far right edge)
                                    Box {
                                        IconButton(
                                            onClick = {
                                                contextMenuFromButton = true
                                                contextMenuItem = item
                                            },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(
                                                imageVector = CrestIcons.KebabVertical,
                                                contentDescription = "More actions",
                                                tint = if (isActive) DrawerTheme.TextActive.copy(alpha = 0.7f) else DrawerTheme.ActivityBarInactive.copy(alpha = 0.45f),
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }

                                        if (contextMenuItem?.path == item.path && contextMenuFromButton) {
                                            ExplorerItemContextMenu(
                                                item = item,
                                                offset = DpOffset.Zero,
                                                workspaceDir = workspaceDir,
                                                canPaste = fileClipboard != null,
                                                onDismiss = { contextMenuItem = null },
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

                                if (contextMenuItem?.path == item.path && !contextMenuFromButton) {
                                    ExplorerItemContextMenu(
                                        item = item,
                                        offset = touchOffset,
                                        workspaceDir = workspaceDir,
                                        canPaste = fileClipboard != null,
                                        onDismiss = { contextMenuItem = null },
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
                    }
                }

                // Empty / Blank Area of Explorer (VS Code Root Context Menu)
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 400.dp)
                            .onSizeChanged { emptyAreaHeightPx = it.height }
                            .pointerInput(inlineOpState) {
                                detectTapGestures(
                                    onTap = {
                                        if (inlineOpState != null) {
                                            inlineOpState = null
                                        }
                                    },
                                    onLongPress = { offset ->
                                        if (inlineOpState != null) {
                                            inlineOpState = null
                                        }
                                        emptyAreaOffset = DpOffset(
                                            x = with(density) { offset.x.toDp() },
                                            y = with(density) { (offset.y - emptyAreaHeightPx).toDp() }
                                        )
                                        showEmptyAreaMenu = true
                                    }
                                )
                            }
                    ) {
                        if (showEmptyAreaMenu) {
                            ContextMenu(
                                expanded = true,
                                offset = emptyAreaOffset,
                                onDismissRequest = { showEmptyAreaMenu = false }
                            ) {
                                ContextMenuItem(
                                    text = "New File...",
                                    icon = CrestIcons.NewFile,
                                    onClick = {
                                        showEmptyAreaMenu = false
                                        startInlineCreation(isFolder = false, parentPath = null)
                                    }
                                )
                                ContextMenuItem(
                                    text = "New Folder...",
                                    icon = CrestIcons.NewFolder,
                                    onClick = {
                                        showEmptyAreaMenu = false
                                        startInlineCreation(isFolder = true, parentPath = null)
                                    }
                                )
                                ContextMenuSeparator()
                                ContextMenuItem(
                                    text = "Paste",
                                    icon = CrestIcons.FileTextOutlined,
                                    shortcut = "Ctrl+V",
                                    enabled = fileClipboard != null,
                                    onClick = {
                                        showEmptyAreaMenu = false
                                        onPasteItem(workspaceDir)
                                    }
                                )
                                ContextMenuSeparator()
                                ContextMenuItem(
                                    text = "Copy Path",
                                    icon = CrestIcons.Link,
                                    onClick = {
                                        showEmptyAreaMenu = false
                                        ClipboardHelper.copyText(context, workspaceDir?.absolutePath ?: "", "path")
                                        Toast.makeText(context, "Workspace path copied to clipboard", Toast.LENGTH_SHORT).show()
                                    }
                                )
                                ContextMenuSeparator()
                                ContextMenuItem(
                                    text = "Open in Integrated Terminal",
                                    icon = CrestIcons.TerminalAlt,
                                    onClick = {
                                        showEmptyAreaMenu = false
                                        onTerminalClick()
                                    }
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
private fun ExplorerItemContextMenu(
    item: FileTreeItem,
    offset: DpOffset,
    workspaceDir: File?,
    canPaste: Boolean,
    onDismiss: () -> Unit,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current

    ContextMenu(
        expanded = true,
        offset = offset,
        onDismissRequest = onDismiss
    ) {
        if (item.isDirectory) {
            ContextMenuItem(
                text = "New File...",
                icon = CrestIcons.NewFile,
                onClick = {
                    onDismiss()
                    onNewFile()
                }
            )
            ContextMenuItem(
                text = "New Folder...",
                icon = CrestIcons.NewFolder,
                onClick = {
                    onDismiss()
                    onNewFolder()
                }
            )
            ContextMenuSeparator()
        }

        ContextMenuItem(
            text = "Cut",
            icon = CrestIcons.Scissors,
            shortcut = "Ctrl+X",
            onClick = {
                onDismiss()
                onCut()
            }
        )
        ContextMenuItem(
            text = "Copy",
            icon = CrestIcons.Copy,
            shortcut = "Ctrl+C",
            onClick = {
                onDismiss()
                onCopy()
            }
        )
        ContextMenuItem(
            text = "Paste",
            icon = CrestIcons.FileTextOutlined,
            shortcut = "Ctrl+V",
            enabled = canPaste,
            onClick = {
                onDismiss()
                onPaste()
            }
        )

        ContextMenuSeparator()

        ContextMenuItem(
            text = "Copy Path",
            icon = CrestIcons.Link,
            onClick = {
                onDismiss()
                ClipboardHelper.copyText(context, item.path, "path")
                Toast.makeText(context, "Path copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        )
        ContextMenuItem(
            text = "Copy Relative Path",
            icon = CrestIcons.FileCode,
            onClick = {
                onDismiss()
                val relPath = if (workspaceDir != null) {
                    try {
                        File(item.path).relativeTo(workspaceDir).path
                    } catch (_: Exception) {
                        item.name
                    }
                } else item.name
                ClipboardHelper.copyText(context, relPath, "relative_path")
                Toast.makeText(context, "Relative path copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        )

        ContextMenuSeparator()

        ContextMenuItem(
            text = "Rename...",
            icon = CrestIcons.Pencil,
            shortcut = "F2",
            onClick = {
                onDismiss()
                onRename()
            }
        )
        ContextMenuItem(
            text = "Delete",
            icon = CrestIcons.Trash,
            shortcut = "Del",
            isDestructive = true,
            onClick = {
                onDismiss()
                onDelete()
            }
        )
    }
}
