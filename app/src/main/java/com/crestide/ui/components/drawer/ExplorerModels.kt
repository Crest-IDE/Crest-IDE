package com.crestide.ui.components.drawer

import com.crestide.ui.components.FileTreeItem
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

internal fun filterVisibleFiles(
    fileList: List<FileTreeItem>,
    expandedPaths: Set<String>
): List<FileTreeItem> {
    if (fileList.isEmpty()) return emptyList()
    if (expandedPaths.isEmpty()) return fileList.filter { it.level == 0 }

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
    return result
}

internal fun buildExplorerRowItems(
    visibleFiles: List<FileTreeItem>,
    inlineOpState: InlineOpState?
): List<ExplorerRowItem> {
    if (inlineOpState == null) {
        return visibleFiles.map { ExplorerRowItem.Existing(it) }
    }

    val result = ArrayList<ExplorerRowItem>(visibleFiles.size + 1)
    when (inlineOpState) {
        is InlineOpState.Rename -> {
            for (item in visibleFiles) {
                if (item.path == inlineOpState.item.path) {
                    result.add(ExplorerRowItem.InlineRename(inlineOpState.item))
                } else {
                    result.add(ExplorerRowItem.Existing(item))
                }
            }
        }
        is InlineOpState.Create -> {
            val (insertIndex, childLevel) = resolveInlineCreateInsertion(visibleFiles, inlineOpState)
            val clampedIdx = insertIndex.coerceIn(0, visibleFiles.size)
            for (i in 0 until clampedIdx) {
                result.add(ExplorerRowItem.Existing(visibleFiles[i]))
            }
            result.add(
                ExplorerRowItem.InlineCreate(
                    isFolder = inlineOpState.isFolder,
                    level = childLevel,
                    parentPath = inlineOpState.parentPath
                )
            )
            for (i in clampedIdx until visibleFiles.size) {
                result.add(ExplorerRowItem.Existing(visibleFiles[i]))
            }
        }
    }
    return result
}

private fun resolveInlineCreateInsertion(
    visibleFiles: List<FileTreeItem>,
    op: InlineOpState.Create
): Pair<Int, Int> {
    if (op.parentPath == null) {
        val index = if (op.isFolder) {
            0
        } else {
            val firstRootFileIdx = visibleFiles.indexOfFirst { it.level == 0 && !it.isDirectory }
            if (firstRootFileIdx != -1) firstRootFileIdx else visibleFiles.size
        }
        return index to 0
    }

    val parentIdx = visibleFiles.indexOfFirst { it.path == op.parentPath }
    if (parentIdx == -1) return 0 to 0

    val childLevel = visibleFiles[parentIdx].level + 1
    if (op.isFolder) return (parentIdx + 1) to childLevel

    val parentPrefix = "${op.parentPath}${File.separator}"
    val firstChildFileIdx = visibleFiles.indexOfFirst {
        it.level == childLevel && !it.isDirectory && it.path.startsWith(parentPrefix)
    }
    if (firstChildFileIdx != -1) return firstChildFileIdx to childLevel

    var lastDescendant = parentIdx
    for (i in (parentIdx + 1) until visibleFiles.size) {
        if (visibleFiles[i].path.startsWith(parentPrefix)) {
            lastDescendant = i
        } else {
            break
        }
    }
    return (lastDescendant + 1) to childLevel
}
