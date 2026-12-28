package com.crestide.ui.components.extensions

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.marketplace.InstallAvailability
import com.crestide.core.extensions.marketplace.InstallState
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.ContextMenuSeparator
import com.crestide.ui.components.ModalDialog
import com.crestide.ui.components.menuTriggerHighlight
import com.crestide.ui.theme.LocalCrestColors
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified presentation model for the extension details workspace.
 *
 * Installed and marketplace models stay distinct upstream; this is the
 * merge at the UI boundary. Fields that only one source provides stay
 * null for the other (no invented metadata: no rating/download counts,
 * no registry icon or README body — those do not exist).
 */
internal data class CommandFeature(
    val title: String,
    val command: String,
    val category: String,
    val shortcut: String?
)

internal data class LanguageFeature(
    val id: String,
    val extensions: List<String>,
    val filenames: List<String>
)

internal data class ThemeFeature(
    val id: String,
    val label: String,
    val uiTheme: String
)

internal data class ExtensionDetailsUiModel(
    val id: String,
    val name: String,
    val publisher: String,
    val description: String,
    val installedVersion: String?,
    val latestVersion: String?,
    val isInstalled: Boolean,
    val isEnabled: Boolean,
    val isError: Boolean,
    val errorMessage: String?,
    val hasMarketplaceEntry: Boolean,
    val categoryLabel: String?,
    val tags: List<String>,
    val license: String?,
    val repository: String?,
    val homepage: String?,
    val changelogUrl: String?,
    val publishedAt: String?,
    val sizeBytes: Long?,
    val minCrestVersion: String?,
    val maxCrestVersion: String?,
    val manifestSchemaVersion: Int?,
    val sha256: String?,
    /** Effective capabilities: installed manifest when installed, else latest registry version. */
    val capabilities: List<ExtensionCapability>,
    val contributedCommands: List<CommandFeature>,
    val contributedLanguages: List<LanguageFeature>,
    val contributedThemes: List<ThemeFeature>,
    val activationEvents: List<String>,
    val installedRootDir: File?,
    val iconPath: String?
) {
    val displayVersion: String? get() = installedVersion ?: latestVersion

    /** VS Code shows its Features tab only when the manifest contributes something. */
    val hasFeatures: Boolean
        get() = contributedCommands.isNotEmpty() || contributedLanguages.isNotEmpty() ||
            contributedThemes.isNotEmpty() || activationEvents.isNotEmpty()
}

internal fun buildExtensionDetailsModel(
    installed: InstalledExtension?,
    entry: RegistryExtension?
): ExtensionDetailsUiModel? {
    if (installed == null && entry == null) return null
    val manifest = installed?.manifest
    val version = entry?.latestVersion
    val manifestName = manifest?.name?.takeIf { it.isNotBlank() }
    val manifestPublisher = manifest?.publisher?.takeIf { it.isNotBlank() }
    val manifestDescription = manifest?.description?.takeIf { it.isNotBlank() }
    return ExtensionDetailsUiModel(
        id = manifest?.id ?: entry!!.id,
        name = manifestName ?: entry?.name ?: "Unknown extension",
        publisher = manifestPublisher ?: entry?.publisher.orEmpty(),
        description = manifestDescription ?: entry?.description.orEmpty(),
        installedVersion = manifest?.version?.takeIf { it.isNotBlank() },
        latestVersion = version?.version?.takeIf { it.isNotBlank() },
        isInstalled = installed != null,
        isEnabled = installed?.isEnabled ?: false,
        isError = installed?.state == ExtensionState.ERROR,
        errorMessage = installed?.errorMessage,
        hasMarketplaceEntry = entry != null,
        categoryLabel = entry?.category?.label,
        tags = entry?.tags.orEmpty(),
        license = entry?.license?.takeIf { it.isNotBlank() },
        repository = entry?.repository?.takeIf { it.isNotBlank() },
        homepage = entry?.homepage?.takeIf { it.isNotBlank() },
        changelogUrl = version?.changelogUrl?.takeIf { it.isNotBlank() },
        publishedAt = version?.publishedAt?.substringBefore('T')?.takeIf { it.isNotBlank() },
        sizeBytes = version?.sizeBytes?.takeIf { it > 0L },
        minCrestVersion = version?.minCrestVersion,
        maxCrestVersion = version?.maxCrestVersion,
        manifestSchemaVersion = version?.manifestSchemaVersion,
        sha256 = version?.sha256?.takeIf { it.isNotBlank() },
        capabilities = (manifest?.capabilities?.toList() ?: version?.capabilities.orEmpty())
            .sortedBy { it.id },
        contributedCommands = manifest?.contributes?.commands?.map { cmd ->
            CommandFeature(
                title = cmd.title,
                command = cmd.command,
                category = cmd.category,
                shortcut = cmd.shortcut
            )
        }.orEmpty(),
        contributedLanguages = manifest?.contributes?.languages?.map { lang ->
            LanguageFeature(id = lang.id, extensions = lang.extensions, filenames = lang.filenames)
        }.orEmpty(),
        contributedThemes = manifest?.contributes?.themes?.map { theme ->
            ThemeFeature(id = theme.id, label = theme.label, uiTheme = theme.uiTheme)
        }.orEmpty(),
        activationEvents = manifest?.activationEvents?.filter { it.isNotBlank() }.orEmpty(),
        installedRootDir = installed?.rootDir,
        iconPath = manifest?.icon
    )
}

