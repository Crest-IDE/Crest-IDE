package com.crestide.ui.components.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.model.FileTypeRegistry
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.CrestColors
import com.crestide.ui.theme.LocalCrestColors
import com.crestide.workspace.FileTextSearchResult
import com.crestide.workspace.TextSearchMatch
import com.crestide.workspace.TextSearchSummary

internal sealed interface SearchResultRow {
    data class FileHeader(
        val fileResult: FileTextSearchResult,
        val isExpanded: Boolean
    ) : SearchResultRow

    data class MatchLine(
        val filePath: String,
        val match: TextSearchMatch,
        val matchIndexInFile: Int
    ) : SearchResultRow
}

@Composable
internal fun SearchResultsSection(
    searchQuery: String,
    searchSummary: TextSearchSummary,
    isSearching: Boolean,
    allCollapsed: Boolean,
    resultRows: List<SearchResultRow>,
    listState: LazyListState,
    onToggleCollapseAll: () -> Unit,
    onToggleFileExpand: (filePath: String, isCurrentlyExpanded: Boolean) -> Unit,
    onMatchClick: (path: String, line: Int, col: Int) -> Unit,
    onEmptyAreaTap: () -> Unit
) {
    val colors = LocalCrestColors.current

    if (searchQuery.isBlank() || searchSummary.invalidRegexError != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onEmptyAreaTap() })
                }
        )
        return
    }

    SearchResultsSummaryBar(
        totalMatchCount = searchSummary.totalMatchCount,
        limitHit = searchSummary.limitHit,
        fileCount = searchSummary.fileResults.size,
        allCollapsed = allCollapsed,
        onToggleCollapseAll = onToggleCollapseAll
    )

    if (searchSummary.fileResults.isEmpty() && !isSearching) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onEmptyAreaTap() })
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No results found for '$searchQuery'.",
                color = colors.textSecondary,
                fontSize = 12.sp
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize()
    ) {
        items(
            items = resultRows,
            key = { row ->
                when (row) {
                    is SearchResultRow.FileHeader -> "file:${row.fileResult.filePath}"
                    is SearchResultRow.MatchLine ->
                        "match:${row.filePath}:${row.match.lineNumber}:${row.match.column}:${row.matchIndexInFile}"
                }
            },
            contentType = { row ->
                when (row) {
                    is SearchResultRow.FileHeader -> "search_file_header"
                    is SearchResultRow.MatchLine -> "search_match_line"
                }
            }
        ) { row ->
            when (row) {
                is SearchResultRow.FileHeader -> {
                    SearchFileHeaderRow(
                        fileResult = row.fileResult,
                        isExpanded = row.isExpanded,
                        onToggleExpand = {
                            onToggleFileExpand(row.fileResult.filePath, row.isExpanded)
                        }
                    )
                }
                is SearchResultRow.MatchLine -> {
                    SearchMatchRow(
                        match = row.match,
                        onClick = {
                            onMatchClick(row.filePath, row.match.lineNumber, row.match.column)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultsSummaryBar(
    totalMatchCount: Int,
    limitHit: Boolean,
    fileCount: Int,
    allCollapsed: Boolean,
    onToggleCollapseAll: () -> Unit
) {
    val colors = LocalCrestColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$totalMatchCount${if (limitHit) "+" else ""} results in $fileCount files",
            color = colors.textSecondary,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        if (fileCount > 0) {
            IconButton(
                onClick = onToggleCollapseAll,
                modifier = Modifier.size(20.dp)
            ) {
                Icon(
                    imageVector = if (allCollapsed) CrestIcons.ChevronUpDown else CrestIcons.CollapseAll,
                    contentDescription = if (allCollapsed) "Expand All" else "Collapse All",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun SearchFileHeaderRow(
    fileResult: FileTextSearchResult,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val colors = LocalCrestColors.current
    val iconData = remember(fileResult.fileName) { FileTypeRegistry.getFileIcon(fileResult.fileName) }
    val parentFolder = remember(fileResult.relativePath) {
        fileResult.relativePath.substringBeforeLast('/', "").let {
            if (it == fileResult.relativePath) "" else it
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(vertical = 5.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (isExpanded) CrestIcons.ChevronDown else CrestIcons.ChevronRight,
            contentDescription = if (isExpanded) "Collapse file matches" else "Expand file matches",
            tint = colors.textSecondary,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = iconData.first,
            contentDescription = null,
            tint = iconData.second,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = fileResult.fileName,
                color = colors.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (parentFolder.isEmpty()) {
                    Modifier.weight(1f, fill = false)
                } else {
                    Modifier.widthIn(max = 150.dp)
                }
            )
            if (parentFolder.isNotEmpty()) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = parentFolder,
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .background(colors.buttonSecondaryBg, RoundedCornerShape(10.dp))
                .padding(horizontal = 6.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = fileResult.matches.size.toString(),
                color = if (colors.isDark) colors.textPrimary else Color.White,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun SearchMatchRow(
    match: TextSearchMatch,
    onClick: () -> Unit
) {
    val colors = LocalCrestColors.current
    val previewText = remember(match, colors) { buildMatchPreviewText(match, colors) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(start = 9.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(colors.treeIndentGuide.copy(alpha = 0.45f))
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${match.lineNumber}:",
                color = colors.textSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(end = 6.dp)
            )
            Text(
                text = previewText,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private fun buildMatchPreviewText(
    match: TextSearchMatch,
    colors: CrestColors
): AnnotatedString {
    val highlightBg = if (colors.isDark) colors.selectionBg else colors.focusBorder.copy(alpha = 0.2f)
    val highlightFg = if (colors.isDark) colors.textActive else colors.accentBlue

    return buildAnnotatedString {
        withStyle(SpanStyle(color = colors.textPrimary)) {
            append(match.before)
        }
        withStyle(
            SpanStyle(
                color = highlightFg,
                fontWeight = FontWeight.Bold,
                background = highlightBg
            )
        ) {
            append(match.matchText)
        }
        withStyle(SpanStyle(color = colors.textPrimary)) {
            append(match.after)
        }
    }
}
