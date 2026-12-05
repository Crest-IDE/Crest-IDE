package com.crestide.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.ExtensionSystemManager
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.ContextMenuSeparator
import com.crestide.ui.components.ModalDialog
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
    var showLocalInstallDialog by remember { mutableStateOf(false) }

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

    BackHandler { onClose() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CrestBackground)
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Top Header (matches SettingsScreen top bar with statusBarsPadding)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(CrestSurface)
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.ArrowLeft,
                        contentDescription = "Back to Editor",
                        tint = CrestTextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = "Extensions",
                    color = CrestTextActive,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Spacer(modifier = Modifier.weight(1f))

                IconButton(
                    onClick = { extensionSystem.reload() },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Refresh,
                        contentDescription = "Refresh Extensions",
                        tint = CrestTextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                ExtensionsOverflowMenu(
                    hasEnabledExtensions = extensions.any { it.isEnabled },
                    hasDisabledExtensions = extensions.any { !it.isEnabled },
                    onEnableAll = { extensionSystem.setAllExtensionsEnabled(true) },
                    onDisableAll = { extensionSystem.setAllExtensionsEnabled(false) },
                    onInstallFromLocal = { showLocalInstallDialog = true }
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = CrestBorder)

        // Full-width search bar + compact status filter menu button
        val enabledCount = remember(extensions) { extensions.count { it.isEnabled } }
        val disabledCount = extensions.size - enabledCount

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExtensionSearchBox(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                modifier = Modifier.weight(1f)
            )

            ExtensionFilterMenuButton(
                selected = selectedFilter,
                totalCount = extensions.size,
                enabledCount = enabledCount,
                disabledCount = disabledCount,
                onSelect = { selectedFilter = it }
            )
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

    if (showLocalInstallDialog) {
        ModalDialog(
            title = "Install from Local",
            message = "Local package installation (.zip / .vsix) is coming soon. For now, place unpacked extension folders inside ${extensionSystem.extensionsDir.name}/ and tap Refresh.",
            confirmButtonText = "OK",
            dismissButtonText = null,
            onConfirm = { showLocalInstallDialog = false },
            onDismissRequest = { showLocalInstallDialog = false }
        )
    }
}

@Composable
private fun ExtensionsOverflowMenu(
    hasEnabledExtensions: Boolean,
    hasDisabledExtensions: Boolean,
    onEnableAll: () -> Unit,
    onDisableAll: () -> Unit,
    onInstallFromLocal: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = CrestIcons.KebabVertical,
                contentDescription = "More Extension Actions",
                tint = CrestTextPrimary,
                modifier = Modifier.size(18.dp)
            )
        }

        ContextMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            ContextMenuItem(
                text = "Enable All",
                icon = CrestIcons.CheckDouble,
                enabled = hasDisabledExtensions,
                onClick = {
                    expanded = false
                    onEnableAll()
                }
            )
            ContextMenuItem(
                text = "Disable All",
                icon = CrestIcons.XCircle,
                enabled = hasEnabledExtensions,
                onClick = {
                    expanded = false
                    onDisableAll()
                }
            )
            ContextMenuSeparator()
            ContextMenuItem(
                text = "Install from Local...",
                icon = CrestIcons.FolderOpen,
                onClick = {
                    expanded = false
                    onInstallFromLocal()
                }
            )
        }
    }
}

private fun toggleExtensionState(
    extensionSystem: ExtensionSystemManager,
    extension: InstalledExtension
) {
    extensionSystem.setExtensionEnabled(extension.id, enabled = !extension.isEnabled)
}

@Composable
private fun ExtensionSearchBox(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(shape)
            .background(CrestSurface)
            .border(1.dp, if (isFocused) CrestAccentPrimary else CrestBorder, shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = CrestIcons.Search,
            contentDescription = null,
            tint = if (isFocused) CrestTextActive else CrestTextSecondary,
            modifier = Modifier.size(15.dp)
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = "Search extensions...",
                    color = CrestTextSecondary,
                    fontSize = 12.5.sp
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = CrestTextActive, fontSize = 12.5.sp),
                cursorBrush = SolidColor(CrestAccentPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isFocused = it.isFocused }
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = CrestIcons.Close,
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
private fun ExtensionFilterMenuButton(
    selected: ExtensionFilter,
    totalCount: Int,
    enabledCount: Int,
    disabledCount: Int,
    onSelect: (ExtensionFilter) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val isFilterActive = selected != ExtensionFilter.ALL
    val shape = RoundedCornerShape(6.dp)

    Box {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(shape)
                .background(
                    if (isFilterActive) CrestAccentPrimary.copy(alpha = 0.16f)
                    else CrestSurface
                )
                .border(
                    1.dp,
                    if (isFilterActive) CrestAccentPrimary else CrestBorder,
                    shape
                )
                .clickable { expanded = true },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = CrestIcons.Filter,
                contentDescription = "Filter Extensions (${selected.label})",
                tint = if (isFilterActive) CrestAccentPrimary else CrestTextSecondary,
                modifier = Modifier.size(16.dp)
            )
            if (isFilterActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(CrestAccentPrimary)
                )
            }
        }

        ContextMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            ExtensionFilter.entries.forEach { filter ->
                val count = when (filter) {
                    ExtensionFilter.ALL -> totalCount
                    ExtensionFilter.ENABLED -> enabledCount
                    ExtensionFilter.DISABLED -> disabledCount
                }
                ContextMenuItem(
                    text = "${filter.label} ($count)",
                    isChecked = selected == filter,
                    onClick = {
                        expanded = false
                        onSelect(filter)
                    }
                )
            }
        }
    }
}