private enum class DetailsSection(val label: String) {
    README("README"),
    OVERVIEW("Overview"),
    CHANGELOG("Changelog"),
    DETAILS("Details"),
    FEATURES("Features"),
    PERMISSIONS("Permissions")
}

/** Two-pane (desktop-style) layout at/above the app-wide 600dp breakpoint. */
private val EXPANDED_MIN_WIDTH = 600.dp

/**
 * Dedicated full-screen extension details workspace (replaces the old
 * modal dialog). Same destination for installed and marketplace
 * extensions. Hosted inside ExtensionsScreen so list state (search,
 * filter, scroll) survives the round trip.
 */
@Composable
internal fun ExtensionDetailsWorkspace(
    model: ExtensionDetailsUiModel?,
    installState: InstallState?,
    availability: InstallAvailability,
    onBack: () -> Unit,
    onInstall: (() -> Unit)?,
    onToggleEnabled: (() -> Unit)?,
    onUninstall: (suspend () -> Result<Unit>)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current
    BackHandler { onBack() }

    if (model == null) {
        Column(modifier = modifier.fillMaxSize().background(colors.background)) {
            WorkspaceHeaderBar(title = "Extension Details", onBack = onBack)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "This extension could not be found.",
                    color = colors.textSecondary,
                    fontSize = 13.sp
                )
            }
        }
        return
    }

    var readme by remember(model.id, model.installedRootDir) {
        mutableStateOf<ReadmeLoad>(
            if (model.installedRootDir == null) ReadmeLoad.NotApplicable else ReadmeLoad.Loading
        )
    }
    LaunchedEffect(model.id, model.installedRootDir) {
        val root = model.installedRootDir ?: return@LaunchedEffect
        readme = withContext(Dispatchers.IO) { loadReadme(root) }
    }

    val sections = buildList {
        if (readme is ReadmeLoad.Found || readme is ReadmeLoad.Loading) add(DetailsSection.README)
        else add(DetailsSection.OVERVIEW)
        // Like VS Code's navbar: only tabs the available data justifies.
        // Changelog facts live on the marketplace side; an installed-only
        // extension has none, so the section would be an empty shell.
        if (model.hasMarketplaceEntry) add(DetailsSection.CHANGELOG)
        add(DetailsSection.DETAILS)
        if (model.hasFeatures) add(DetailsSection.FEATURES)
        add(DetailsSection.PERMISSIONS)
    }
    var storedSection by rememberSaveable(model.id) { mutableStateOf<String?>(null) }
    val selectedSection = sections.firstOrNull { it.name == storedSection } ?: sections.first()
    val listState = remember(model.id) { LazyListState() }
    val scope = rememberCoroutineScope()
    var metadataPanelOpen by rememberSaveable(model.id) { mutableStateOf(true) }
    var detailsExpanded by rememberSaveable(model.id) { mutableStateOf(true) }
    var showUninstallConfirm by remember(model.id) { mutableStateOf(false) }
    var uninstalling by remember(model.id) { mutableStateOf(false) }
    var uninstallError by remember(model.id) { mutableStateOf<String?>(null) }

    BoxWithConstraints(modifier = modifier.fillMaxSize().background(colors.background)) {
        val expanded = maxWidth >= EXPANDED_MIN_WIDTH

        Column(Modifier.fillMaxSize()) {
            WorkspaceExtensionHeader(
                model = model,
                installState = installState,
                availability = availability,
                expanded = expanded,
                metadataPanelOpen = metadataPanelOpen,
                onToggleMetadataPanel = { metadataPanelOpen = !metadataPanelOpen },
                onBack = onBack,
                onInstall = onInstall,
                onToggleEnabled = onToggleEnabled,
                onUninstallRequest = if (model.isInstalled && onUninstall != null) {
                    { showUninstallConfirm = true }
                } else {
                    null
                }
            )
            HorizontalDivider(color = colors.border)

            if (installState is InstallState.Failed) {
                Text(
                    text = installState.message,
                    color = colors.accentRed,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            if (availability is InstallAvailability.Incompatible) {
                Text(
                    text = availability.reason,
                    color = colors.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            if (uninstalling) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        color = colors.accentPrimary,
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp
                    )
                    Text(text = "Uninstalling…", color = colors.textSecondary, fontSize = 12.sp)
                }
            }
            uninstallError?.let { error ->
                Text(
                    text = error,
                    color = colors.accentRed,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier
                            .widthIn(max = 880.dp)
                            .fillMaxWidth()
                            .fillMaxHeight()
                    ) {
                        DetailsSectionNav(
                            sections = sections,
                            selected = selectedSection,
                            onSelect = { section ->
                                storedSection = section.name
                                scope.launch {
                                    listState.animateScrollToItem(sections.indexOf(section))
                                }
                            }
                        )
                        HorizontalDivider(color = colors.border)

                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 16.dp,
                                vertical = 14.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(22.dp)
                        ) {
                            items(sections, key = { it.name }) { section ->
                                DetailsSectionContent(
                                    section = section,
                                    model = model,
                                    readme = readme,
                                    detailsExpanded = detailsExpanded,
                                    onToggleDetails = { detailsExpanded = !detailsExpanded }
                                )
                            }
                            item(key = "bottom-spacer") { Spacer(Modifier.height(16.dp)) }
                        }
                    }
                }

                if (expanded && metadataPanelOpen) {
                    Box(
                        Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(colors.border)
                    )
                    MetadataPanel(
                        model = model,
                        modifier = Modifier
                            .width(300.dp)
                            .fillMaxHeight()
                    )
                }
            }
        }

        if (showUninstallConfirm) {
            ModalDialog(
                title = "Uninstall ${model.name}?",
                message = "This removes ${model.name} and its files from Crest. " +
                    "You can reinstall it later from the registry.",
                confirmButtonText = "Uninstall",
                dismissButtonText = "Cancel",
                isDestructive = true,
                onConfirm = {
                    showUninstallConfirm = false
                    if (onUninstall != null) {
                        scope.launch {
                            uninstalling = true
                            uninstallError = null
                            val result = onUninstall()
                            uninstalling = false
                            result.fold(
                                onSuccess = { onBack() },
                                onFailure = { err ->
                                    uninstallError = err.message ?: "Uninstall failed."
                                }
                            )
                        }
                    }
                },
                onDismissRequest = { showUninstallConfirm = false }
            )
        }
    }
}

