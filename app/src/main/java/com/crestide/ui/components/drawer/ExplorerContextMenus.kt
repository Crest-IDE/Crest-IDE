package com.crestide.ui.components.drawer

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.DpOffset
import com.crestide.core.platform.ClipboardHelper
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.ContextMenuSeparator
import com.crestide.ui.components.FileTreeItem
import java.io.File

@Composable
internal fun ExplorerEmptyAreaMenu(
    offset: DpOffset,
    workspaceDir: File?,
    canPaste: Boolean,
    onDismiss: () -> Unit,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onPaste: () -> Unit,
    onTerminalClick: () -> Unit
) {
    val context = LocalContext.current

    ContextMenu(
        expanded = true,
        offset = offset,
        onDismissRequest = onDismiss
    ) {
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
                ClipboardHelper.copyText(context, workspaceDir?.absolutePath ?: "", "path")
                Toast.makeText(context, "Workspace path copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        )
        ContextMenuSeparator()
        ContextMenuItem(
            text = "Open in Integrated Terminal",
            icon = CrestIcons.TerminalAlt,
            onClick = {
                onDismiss()
                onTerminalClick()
            }
        )
    }
}

@Composable
internal fun ExplorerItemContextMenu(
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
