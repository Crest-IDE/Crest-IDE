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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.crestide.core.extensions.marketplace.DiscoverCategory
import com.crestide.core.extensions.marketplace.DiscoverSort
import com.crestide.core.extensions.marketplace.ExtensionRepository
import com.crestide.core.extensions.marketplace.MarketplaceState
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.menuTriggerHighlight
import com.crestide.ui.components.ContextMenuSeparator
import com.crestide.ui.components.ModalDialog
import com.crestide.ui.components.SearchBar
import com.crestide.ui.components.extensions.ExtensionCard
import com.crestide.ui.components.extensions.ExtensionDetailsDialog
import com.crestide.ui.components.extensions.MarketplaceExtensionCard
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

private enum class ExtensionSection(val label: String) {
    INSTALLED("Installed"),
    DISCOVER("Discover")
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
    val marketplaceState by extensionSystem.extensionRepository.state.collectAsState()
    val installStates by extensionSystem.extensionRepository.installStates.collectAsState()
    val installedVersionByLowerId = remember(extensions) {
        extensions.associateBy(
            { it.id.lowercase(java.util.Locale.ROOT) },
            { it.manifest.version }
        )
    }
    var section by rememberSaveable { mutableStateOf(ExtensionSection.INSTALLED) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf(ExtensionFilter.ALL) }
    var selectedCategory by rememberSaveable { mutableStateOf(ExtensionCategory.ALL) }
    var discoverCategory by rememberSaveable { mutableStateOf(DiscoverCategory.ALL) }
    var discoverSort by rememberSaveable { mutableStateOf(DiscoverSort.RECENT) }
    var detailEntryId by rememberSaveable { mutableStateOf<String?>(null) }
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

    val discoverSource: List<RegistryExtension> = when (val s = marketplaceState) {
        is MarketplaceState.Ready -> s.index.extensions
        is MarketplaceState.Loading -> s.cached.orEmpty()
        else -> emptyList()
    }
    val discoverEntries = remember(discoverSource, searchQuery, discoverCategory, discoverSort) {
        ExtensionRepository.filterAndSort(discoverSource, searchQuery, discoverCategory, discoverSort)
    }
    val detailEntry = discoverSource.firstOrNull { it.id == detailEntryId }

    // Entering Discover revalidates the index (coalesced single-flight in the
    // repository), so listings published after app start appear without a
    // manual refresh or app restart.
    LaunchedEffect(section) {
        if (section == ExtensionSection.DISCOVER) {
            extensionSystem.extensionRepository.refresh()
        }
    }

    BackHandler(enabled = section == ExtensionSection.DISCOVER) {
        section = ExtensionSection.INSTALLED
    }
    BackHandler(enabled = section == ExtensionSection.INSTALLED) { onClose() }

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
                    onClick = {
                        extensionSystem.reload()
                        extensionSystem.extensionRepository.refresh()
                    },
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

        ExtensionSectionSelector(
            selected = section,
            installedCount = extensions.size,
            discoverCount = (marketplaceState as? MarketplaceState.Ready)
                ?.index?.extensions?.size,
            onSelect = { section = it }
        )