@Composable
private fun WorkspaceHeaderBar(title: String, onBack: () -> Unit) {
    val colors = LocalCrestColors.current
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
            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = CrestIcons.ArrowLeft,
                    contentDescription = "Back to Extensions",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = title,
                color = colors.textActive,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun WorkspaceExtensionHeader(
    model: ExtensionDetailsUiModel,
    installState: InstallState?,
    availability: InstallAvailability,
    expanded: Boolean,
    metadataPanelOpen: Boolean,
    onToggleMetadataPanel: () -> Unit,
    onBack: () -> Unit,
    onInstall: (() -> Unit)?,
    onToggleEnabled: (() -> Unit)?,
    onUninstallRequest: (() -> Unit)?
) {
    val colors = LocalCrestColors.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = CrestIcons.ArrowLeft,
                    contentDescription = "Back to Extensions",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(6.dp))

            val rootDir = model.installedRootDir
            if (rootDir != null) {
                ExtensionIcon(
                    rootDir = rootDir,
                    iconPath = model.iconPath,
                    contentDescription = model.name,
                    size = 64.dp
                )
            } else {
                ExtensionInitialIcon(name = model.name, size = 64.dp, fontSize = 34.sp)
            }

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = model.name,
                    color = colors.textActive,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${model.publisher.ifBlank { "Unknown publisher" }} • ${model.id}",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 5.dp)
                ) {
                    model.displayVersion?.let { version ->
                        Text(
                            text = "v$version",
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                    ExtensionBadge(
                        label = statusLabel(model, availability),
                        dangerous = model.isError
                    )
                    model.categoryLabel?.let { ExtensionBadge(label = it) }
                }
                // VS Code keeps the description in the header under the
                // subtitle; capped here so the header stays compact.
                if (model.description.isNotBlank()) {
                    Text(
                        text = model.description,
                        color = colors.textSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }

            if (expanded) {
                PrimaryExtensionActions(model, installState, availability, onInstall, onToggleEnabled)
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = onToggleMetadataPanel, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = if (metadataPanelOpen) {
                            CrestIcons.ThreadsSidebarRightOpen
                        } else {
                            CrestIcons.ThreadsSidebarRightClosed
                        },
                        contentDescription = if (metadataPanelOpen) {
                            "Hide metadata panel"
                        } else {
                            "Show metadata panel"
                        },
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            HeaderMoreMenu(model, onToggleEnabled, onUninstallRequest)
        }

        if (!expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PrimaryExtensionActions(model, installState, availability, onInstall, onToggleEnabled)
            }
        }
    }
}

