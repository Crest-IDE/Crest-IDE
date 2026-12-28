package com.crestide.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import com.crestide.core.extensions.marketplace.InstallAvailability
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
import com.crestide.ui.components.extensions.ExtensionDetailsWorkspace
import com.crestide.ui.components.extensions.MarketplaceExtensionCard
import com.crestide.ui.components.extensions.buildExtensionDetailsModel
import com.crestide.ui.theme.LocalCrestColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private enum class UnifiedExtensionFilter(val label: String) {
    ALL("All"),
    INSTALLED("Installed"),
    AVAILABLE("Available")
}

/**
 * One row of the unified list: an installed extension (with its marketplace
 * entry when one exists) or a marketplace-only entry. Installed items are
 * never pinned — they appear at their marketplace relevance position.
 */
private data class UnifiedExtensionItem(
    val key: String,
    val installed: InstalledExtension?,
    val entry: RegistryExtension?
)

/**
 * Port of Zed's `ExtensionsPage` (`crates/extensions_ui/src/extensions_ui.rs`).
 * Renders as a full center-pane screen with header, one search bar (with an
 * All/Installed/Available filter menu), and one mixed list of installed and
 * available extensions in marketplace relevance order.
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
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var unifiedFilter by rememberSaveable { mutableStateOf(UnifiedExtensionFilter.ALL) }
    var detailExtensionId by rememberSaveable { mutableStateOf<String?>(null) }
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

    val filteredInstalled = remember(extensions, searchQuery) {
        val q = searchQuery.trim().lowercase()
        extensions.filter { ext ->
            q.isEmpty() ||
                ext.manifest.name.lowercase().contains(q) ||
                ext.id.lowercase().contains(q) ||
                ext.manifest.description.lowercase().contains(q) ||
                ext.manifest.publisher.lowercase().contains(q)
        }
    }

    val discoverSource: List<RegistryExtension> = when (val s = marketplaceState) {
        is MarketplaceState.Ready -> s.index.extensions
        is MarketplaceState.Loading -> s.cached.orEmpty()
        else -> emptyList()
    }
    // Existing registry ordering (recently-updated relevance) + same search matching.
    val filteredMarketplace = remember(discoverSource, searchQuery) {
        ExtensionRepository.filterAndSort(
            discoverSource, searchQuery, DiscoverCategory.ALL, DiscoverSort.RECENT
        )
    }
    val installedByLowerId = remember(extensions) {
        extensions.associateBy { it.id.lowercase(java.util.Locale.ROOT) }
    }
    val installedVersionByLowerId = remember(installedByLowerId) {
        installedByLowerId.mapValues { it.value.manifest.version }
    }
    val discoverByLowerId = remember(discoverSource) {
        discoverSource.associateBy { it.id.lowercase(java.util.Locale.ROOT) }
    }
    // Details destination subject: installed and/or marketplace side resolved
    // from the selected id (either may be absent — installed-only extensions
    // have no marketplace listing and vice versa).
    val detailInstalled = detailExtensionId?.let {
        installedByLowerId[it.lowercase(java.util.Locale.ROOT)]
    }
    val detailMarketplaceEntry = detailExtensionId?.let { selectedId ->
        discoverSource.firstOrNull { it.id.equals(selectedId, ignoreCase = true) }
    }
    val detailModel = remember(detailInstalled, detailMarketplaceEntry) {
        buildExtensionDetailsModel(detailInstalled, detailMarketplaceEntry)
    }
    // Mixed ordering: marketplace relevance first (installed entries keep their
    // marketplace position — never pinned on top), then installed-only matches
    // in registry order. Deduped by lowercase id: every match appears once.
    val unifiedItems = remember(filteredInstalled, filteredMarketplace, installedByLowerId, discoverByLowerId) {
        val fromMarketplace = filteredMarketplace.map { entry ->
            UnifiedExtensionItem(
                key = entry.id,
                installed = installedByLowerId[entry.id.lowercase(java.util.Locale.ROOT)],
                entry = entry
            )
        }
        val marketplaceKeys = fromMarketplace.map { it.key.lowercase(java.util.Locale.ROOT) }.toSet()
        val installedOnly = filteredInstalled
            .filter { it.id.lowercase(java.util.Locale.ROOT) !in marketplaceKeys }
            .map { ext ->
                UnifiedExtensionItem(
                    key = ext.id,
                    installed = ext,
                    entry = discoverByLowerId[ext.id.lowercase(java.util.Locale.ROOT)]
                )
            }
        fromMarketplace + installedOnly
    }
    val visibleItems = remember(unifiedItems, unifiedFilter) {
        when (unifiedFilter) {
            UnifiedExtensionFilter.ALL -> unifiedItems
            UnifiedExtensionFilter.INSTALLED -> unifiedItems.filter { it.installed != null }
            UnifiedExtensionFilter.AVAILABLE -> unifiedItems.filter { it.installed == null }
        }
    }
    val installedVisibleCount = remember(unifiedItems) { unifiedItems.count { it.installed != null } }

    // Entering the screen revalidates the index (coalesced single-flight in the
    // repository), so listings published after app start appear without a
    // manual refresh or app restart.
    LaunchedEffect(Unit) {
        extensionSystem.extensionRepository.refresh()
    }

    // When the details workspace is open it registers its own BackHandler
    // (back to the list); this one only handles the list state.
    BackHandler(enabled = detailExtensionId == null) { onClose() }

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
        // Details workspace replaces the list inside this same Column, so
        // search/filter/scroll state above the branch survives the round trip.
        if (detailExtensionId != null) {
            ExtensionDetailsWorkspace(
                model = detailModel,
                installState = detailMarketplaceEntry?.id?.let { installStates[it] },
                availability = detailMarketplaceEntry?.let { entry ->
                    extensionSystem.extensionRepository.availabilityFor(
                        entry,
                        installedVersionByLowerId[entry.id.lowercase(java.util.Locale.ROOT)]
                    )
                } ?: InstallAvailability.Installed,
                onBack = { detailExtensionId = null },
                onInstall = detailMarketplaceEntry?.let { entry ->
                    { scope.launch { extensionSystem.extensionRepository.install(entry) } }
                },
                onToggleEnabled = detailInstalled?.let { extension ->
                    { toggleExtensionState(extensionSystem, extension) }
                },
                onUninstall = detailInstalled?.let { extension ->
                    { withContext(Dispatchers.IO) { extensionSystem.uninstallExtension(extension.id) } }
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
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

        // One search field for installed + available, with a three-line filter
        // menu (All / Installed / Available) beside it. Changing the filter
        // never touches the query.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 10.dp, start = 16.dp, end = 16.dp)
        ) {
            SearchBar(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                placeholder = "Search extensions...",
                trailingActions = {
                    UnifiedExtensionFilterMenuButton(
                        selected = unifiedFilter,
                        allCount = unifiedItems.size,
                        installedCount = installedVisibleCount,
                        availableCount = unifiedItems.size - installedVisibleCount,
                        onSelect = {
                            unifiedFilter = it
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        }
                    )
                }
            )
        }

            HorizontalDivider(thickness = 1.dp, color = colors.border)

            // Unified list (marketplace state never blocks installed extensions)
            UnifiedExtensionsList(
                state = marketplaceState,
                visibleItems = visibleItems,
                installedCount = extensions.size,
                discoverSourceCount = discoverSource.size,
                emptyInstalledMessage = "No extensions installed in ${extensionSystem.extensionsDir.name}/",
                listState = listState,
                installStates = installStates,
                availabilityFor = { entry ->
                    extensionSystem.extensionRepository.availabilityFor(
                        entry,
                        installedVersionByLowerId[entry.id.lowercase(java.util.Locale.ROOT)]
                    )
                },
                onRetry = { extensionSystem.extensionRepository.refresh() },
                onOpenDetails = { detailExtensionId = it },
                onInstall = { entry ->
                    scope.launch { extensionSystem.extensionRepository.install(entry) }
                },
                onToggleEnabled = { target -> toggleExtensionState(extensionSystem, target) }
            )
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
private fun UnifiedExtensionsList(
    state: MarketplaceState,
    visibleItems: List<UnifiedExtensionItem>,
    installedCount: Int,
    discoverSourceCount: Int,
    emptyInstalledMessage: String,
    listState: androidx.compose.foundation.lazy.LazyListState,
    installStates: Map<String, com.crestide.core.extensions.marketplace.InstallState>,
    availabilityFor: (RegistryExtension) -> com.crestide.core.extensions.marketplace.InstallAvailability,
    onRetry: () -> Unit,
    onOpenDetails: (String) -> Unit,
    onInstall: (RegistryExtension) -> Unit,
    onToggleEnabled: (InstalledExtension) -> Unit
) {
    val colors = LocalCrestColors.current
    val failed = state as? MarketplaceState.Failed
    val loadingNoCache = state is MarketplaceState.Loading && state.cached.isNullOrEmpty()

    if (visibleItems.isEmpty()) {
        when {
            loadingNoCache || state is MarketplaceState.Idle -> {
                Box(
                    Modifier.fillMaxSize().padding(24.dp),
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
            }
            failed != null -> {
                Box(
                    Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Couldn’t load the marketplace.\n${failed.message}",
                            color = colors.textSecondary,
                            fontSize = 13.sp
                        )
                        TextButton(onClick = onRetry) {
                            Text(text = "Retry", color = colors.accentPrimary, fontSize = 13.sp)
                        }
                    }
                }
            }
            installedCount == 0 && discoverSourceCount == 0 -> {
                Box(
                    Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = emptyInstalledMessage,
                        color = colors.textSecondary,
                        fontSize = 13.sp
                    )
                }
            }
            else -> {
                Box(
                    Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No extensions match your search and filters.",
                        color = colors.textSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (state is MarketplaceState.Loading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = colors.accentPrimary
            )
        }
        if (failed != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Couldn’t load the marketplace.\n${failed.message}",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f, fill = false)
                )
                TextButton(onClick = onRetry) {
                    Text(text = "Retry", color = colors.accentPrimary, fontSize = 12.sp)
                }
            }
        }
        if (state is MarketplaceState.Ready && state.isStale) {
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
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(visibleItems, key = { it.key }) { item ->
                val installed = item.installed
                val entry = item.entry
                if (installed != null) {
                    val availability = entry?.let { availabilityFor(it) }
                    ExtensionCard(
                        extension = installed,
                        onToggleEnabled = onToggleEnabled,
                        onClick = { onOpenDetails(installed.id) },
                        onUpdate = if (entry != null &&
                            availability == com.crestide.core.extensions.marketplace.InstallAvailability.Update
                        ) {
                            { onInstall(entry) }
                        } else {
                            null
                        }
                    )
                } else if (entry != null) {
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
private fun UnifiedExtensionFilterMenuButton(
    selected: UnifiedExtensionFilter,
    allCount: Int,
    installedCount: Int,
    availableCount: Int,
    onSelect: (UnifiedExtensionFilter) -> Unit
) {
    val colors = LocalCrestColors.current
    var expanded by remember { mutableStateOf(false) }
    val isFilterActive = selected != UnifiedExtensionFilter.ALL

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
                    imageVector = CrestIcons.Menu,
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
            UnifiedExtensionFilter.entries.forEach { filter ->
                val count = when (filter) {
                    UnifiedExtensionFilter.ALL -> allCount
                    UnifiedExtensionFilter.INSTALLED -> installedCount
                    UnifiedExtensionFilter.AVAILABLE -> availableCount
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
