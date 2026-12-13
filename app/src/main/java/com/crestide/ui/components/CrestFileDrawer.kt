package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.crestide.core.model.FileTypeRegistry
import com.crestide.core.settings.SettingsManager
import com.crestide.ui.ExplorerUiState
import com.crestide.ui.components.drawer.*
import com.crestide.ui.theme.LocalCrestColors
import java.io.File

enum class SideBarView {
    EXPLORER,
    SEARCH,
    SOURCE_CONTROL
}

data class FileTreeItem(
    val id: String,
    val name: String,
    val isDirectory: Boolean,
    val level: Int = 0,
    val path: String = id
)

data class FileClipboardItem(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val isCut: Boolean
)

/**
 * Helper to get extension-based file icons and colors (Seti theme style).
 * Preserved for internal compatibility with CommandPalette and drawer panes.
 */
internal fun getFileIcon(filename: String): Pair<ImageVector, Color> = FileTypeRegistry.getFileIcon(filename)

/**
 * Pixel-perfect Left Side Bar for Crest-IDE.
 * Modular container composing:
 * 1. Activity Bar (48dp dock on left)
 * 2. Primary Side Bar Pane (Explorer, Search, or Source Control)
 */
@Composable
fun CrestFileDrawer(
    projectName: String = "Crest Project",
    fileList: List<FileTreeItem> = emptyList(),
    openTabs: List<CrestTabItem> = emptyList(),
    outlineSymbols: List<OutlineSymbolEntry> = emptyList(),
    activeTabId: String = "",
    workspaceDir: File? = null,
    settingsManager: SettingsManager,
    fileClipboard: FileClipboardItem? = null,
    onFileSelect: (FileTreeItem) -> Unit = {},
    onSymbolSelect: (OutlineSymbolEntry) -> Unit = {},
    onMatchSelect: (path: String, line: Int, col: Int) -> Unit = { _, _, _ -> },
    onCreateItem: (parentDir: File?, name: String, isFolder: Boolean) -> Unit = { _, _, _ -> },
    onRenameItem: (item: FileTreeItem, newName: String) -> Unit = { _, _ -> },
    onCutItem: (FileTreeItem) -> Unit = {},
    onCopyItem: (FileTreeItem) -> Unit = {},
    onPasteItem: (targetDir: File?) -> Unit = {},
    onRefreshClick: () -> Unit = {},
    onDeleteClick: (FileTreeItem) -> Unit = {},
    onExtensionsClick: () -> Unit = {},
    onTerminalClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onCloseDrawer: () -> Unit = {},
    explorerState: ExplorerUiState = ExplorerUiState(),
    workspaceTreeLoaded: Boolean = false,
    onExplorerStateChange: ((ExplorerUiState) -> ExplorerUiState) -> Unit = {},
    onTreeScrollChanged: (index: Int, offset: Int) -> Unit = { _, _ -> },
    onConsumeTreeScrollRestore: (inlineActive: Boolean) -> Pair<Int, Int>? = { null },
    onViewOptionsOpen: (Rect) -> Unit = {},
    viewOptionsOpen: Boolean = false
) {
    // Selected pane is owned by the ViewModel's persisted explorer state
    // (survives drawer close/reopen, config change, and cold restart).
    val activeView = explorerState.activeView
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    Row(
        modifier = Modifier
            .fillMaxHeight()
            .width(310.dp)
            .background(LocalCrestColors.current.surface)
    ) {
        // =====================================================================
        // 1. ACTIVITY BAR (48dp Width - Exact VS Code Left Dock)
        // =====================================================================
        ActivityBar(
            activeView = activeView,
            onViewSelect = { view ->
                focusManager.clearFocus()
                keyboardController?.hide()
                onExplorerStateChange { it.copy(activeView = view) }
            },
            onExtensionsClick = {
                focusManager.clearFocus()
                keyboardController?.hide()
                onExtensionsClick()
            },
            onTerminalClick = {
                focusManager.clearFocus()
                keyboardController?.hide()
                onTerminalClick()
            },
            onSettingsClick = {
                focusManager.clearFocus()
                keyboardController?.hide()
                onSettingsClick()
            }
        )

        // =====================================================================
        // 2. PRIMARY SIDE BAR PANE (~262dp Width)
        // =====================================================================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            when (activeView) {
                SideBarView.EXPLORER -> {
                    ExplorerPane(
                        projectName = projectName,
                        fileList = fileList,
                        openTabs = openTabs,
                        outlineSymbols = outlineSymbols,
                        activeTabId = activeTabId,
                        workspaceDir = workspaceDir,
                        fileClipboard = fileClipboard,
                        explorerState = explorerState,
                        workspaceTreeLoaded = workspaceTreeLoaded,
                        onExplorerStateChange = onExplorerStateChange,
                        onTreeScrollChanged = onTreeScrollChanged,
                        onConsumeTreeScrollRestore = onConsumeTreeScrollRestore,
                        onViewOptionsOpen = onViewOptionsOpen,
                        viewOptionsOpen = viewOptionsOpen,
                        onFileSelect = onFileSelect,
                        onSymbolSelect = onSymbolSelect,
                        onCreateItem = onCreateItem,
                        onRenameItem = onRenameItem,
                        onCutItem = onCutItem,
                        onCopyItem = onCopyItem,
                        onPasteItem = onPasteItem,
                        onRefreshClick = onRefreshClick,
                        onDeleteClick = onDeleteClick,
                        onTerminalClick = onTerminalClick
                    )
                }
                SideBarView.SEARCH -> {
                    SearchPane(
                        settingsManager = settingsManager,
                        fileList = fileList,
                        workspaceRootPath = workspaceDir?.absolutePath,
                        onFileSelect = onFileSelect,
                        onMatchSelect = onMatchSelect
                    )
                }
                SideBarView.SOURCE_CONTROL -> {
                    SourceControlPane()
                }
            }
        }
    }
}