private fun statusLabel(model: ExtensionDetailsUiModel, availability: InstallAvailability): String = when {
    model.isError -> "Error"
    model.isInstalled && !model.isEnabled -> "Disabled"
    model.isInstalled && availability == InstallAvailability.Update -> "Update available"
    model.isInstalled -> "Installed"
    availability is InstallAvailability.Incompatible -> "Incompatible"
    else -> "Available"
}

@Composable
private fun PrimaryExtensionActions(
    model: ExtensionDetailsUiModel,
    installState: InstallState?,
    availability: InstallAvailability,
    onInstall: (() -> Unit)?,
    onToggleEnabled: (() -> Unit)?
) {
    val installing = installState is InstallState.Downloading ||
        installState is InstallState.Verifying ||
        installState is InstallState.Installing
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onInstall != null &&
            (!model.isInstalled || availability == InstallAvailability.Update)
        ) {
            MarketplaceActionButton(
                installState = installState,
                availability = availability,
                onInstall = onInstall
            )
        }
        if (model.isInstalled && !model.isError && onToggleEnabled != null) {
            ExtensionActionButton(
                label = if (model.isEnabled) "Disable" else "Enable",
                onClick = onToggleEnabled,
                enabled = !installing,
                tone = if (model.isEnabled) {
                    ExtensionActionTone.NEUTRAL
                } else {
                    ExtensionActionTone.PRIMARY
                }
            )
        }
    }
}