        // Unified search bar with in-bar status filter menu button (Installed only;
        // Discover uses the category/sort chip rows below instead)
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
                placeholder = if (section == ExtensionSection.INSTALLED) {
                    "Search extensions..."
                } else {
                    "Search marketplace..."
                },
                trailingActions = {
                    if (section == ExtensionSection.INSTALLED) {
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
                }
            )
        }

            // Category Filter Chip Row (per-section)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (section == ExtensionSection.INSTALLED) {
                    ExtensionCategory.entries.forEach { category ->
                        ExtensionChip(
                            label = category.label,
                            isSelected = selectedCategory == category,
                            onClick = { selectedCategory = category }
                        )
                    }
                } else {
                    DiscoverCategory.entries.forEach { category ->
                        ExtensionChip(
                            label = category.label,
                            isSelected = discoverCategory == category,
                            onClick = { discoverCategory = category }
                        )
                    }
                    Text(
                        text = "Sort:",
                        color = colors.textMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 8.dp, top = 5.dp)
                    )
                    DiscoverSort.entries.forEach { sort ->
                        ExtensionChip(
                            label = sort.label,
                            isSelected = discoverSort == sort,
                            onClick = { discoverSort = sort }
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.border)

            // Extension Cards List (per-section; marketplace state never
            // blocks or alters the Installed list)
            when (section) {
                ExtensionSection.INSTALLED -> {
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
                ExtensionSection.DISCOVER -> {
                    DiscoverSectionBody(
                        state = marketplaceState,
                        entries = discoverEntries,
                        sourceCount = discoverSource.size,
                        listState = listState,
                        installStates = installStates,
                        installedVersionByLowerId = installedVersionByLowerId,
                        availabilityFor = { entry ->
                            extensionSystem.extensionRepository.availabilityFor(
                                entry,
                                installedVersionByLowerId[entry.id.lowercase(java.util.Locale.ROOT)]
                            )
                        },
                        onRetry = { extensionSystem.extensionRepository.refresh() },
                        onOpenDetails = { detailEntryId = it },
                        onInstall = { entry ->
                            scope.launch { extensionSystem.extensionRepository.install(entry) }
                        }
                    )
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

    detailEntry?.let { entry ->
        ExtensionDetailsDialog(
            entry = entry,
            onDismiss = { detailEntryId = null },
            installState = installStates[entry.id],
            availability = extensionSystem.extensionRepository.availabilityFor(
                entry,
                installedVersionByLowerId[entry.id.lowercase(java.util.Locale.ROOT)]
            ),
            onInstall = {
                scope.launch { extensionSystem.extensionRepository.install(entry) }
            }
        )
    }
}

@Composable
private fun ExtensionSectionSelector(
    selected: ExtensionSection,
    installedCount: Int,
    discoverCount: Int?,
    onSelect: (ExtensionSection) -> Unit
) {
    val colors = LocalCrestColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ExtensionSection.entries.forEach { section ->
            val isSelected = selected == section
            val label = when (section) {
                ExtensionSection.INSTALLED -> "Installed ($installedCount)"
                ExtensionSection.DISCOVER -> discoverCount?.let { "Discover ($it)" } ?: "Discover"
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (isSelected) colors.accentPrimary.copy(alpha = 0.18f)
                        else Color.Transparent
                    )
                    .border(
                        1.dp,
                        if (isSelected) colors.accentPrimary else colors.border,
                        RoundedCornerShape(6.dp)
                    )
                    .clickable { onSelect(section) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (isSelected) colors.textActive else colors.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun ExtensionChip(label: String, isSelected: Boolean, onClick: () -> Unit) {
    val colors = LocalCrestColors.current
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
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = if (isSelected) colors.textActive else colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
        )
    }
}

@Composable
private fun DiscoverSectionBody(
    state: MarketplaceState,
    entries: List<RegistryExtension>,
    sourceCount: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    installStates: Map<String, com.crestide.core.extensions.marketplace.InstallState>,
    installedVersionByLowerId: Map<String, String>,
    availabilityFor: (RegistryExtension) -> com.crestide.core.extensions.marketplace.InstallAvailability,
    onRetry: () -> Unit,
    onOpenDetails: (String) -> Unit,
    onInstall: (RegistryExtension) -> Unit
) {
    val colors = LocalCrestColors.current
    when (state) {
        is MarketplaceState.Loading -> {
            if (state.cached.isNullOrEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = colors.accentPrimary)
                        Text(
                            text = "Loading marketplace…",
                            color = colors.textSecondary,
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.accentPrimary
                    )
                    MarketplaceList(entries, sourceCount, listState, installStates, installedVersionByLowerId, availabilityFor, onOpenDetails, onInstall)
                }
            }
        }
        is MarketplaceState.Failed -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Couldn’t load the marketplace.\n${state.message}",
                        color = colors.textSecondary,
                        fontSize = 13.sp
                    )
                    TextButton(onClick = onRetry) {
                        Text(text = "Retry", color = colors.accentPrimary, fontSize = 13.sp)
                    }
                }
            }
        }
        is MarketplaceState.Ready -> {
            Column(modifier = Modifier.fillMaxSize()) {
                if (state.isStale) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Showing cached results" +
                                (state.index.generatedAt?.let { " from $it" } ?: ""),
                            color = colors.textMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        TextButton(onClick = onRetry) {
                            Text(text = "Refresh", color = colors.accentPrimary, fontSize = 12.sp)
                        }
                    }
                }
                MarketplaceList(entries, sourceCount, listState, installStates, installedVersionByLowerId, availabilityFor, onOpenDetails, onInstall)
            }
        }
        MarketplaceState.Idle -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = colors.accentPrimary)
            }
        }
    }
}

@Composable
private fun MarketplaceList(
    entries: List<RegistryExtension>,
    sourceCount: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    installStates: Map<String, com.crestide.core.extensions.marketplace.InstallState>,
    installedVersionByLowerId: Map<String, String>,
    availabilityFor: (RegistryExtension) -> com.crestide.core.extensions.marketplace.InstallAvailability,
    onOpenDetails: (String) -> Unit,
    onInstall: (RegistryExtension) -> Unit
) {
    val colors = LocalCrestColors.current
    if (entries.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (sourceCount == 0) {
                    "No extensions are listed yet."
                } else {
                    "No extensions match your search and filters."
                },
                color = colors.textSecondary,
                fontSize = 13.sp
            )
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(entries, key = { it.id }) { entry ->
            MarketplaceExtensionCard(
                entry = entry,
                onClick = { onOpenDetails(entry.id) },
                installState = installStates[entry.id],
                availability = availabilityFor(entry),
                onInstall = { onInstall(entry) }
            )
        }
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
