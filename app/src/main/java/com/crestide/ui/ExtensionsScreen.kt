package com.crestide.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.ExtensionSystemManager
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.ui.components.extensions.ExtensionCard
import com.crestide.ui.theme.CrestAccentPrimary
import com.crestide.ui.theme.CrestBackground
import com.crestide.ui.theme.CrestBorder
import com.crestide.ui.theme.CrestSurface
import com.crestide.ui.theme.CrestTextActive
import com.crestide.ui.theme.CrestTextPrimary
import com.crestide.ui.theme.CrestTextSecondary

private enum class ExtensionFilter(val label: String) {
    ALL("All"),
    ENABLED("Enabled"),
    DISABLED("Disabled")
}

private enum class ExtensionCategory(val label: String) {
    ALL("All"),
    COMMANDS("Commands"),
    LANGUAGES("Languages"),
    THEMES("Themes")
}

/**
 * Port of Zed's `ExtensionsPage` (`crates/extensions_ui/src/extensions_ui.rs`).
 * Renders as a full center-pane screen with header, search bar + 3-way segmented filter,
 * scrollable category chips, and Zed-style extension cards.
 */
@Composable
fun ExtensionsScreen(
    extensionSystem: ExtensionSystemManager,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extensions by extensionSystem.registry.extensions.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(ExtensionFilter.ALL) }
    var selectedCategory by remember { mutableStateOf(ExtensionCategory.ALL) }

    val filteredExtensions = remember(extensions, searchQuery, selectedFilter, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        extensions.filter { ext ->
            val matchesFilter = when (selectedFilter) {
                ExtensionFilter.ALL -> true
                ExtensionFilter.ENABLED -> ext.isEnabled
                ExtensionFilter.DISABLED -> !ext.isEnabled
            }
            val matchesCategory = when (selectedCategory) {
                ExtensionCategory.ALL -> true
                ExtensionCategory.COMMANDS -> ext.manifest.contributes.commands.isNotEmpty()
                ExtensionCategory.LANGUAGES -> ext.manifest.contributes.languages.isNotEmpty()
                ExtensionCategory.THEMES -> ext.manifest.contributes.themes.isNotEmpty()
            }
            val matchesQuery = q.isEmpty() ||
                ext.manifest.name.lowercase().contains(q) ||
                ext.id.lowercase().contains(q) ||
                ext.manifest.description.lowercase().contains(q) ||
                ext.manifest.publisher.lowercase().contains(q)
            matchesFilter && matchesCategory && matchesQuery
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = CrestBackground
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header + Search + Segmented Filter
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, start = 16.dp, end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Extensions",
                        color = CrestTextActive,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { extensionSystem.registry.refresh() },
                            modifier = Modifier.height(30.dp),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, CrestBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = Color.Transparent,
                                contentColor = CrestTextPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh Extensions",
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = "Refresh", fontSize = 12.sp)
                        }

                        IconButton(
                            onClick = onClose,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close Extensions",
                                tint = CrestTextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Search input + 3-segment toggle (matches Zed's 30.dp height alignment)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExtensionSearchBox(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        modifier = Modifier.weight(1f)
                    )

                    ExtensionSegmentedFilter(
                        selected = selectedFilter,
                        onSelect = { selectedFilter = it }
                    )
                }
            }

            // Category Filter Chip Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExtensionCategory.entries.forEach { category ->
                    val isSelected = selectedCategory == category
                    val chipShape = RoundedCornerShape(6.dp)
                    Box(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(
                                if (isSelected) CrestAccentPrimary.copy(alpha = 0.18f)
                                else Color.Transparent
                            )
                            .border(
                                1.dp,
                                if (isSelected) CrestAccentPrimary else CrestBorder,
                                chipShape
                            )
                            .clickable { selectedCategory = category }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = category.label,
                            color = if (isSelected) CrestTextActive else CrestTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = CrestBorder)

            // Extension Cards List
            if (filteredExtensions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (extensions.isEmpty()) {
                            "No extensions installed in ${extensionSystem.extensionsDir.name}/"
                        } else {
                            "No extensions match your current filter."
                        },
                        color = CrestTextSecondary,
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(filteredExtensions, key = { it.id }) { ext ->
                        ExtensionCard(
                            extension = ext,
                            onToggleEnabled = { target ->
                                toggleExtensionState(extensionSystem, target)
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun toggleExtensionState(
    extensionSystem: ExtensionSystemManager,
    extension: InstalledExtension
) {
    if (extension.isEnabled) {
        extensionSystem.host.deactivate(extension.id)
        extensionSystem.registry.updateState(extension.id, ExtensionState.DISABLED)
    } else {
        extensionSystem.registry.updateState(extension.id, ExtensionState.INSTALLED)
        extensionSystem.host.activate(extension.id)
    }
}

@Composable
private fun ExtensionSearchBox(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(shape)
            .background(CrestSurface)
            .border(1.dp, CrestBorder, shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = CrestTextSecondary,
            modifier = Modifier.size(14.dp)
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = "Search extensions...",
                    color = CrestTextSecondary,
                    fontSize = 12.sp
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = CrestTextActive, fontSize = 12.sp),
                cursorBrush = SolidColor(CrestAccentPrimary),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Clear Search",
                tint = CrestTextSecondary,
                modifier = Modifier
                    .size(14.dp)
                    .clickable { onQueryChange("") }
            )
        }
    }
}

@Composable
private fun ExtensionSegmentedFilter(
    selected: ExtensionFilter,
    onSelect: (ExtensionFilter) -> Unit
) {
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(shape)
            .border(1.dp, CrestBorder, shape)
            .background(CrestSurface),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ExtensionFilter.entries.forEachIndexed { index, filter ->
            val isSelected = filter == selected
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(CrestBorder)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .background(
                        if (isSelected) CrestAccentPrimary.copy(alpha = 0.22f)
                        else Color.Transparent
                    )
                    .clickable { onSelect(filter) }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = filter.label,
                    color = if (isSelected) CrestTextActive else CrestTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
                )
            }
        }
    }
}