@Composable
private fun HeaderMoreMenu(
    model: ExtensionDetailsUiModel,
    onToggleEnabled: (() -> Unit)?,
    onUninstallRequest: (() -> Unit)?
) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = CrestIcons.KebabVertical,
                contentDescription = "More Actions",
                tint = if (expanded) colors.textActive else colors.textPrimary,
                modifier = Modifier
                    .menuTriggerHighlight(expanded)
                    .size(18.dp)
            )
        }

        ContextMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (model.isInstalled && !model.isError && onToggleEnabled != null) {
                ContextMenuItem(
                    text = if (model.isEnabled) "Disable" else "Enable",
                    icon = if (model.isEnabled) CrestIcons.XCircle else CrestIcons.Check,
                    onClick = {
                        expanded = false
                        onToggleEnabled()
                    }
                )
                ContextMenuSeparator()
            }
            model.repository?.takeIf { isSafeHttpsUrl(it) }?.let { url ->
                ContextMenuItem(
                    text = "Repository",
                    icon = CrestIcons.Link,
                    onClick = {
                        expanded = false
                        openHttpsUrl(context, url)
                    }
                )
            }
            model.homepage?.takeIf { isSafeHttpsUrl(it) }?.let { url ->
                ContextMenuItem(
                    text = "Homepage",
                    icon = CrestIcons.Link,
                    onClick = {
                        expanded = false
                        openHttpsUrl(context, url)
                    }
                )
            }
            model.changelogUrl?.takeIf { isSafeHttpsUrl(it) }?.let { url ->
                ContextMenuItem(
                    text = "Changelog",
                    icon = CrestIcons.FileTextOutlined,
                    onClick = {
                        expanded = false
                        openHttpsUrl(context, url)
                    }
                )
            }
            if (onUninstallRequest != null) {
                val linkShown = listOfNotNull(model.repository, model.homepage, model.changelogUrl)
                    .any { isSafeHttpsUrl(it) }
                if (linkShown) ContextMenuSeparator()
                ContextMenuItem(
                    text = "Uninstall",
                    icon = CrestIcons.Trash,
                    isDestructive = true,
                    onClick = {
                        expanded = false
                        onUninstallRequest()
                    }
                )
            }
        }
    }
}

