package com.crestide.core.commands

import com.crestide.ui.components.CrestTabItem
import com.crestide.ui.components.FileTreeItem
import com.crestide.workspace.ProjectFileIndex
import java.util.PriorityQueue

internal fun buildInitialFileEntries(
    openTabs: List<CrestTabItem>,
    openTabIds: Set<String>,
    projectFileIndex: ProjectFileIndex?,
    fileTreeItems: List<FileTreeItem>,
    activeExcludeRegexes: List<Regex>,
    targetLine: Int?,
    targetCol: Int?,
    onOpenFile: ((path: String, line: Int?, col: Int?) -> Unit)?
): List<QuickPickEntry> {
    val result = mutableListOf<QuickPickEntry>()
    if (openTabs.isNotEmpty()) {
        result.add(QuickPickEntry.Header("open editors"))
        openTabs.forEach { tab ->
            result.add(
                QuickPickEntry.Item(
                    id = "tab_${tab.id}",
                    label = tab.title,
                    description = tab.id.substringAfterLast('/', ""),
                    shortcut = "OPEN",
                    isModified = tab.isModified,
                    icon = QuickPickIcon.FILE,
                    onExecute = { onOpenFile?.invoke(tab.id, targetLine, targetCol) }
                )
            )
        }
    }

    val defaultFiles: List<Pair<String, String>> = if (projectFileIndex != null) {
        projectFileIndex.getAllFiles()
            .filter { !openTabIds.contains(it.path) }
            .take(40)
            .map { it.name to it.path }
    } else {
        val list = mutableListOf<Pair<String, String>>()
        for (item in fileTreeItems) {
            if (item.isDirectory || openTabIds.contains(item.path)) continue
            if (activeExcludeRegexes.any { it.containsMatchIn(item.path) }) continue
            list.add(item.name to item.path)
            if (list.size >= 40) break
        }
        list
    }

    if (defaultFiles.isNotEmpty()) {
        if (openTabs.isNotEmpty()) {
            result.add(QuickPickEntry.Header("workspace files"))
        }
        defaultFiles.forEach { (name, path) ->
            result.add(
                QuickPickEntry.Item(
                    id = "file_$path",
                    label = name,
                    description = path,
                    icon = QuickPickIcon.FILE,
                    onExecute = { onOpenFile?.invoke(path, targetLine, targetCol) }
                )
            )
        }
    }

    return result
}

/**
 * Fallback file search with bounded Top-K priority ranking for when ProjectFileIndex is not available.
 */
internal fun performFallbackFileSearch(
    fileQuery: String,
    fileTreeItems: List<FileTreeItem>,
    openTabs: List<CrestTabItem>,
    openTabIds: Set<String>,
    activeExcludeRegexes: List<Regex>,
    targetLine: Int?,
    targetCol: Int?,
    onOpenFile: ((path: String, line: Int?, col: Int?) -> Unit)?
): List<QuickPickEntry> {
    if (fileQuery.isEmpty()) {
        return buildInitialFileEntries(
            openTabs = openTabs,
            openTabIds = openTabIds,
            projectFileIndex = null,
            fileTreeItems = fileTreeItems,
            activeExcludeRegexes = activeExcludeRegexes,
            targetLine = targetLine,
            targetCol = targetCol,
            onOpenFile = onOpenFile
        )
    }

    val queryLower = fileQuery.lowercase()
    val queryHasSlash = queryLower.contains('/')
    val firstChar = queryLower[0]
    val queryLen = queryLower.length

    data class ScoredFallbackFile(
        val file: FileTreeItem,
        val isOpen: Boolean,
        val isModified: Boolean,
        val score: Int,
        val labelIndices: List<Int>
    )

    val minHeap = PriorityQueue<ScoredFallbackFile>(51, compareBy { it.score })

    for (file in fileTreeItems) {
        if (file.isDirectory) continue
        val nameLower = file.name.lowercase()
        val targetLower = if (queryHasSlash) file.path.lowercase() else nameLower

        if (targetLower.indexOf(firstChar) < 0) continue

        var qI = 0
        var tI = 0
        val tLen = targetLower.length
        while (qI < queryLen && tI < tLen) {
            if (targetLower[tI] == queryLower[qI]) qI++
            tI++
        }
        if (qI < queryLen) continue

        val path = file.path
        val isOpen = openTabIds.contains(path)
        if (!isOpen && activeExcludeRegexes.any { it.containsMatchIn(path) }) continue

        val isModified = if (isOpen) openTabs.find { it.id == path }?.isModified == true else false
        val nameMatch = QuickAccessFuzzyScorer.score(file.name, fileQuery)
        val score: Int
        val indices: List<Int>
        if (nameMatch != null) {
            score = nameMatch.score + (if (isOpen) 200 else 0)
            indices = nameMatch.matchIndices
        } else {
            val pathMatch = QuickAccessFuzzyScorer.score(file.path, fileQuery) ?: continue
            score = pathMatch.score - 100 + (if (isOpen) 200 else 0)
            indices = emptyList()
        }

        minHeap.offer(ScoredFallbackFile(file, isOpen, isModified, score, indices))
        if (minHeap.size > 50) {
            minHeap.poll()
        }
    }

    val top = mutableListOf<ScoredFallbackFile>()
    while (minHeap.isNotEmpty()) {
        top.add(minHeap.poll()!!)
    }
    top.reverse()

    return top.map { sf ->
        QuickPickEntry.Item(
            id = "search_file_${sf.file.path}",
            label = sf.file.name,
            description = sf.file.path,
            shortcut = if (sf.isOpen) "OPEN" else null,
            isModified = sf.isModified,
            icon = QuickPickIcon.FILE,
            labelMatchIndices = sf.labelIndices,
            onExecute = { onOpenFile?.invoke(sf.file.path, targetLine, targetCol) }
        )
    }
}
