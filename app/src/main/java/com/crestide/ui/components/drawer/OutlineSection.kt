package com.crestide.ui.components.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.CrestColors
import com.crestide.ui.theme.LocalCrestColors

enum class OutlineSymbolKind {
    CLASS,
    INTERFACE,
    FUNCTION,
    METHOD,
    VARIABLE,
    CONSTANT,
    PROPERTY,
    OTHER
}

/**
 * One document symbol row in the Explorer Outline section.
 *
 * [line] and [column] are the 1-based editor coordinates used to jump to
 * the symbol; [depth] controls nesting indentation.
 */
data class OutlineSymbolEntry(
    val name: String,
    val kind: OutlineSymbolKind = OutlineSymbolKind.OTHER,
    val depth: Int = 0,
    val line: Int,
    val column: Int = 1,
    val isActive: Boolean = false
)

/**
 * Collapsible OUTLINE section pinned at the bottom of the Explorer pane.
 *
 * Symbols come from the caller; when none are available (no symbol
 * provider is wired up yet) it shows a plain empty state instead of any
 * placeholder data.
 */
@Composable
fun OutlineSection(
    symbols: List<OutlineSymbolEntry> = emptyList(),
    onSymbolSelect: (OutlineSymbolEntry) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // rememberSaveable: survives the drawer content leaving composition on close.
    var isCollapsed by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        ExplorerSectionHeader(
            title = "OUTLINE",
            isCollapsed = isCollapsed,
            onToggleCollapse = { isCollapsed = !isCollapsed }
        )

        if (!isCollapsed) {
            if (symbols.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = "No symbols found",
                        color = LocalCrestColors.current.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Keep the bottom section bounded so it cannot starve the
                        // weighted file tree above it of height.
                        .heightIn(max = 160.dp)
                        .padding(vertical = 2.dp)
                ) {
                    items(
                        items = symbols,
                        key = { "${it.line}:${it.column}:${it.depth}:${it.name}" }
                    ) { symbol ->
                        OutlineSymbolRow(
                            symbol = symbol,
                            onClick = { onSymbolSelect(symbol) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutlineSymbolRow(
    symbol: OutlineSymbolEntry,
    onClick: () -> Unit
) {
    val colors = LocalCrestColors.current
    val activeRowText = if (colors.isDark) colors.textActive else Color.White
    val (icon, tint) = outlineSymbolIcon(symbol.kind, colors)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .background(if (symbol.isActive) colors.selectionBg else Color.Transparent)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = (symbol.depth.coerceAtLeast(0) * 12 + 8).dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = symbol.name,
                color = if (symbol.isActive) activeRowText else colors.textPrimary,
                fontSize = 13.sp,
                fontWeight = if (symbol.isActive) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private fun outlineSymbolIcon(kind: OutlineSymbolKind, colors: CrestColors): Pair<ImageVector, Color> =
    when (kind) {
        OutlineSymbolKind.CLASS -> CrestIcons.Box to colors.accentYellow
        OutlineSymbolKind.INTERFACE -> CrestIcons.Triangle to colors.accentYellow
        OutlineSymbolKind.FUNCTION -> CrestIcons.Code to colors.accentBlue
        OutlineSymbolKind.METHOD -> CrestIcons.PlayOutlined to colors.accentBlue
        OutlineSymbolKind.VARIABLE -> CrestIcons.AtSign to colors.accentGreen
        OutlineSymbolKind.CONSTANT -> CrestIcons.Hash to colors.accentOrange
        OutlineSymbolKind.PROPERTY -> CrestIcons.Circle to colors.accentBlue
        OutlineSymbolKind.OTHER -> CrestIcons.FileCode to colors.textSecondary
    }