@Composable
private fun DetailsSectionNav(
    sections: List<DetailsSection>,
    selected: DetailsSection,
    onSelect: (DetailsSection) -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(sections, key = { it.name }) { section ->
            val isSelected = section == selected
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (isSelected) {
                            LocalCrestColors.current.accentPrimary.copy(alpha = 0.16f)
                        } else {
                            LocalCrestColors.current.inputBg.copy(alpha = 0.6f)
                        }
                    )
                    .border(
                        1.dp,
                        if (isSelected) {
                            LocalCrestColors.current.accentPrimary.copy(alpha = 0.55f)
                        } else {
                            LocalCrestColors.current.border.copy(alpha = 0.7f)
                        },
                        RoundedCornerShape(6.dp)
                    )
                    .clickable { onSelect(section) }
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = section.label,
                    color = if (isSelected) {
                        LocalCrestColors.current.textActive
                    } else {
                        LocalCrestColors.current.textSecondary
                    },
                    fontSize = 12.5.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun DetailsSectionContent(
    section: DetailsSection,
    model: ExtensionDetailsUiModel,
    readme: ReadmeLoad,
    detailsExpanded: Boolean,
    onToggleDetails: () -> Unit
) {
    val colors = LocalCrestColors.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = section.label,
                color = colors.textActive,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (section == DetailsSection.DETAILS) {
                IconButton(onClick = onToggleDetails, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = if (detailsExpanded) {
                            CrestIcons.ChevronDown
                        } else {
                            CrestIcons.ChevronRight
                        },
                        contentDescription = if (detailsExpanded) "Collapse details" else "Expand details",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        when (section) {
            DetailsSection.README -> when (readme) {
                ReadmeLoad.Loading -> Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        color = colors.accentPrimary,
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    Text(text = "Loading README…", color = colors.textSecondary, fontSize = 13.sp)
                }

                is ReadmeLoad.Found -> MarkdownDocument(
                    source = readme.text,
                    baseDir = model.installedRootDir
                )

                ReadmeLoad.Missing -> ReadmeEmptyState(
                    message = "This extension doesn't include a README.md file."
                )

                ReadmeLoad.NotApplicable -> ReadmeEmptyState(
                    message = "Install this extension to view its packaged README."
                )
            }

            DetailsSection.OVERVIEW -> {
                if (model.description.isNotBlank()) {
                    Text(
                        text = model.description,
                        color = colors.textPrimary.copy(alpha = 0.92f),
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                } else {
                    Text(
                        text = "No description provided.",
                        color = colors.textMuted,
                        fontSize = 13.sp
                    )
                }
                if (model.isError && model.errorMessage != null) {
                    Text(
                        text = model.errorMessage,
                        color = colors.accentRed,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp
                    )
                }
                if (model.tags.isNotEmpty()) {
                    TagRow(model.tags)
                }
                if (!model.isInstalled && model.hasMarketplaceEntry) {
                    Text(
                        text = "Install this extension to view its packaged README.",
                        color = colors.textMuted,
                        fontSize = 12.sp
                    )
                }
            }

            DetailsSection.CHANGELOG -> {
                model.latestVersion?.let { DetailFactRow("Latest version", "v$it") }
                model.publishedAt?.let { DetailFactRow("Published", it) }
                model.sizeBytes?.let { DetailFactRow("Package size", formatSize(it)) }
                val changelogUrl = model.changelogUrl
                if (changelogUrl != null && isSafeHttpsUrl(changelogUrl)) {
                    DetailLinkRow(label = "View changelog", url = changelogUrl)
                } else {
                    Text(
                        text = "No changelog has been published for this listing.",
                        color = colors.textMuted,
                        fontSize = 12.5.sp
                    )
                }
            }

            DetailsSection.DETAILS -> if (detailsExpanded) {
                detailFacts(model).forEach { (label, value) -> DetailFactRow(label, value) }
                if (model.tags.isNotEmpty()) TagRow(model.tags)
                if (model.hasMarketplaceEntry) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.inputBg.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                            .padding(8.dp)
                    ) {
                        Text(
                            text = "Community-submitted listing. Browsing does not imply this " +
                                "extension is safe — listings are not security audits or endorsements.",
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            }

            DetailsSection.FEATURES -> FeaturesContent(model)

            DetailsSection.PERMISSIONS -> PermissionsContent(model)
        }
    }
}

@Composable
private fun ReadmeEmptyState(message: String) {
    val colors = LocalCrestColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(colors.surface.copy(alpha = 0.65f))
            .border(1.dp, colors.border, RoundedCornerShape(6.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = CrestIcons.FileTextOutlined,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(28.dp)
        )
        Text(text = message, color = colors.textSecondary, fontSize = 12.5.sp)
    }
}

@Composable
private fun PermissionsContent(model: ExtensionDetailsUiModel) {
    val colors = LocalCrestColors.current
    val capabilities = model.capabilities
    val dangerousCount = capabilities.count { it in DANGEROUS_CAPABILITIES }

    Text(
        text = buildString {
            append("Requests ${capabilities.size} ")
            append(if (capabilities.size == 1) "capability" else "capabilities")
            if (dangerousCount > 0) append(" · $dangerousCount powerful")
        },
        color = colors.textSecondary,
        fontSize = 12.5.sp
    )
    Text(
        text = if (model.isInstalled) {
            "Capabilities declared by the installed package (extension.json)."
        } else {
            "Requested by the latest marketplace version."
        },
        color = colors.textMuted,
        fontSize = 11.5.sp
    )

    if (capabilities.isEmpty()) {
        Text(text = "None requested.", color = colors.textMuted, fontSize = 12.5.sp)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            capabilities.forEach { cap ->
                val dangerous = cap in DANGEROUS_CAPABILITIES
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (dangerous) {
                        Icon(
                            imageVector = CrestIcons.Warning,
                            contentDescription = "Powerful capability",
                            tint = colors.accentRed,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Text(
                        text = cap.id,
                        color = if (dangerous) colors.accentRed else colors.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = if (dangerous) FontWeight.Medium else FontWeight.Normal
                    )
                }
            }
        }
        if (dangerousCount > 0) {
            Text(
                text = "⚠ This extension requests powerful capabilities. Review its " +
                    "source repository before installing anything.",
                color = colors.accentRed,
                fontSize = 12.5.sp,
                lineHeight = 17.sp
            )
        }
    }
}

@Composable
private fun MetadataPanel(model: ExtensionDetailsUiModel, modifier: Modifier = Modifier) {
    val colors = LocalCrestColors.current
    Column(
        modifier = modifier
            .background(colors.surface)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Information",
            color = colors.textActive,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            detailFacts(model, compact = true).forEach { (label, value) ->
                DetailFactRow(label, value)
            }
        }

        if (model.tags.isNotEmpty()) {
            Text(
                text = "Tags",
                color = colors.textActive,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            TagRow(model.tags)
        }

        Text(
            text = "Capabilities",
            color = colors.textActive,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        val dangerous = model.capabilities.filter { it in DANGEROUS_CAPABILITIES }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (model.capabilities.isEmpty()) {
                    "None requested."
                } else {
                    "${model.capabilities.size} requested"
                },
                color = colors.textSecondary,
                fontSize = 12.sp
            )
            if (dangerous.isNotEmpty()) {
                Text(
                    text = "Powerful: ${dangerous.joinToString(", ") { it.id }}",
                    color = colors.accentRed,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }

        val links = listOfNotNull(
            model.repository?.let { "Repository" to it },
            model.homepage?.let { "Homepage" to it },
            model.changelogUrl?.let { "Changelog" to it }
        ).filter { isSafeHttpsUrl(it.second) }
        if (links.isNotEmpty()) {
            Text(
                text = "Links",
                color = colors.textActive,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                links.forEach { (label, url) -> DetailLinkRow(label = label, url = url) }
            }
        }
    }
}

private fun detailFacts(model: ExtensionDetailsUiModel, compact: Boolean = false): List<Pair<String, String>> {
    val facts = mutableListOf<Pair<String, String>>()
    facts += "Publisher" to model.publisher.ifBlank { "Unknown publisher" }
    facts += "Extension ID" to model.id
    val installedVersion = model.installedVersion
    val latestVersion = model.latestVersion
    if (installedVersion != null && latestVersion != null && installedVersion != latestVersion) {
        facts += "Installed version" to "v$installedVersion"
        facts += "Latest version" to "v$latestVersion"
    } else {
        model.displayVersion?.let { facts += "Version" to "v$it" }
    }
    if (!compact) {
        facts += "Status" to when {
            model.isError -> "Error"
            !model.isInstalled -> "Not installed"
            model.isEnabled -> "Installed · Enabled"
            else -> "Installed · Disabled"
        }
    }
    model.categoryLabel?.let { facts += "Category" to it }
    model.license?.let { facts += "License" to it }
    model.publishedAt?.let { facts += "Published" to it }
    model.sizeBytes?.let { facts += "Package size" to formatSize(it) }
    if (model.minCrestVersion != null || model.maxCrestVersion != null) {
        facts += "Requires Crest" to buildString {
            append("≥ ")
            append(model.minCrestVersion ?: "—")
            model.maxCrestVersion?.let { append(" · ≤ "); append(it) }
        }
    }
    model.manifestSchemaVersion?.let { facts += "Manifest schema" to it.toString() }
    model.sha256?.let { facts += "SHA-256" to it }
    return facts
}

/**
 * VS Code's Features tab, adapted to Crest's manifest: structured
 * contribution rows (commands with shortcuts, languages with their
 * file extensions/filenames, themes) plus activation events.
 */
@Composable
private fun FeaturesContent(model: ExtensionDetailsUiModel) {
    val colors = LocalCrestColors.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (model.contributedCommands.isNotEmpty()) {
            FeatureSubsection("Commands") {
                model.contributedCommands.forEach { cmd ->
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = cmd.title,
                                color = colors.textPrimary,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            cmd.shortcut?.takeIf { it.isNotBlank() }?.let { shortcut ->
                                Text(
                                    text = shortcut,
                                    color = colors.textMuted,
                                    fontSize = 11.sp,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    maxLines = 1
                                )
                            }
                        }
                        Text(
                            text = "${cmd.category} · ${cmd.command}",
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (model.contributedLanguages.isNotEmpty()) {
            FeatureSubsection("Languages") {
                model.contributedLanguages.forEach { lang ->
                    Column {
                        Text(
                            text = lang.id,
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val detail = buildList {
                            if (lang.extensions.isNotEmpty()) add(lang.extensions.joinToString(" "))
                            if (lang.filenames.isNotEmpty()) add(lang.filenames.joinToString(", "))
                        }.joinToString(" · ")
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                color = colors.textMuted,
                                fontSize = 11.5.sp,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (model.contributedThemes.isNotEmpty()) {
            FeatureSubsection("Themes") {
                model.contributedThemes.forEach { theme ->
                    Column {
                        Text(
                            text = theme.label,
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${theme.id} · ${theme.uiTheme}",
                            color = colors.textMuted,
                            fontSize = 11.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (model.activationEvents.isNotEmpty()) {
            FeatureSubsection("Activation events") {
                model.activationEvents.forEach { event ->
                    Text(
                        text = event,
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun FeatureSubsection(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalCrestColors.current
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(
            text = title,
            color = colors.textActive,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagRow(tags: List<String>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        tags.forEach { tag -> ExtensionBadge(label = "#$tag") }
    }
}

@Composable
private fun DetailFactRow(label: String, value: String) {
    val colors = LocalCrestColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = colors.textMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(end = 8.dp)
        )
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 12.sp,
            // VS Code renders identifier/version values as <code>.
            fontFamily = if (label == "Extension ID" || label == "SHA-256") {
                androidx.compose.ui.text.font.FontFamily.Monospace
            } else {
                androidx.compose.ui.text.font.FontFamily.Default
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

@Composable
private fun DetailLinkRow(label: String, url: String) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    if (!isSafeHttpsUrl(url)) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { openHttpsUrl(context, url) }
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = colors.accentPrimary, fontSize = 12.5.sp)
        Icon(
            imageVector = CrestIcons.ChevronRight,
            contentDescription = "Open $label",
            tint = colors.textMuted,
            modifier = Modifier.size(14.dp)
        )
    }
}

// ---------------------------------------------------------------- README loading

private sealed interface ReadmeLoad {
    data object Loading : ReadmeLoad
    data class Found(val text: String) : ReadmeLoad
    data object Missing : ReadmeLoad
    data object NotApplicable : ReadmeLoad
}

private val README_CANDIDATES = listOf(
    "README.md",
    "readme.md",
    "README.MD",
    "Readme.md",
    "README.markdown",
    "readme.markdown"
)

private const val MAX_README_BYTES = 512 * 1024

private fun loadReadme(rootDir: File): ReadmeLoad = runCatching {
    val root = rootDir.canonicalFile
    if (!root.isDirectory) return ReadmeLoad.Missing
    for (name in README_CANDIDATES) {
        val candidate = File(root, name).canonicalFile
        if (!candidate.isFile || !candidate.toPath().startsWith(root.toPath())) continue
        val bytes = candidate.inputStream().use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (total < MAX_README_BYTES) {
                val read = stream.read(buffer, 0, minOf(buffer.size, MAX_README_BYTES - total))
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
            out.toByteArray()
        }
        val text = String(bytes, Charsets.UTF_8)
        return if (text.isBlank()) ReadmeLoad.Missing else ReadmeLoad.Found(text)
    }
    ReadmeLoad.Missing
}.getOrDefault(ReadmeLoad.Missing)

// ---------------------------------------------------------------- safe links (moved from the retired dialog)

internal fun isSafeHttpsUrl(url: String): Boolean {
    val parsed = runCatching { URL(url) }.getOrNull() ?: return false
    return parsed.protocol == "https" && parsed.host.isNotEmpty() && parsed.userInfo == null
}

internal fun openHttpsUrl(context: android.content.Context, url: String) {
    if (!isSafeHttpsUrl(url)) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

private fun formatSize(bytes: Long): String =
    if (bytes < 1024) "$bytes B"
    else String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
