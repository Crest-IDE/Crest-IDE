package com.crestide.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.ExtensionSystemManager
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.menuTriggerHighlight
import com.crestide.ui.components.ContextMenuSeparator
import com.crestide.ui.components.ModalDialog
import com.crestide.ui.components.SearchBar
import com.crestide.ui.components.extensions.ExtensionCard
import com.crestide.ui.theme.LocalCrestColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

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
    val colors = LocalCrestColors.current
    val extensions by extensionSystem.registry.extensions.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(ExtensionFilter.ALL) }
    var selectedCategory by remember { mutableStateOf(ExtensionCategory.ALL) }
    var installStatusDialog by remember { mutableStateOf<Pair<String, String>?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cpmPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        extensionSystem.installCpmPackage(stream).getOrThrow()
                    } ?: error("Unable to open selected package")
                }
            }
            installStatusDialog = result.fold(
                onSuccess = { manifest ->
                    "Extension Installed" to "Installed ${manifest.name} (${manifest.id}) v${manifest.version}."
                },
                onFailure = { err ->
                    "Install Failed" to (err.message ?: "Could not install .cpm package.")
                }
            )
        }
    }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (abs(available.y) > 1f || abs(available.x) > 1f) {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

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
            .background(colors.background)
            .navigationBarsPadding()
            .imePadding()
            .nestedScroll(nestedScrollConnection)
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                })
            }
    ) {
        // Top Header (matches SettingsScreen top bar with statusBarsPadding)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surface)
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
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = "Extensions",
                    color = colors.textActive,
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
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                ExtensionsOverflowMenu(
                    hasEnabledExtensions = extensions.any { it.isEnabled },
                    hasDisabledExtensions = extensions.any { !it.isEnabled },
                    onEnableAll = { extensionSystem.setAllExtensionsEnabled(true) },
                    onDisableAll = { extensionSystem.setAllExtensionsEnabled(false) },
                    onInstallFromLocal = { cpmPickerLauncher.launch(arrayOf("*/*")) }
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.border)

        // Unified search bar with in-bar status filter menu button
        val enabledCount = remember(extensions) { extensions.count { it.isEnabled } }
        val disabledCount = extensions.size - enabledCount

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
        ) {
            SearchBar(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                placeholder = "Search extensions...",
                trailingActions = {
                    ExtensionFilterMenuButton(
                        selected = selectedFilter,
                        totalCount = extensions.size,
                        enabledCount = enabledCount,
                        disabledCount = disabledCount,
                        onSelect = {
                            selectedFilter = it
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        }
                    )
                }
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
                                if (isSelected) colors.accentPrimary.copy(alpha = 0.18f)
                                else Color.Transparent
                            )
                            .border(
                                1.dp,
                                if (isSelected) colors.accentPrimary else colors.border,
                                chipShape
                            )
                            .clickable { selectedCategory = category }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = category.label,
                            color = if (isSelected) colors.textActive else colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.border)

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
                        color = colors.textSecondary,
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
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

    installStatusDialog?.let { (title, message) ->
        ModalDialog(
            title = title,
            message = message,
            confirmButtonText = "OK",
            dismissButtonText = null,
            onConfirm = { installStatusDialog = null },
            onDismissRequest = { installStatusDialog = null }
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
    val colors = LocalCrestColors.current
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = CrestIcons.KebabVertical,
                contentDescription = "More Extension Actions",
                tint = if (expanded) colors.textActive else colors.textPrimary,
                modifier = Modifier
                    .menuTriggerHighlight(expanded)
                    .size(18.dp)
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
private fun ExtensionFilterMenuButton(
    selected: ExtensionFilter,
    totalCount: Int,
    enabledCount: Int,
    disabledCount: Int,
    onSelect: (ExtensionFilter) -> Unit
) {
    val colors = LocalCrestColors.current
    var expanded by remember { mutableStateOf(false) }
    val isFilterActive = selected != ExtensionFilter.ALL

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(24.dp)
        ) {
            Box(
                modifier = Modifier.menuTriggerHighlight(expanded),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = CrestIcons.Filter,
                    contentDescription = "Filter Extensions (${selected.label})",
                    tint = when {
                        isFilterActive -> colors.focusBorder
                        expanded -> colors.textActive
                        else -> colors.textSecondary
                    },
                    modifier = Modifier.size(15.dp)
                )
                if (isFilterActive) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(colors.focusBorder)
                    )
                }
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
