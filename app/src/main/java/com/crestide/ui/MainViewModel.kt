package com.crestide.ui

import android.content.Context
import android.webkit.WebView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.crestide.core.filesystem.GitignoreMatcher
import com.crestide.editor.MythicBridge
import com.crestide.runtime.TerminalSessionManager
import com.crestide.ui.components.CrestTabItem
import com.crestide.ui.components.FileClipboardItem
import com.crestide.ui.components.FileTreeItem
import com.crestide.ui.components.SideBarView
import com.crestide.workspace.ExplorerSnapshot
import com.crestide.workspace.PaneSnapshot
import com.crestide.workspace.ProjectFileIndex
import com.crestide.workspace.WorkspaceManager
import com.crestide.workspace.WorkspaceFileWatcher
import com.crestide.workspace.WorkspaceStateStore
import com.crestide.core.settings.SettingsBaseState
import com.crestide.core.settings.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class EditorPaneState(
    val id: Int,
    val tabs: List<CrestTabItem> = emptyList(),
    val activeTabId: String = "",
    val activeLanguage: String = "-",
    /**
     * This pane's independent terminal-tab instances, each identified by a
     * unique runtime id (the session-registry key in
     * `TerminalSessionManager`), in creation order. Deliberately NOT
     * entries in [tabs]: every tab there is a file path, and persistence,
     * content sync, saves and split adoption all rely on that. The tab
     * strip synthesizes one tab per instance id (see
     * [TerminalTabPlan.displayTabs]). These instances are unrelated to
     * the split-panel terminal; they coexist with separate sessions.
     * [activeTerminalTabInstanceId] is the instance currently displayed
     * by this pane, or null when an editor (file) tab is displayed; it is
     * invariantly either null or an element of [terminalTabInstanceIds].
     */
    val terminalTabInstanceIds: List<String> = emptyList(),
    val activeTerminalTabInstanceId: String? = null,
    /**
     * Bumped every time this pane slot gets a fresh editor surface (i.e. each split).
     * The UI keys its secondary WebView on it so a collapse followed by another split
     * can never resurrect the previous, already destroyed WebView instance.
     */
    val editorGeneration: Int = 0
)

/**
 * Persisted Explorer drawer state (runtime form: absolute paths, the same
 * form [FileTreeItem.path] uses). Mirrored to disk as workspace-relative
 * paths by [WorkspaceStateStore]; this flow is the runtime truth.
 */
data class ExplorerUiState(
    val activeView: SideBarView = SideBarView.EXPLORER,
    val projectCollapsed: Boolean = false,
    val openEditorsCollapsed: Boolean = false,
    val outlineCollapsed: Boolean = true,
    val activeFilesVisible: Boolean = true,
    val outlineVisible: Boolean = true,
    val expandedPaths: Set<String> = emptySet(),
    val activeFolderPath: String? = null,
    val treeScrollIndex: Int = 0,
    val treeScrollOffset: Int = 0
)

class MainViewModel : ViewModel() {

    val projectFileIndex = ProjectFileIndex()

    private val _fileTreeItems = MutableStateFlow<List<FileTreeItem>>(emptyList())
    val fileTreeItems: StateFlow<List<FileTreeItem>> = _fileTreeItems.asStateFlow()

    private val _panes = MutableStateFlow(listOf(EditorPaneState(id = 0)))
    val panes: StateFlow<List<EditorPaneState>> = _panes.asStateFlow()

    private val _activePaneId = MutableStateFlow(0)
    val activePaneId: StateFlow<Int> = _activePaneId.asStateFlow()

    private val _openTabs = MutableStateFlow<List<CrestTabItem>>(emptyList())
    val openTabs: StateFlow<List<CrestTabItem>> = _openTabs.asStateFlow()

    private val _activeTabId = MutableStateFlow("")
    val activeTabId: StateFlow<String> = _activeTabId.asStateFlow()

    private val _activeLanguage = MutableStateFlow("javascript")
    val activeLanguage: StateFlow<String> = _activeLanguage.asStateFlow()

    // =========================================================================
    // WORKSPACE UI PERSISTENCE (disk sidecar owned via initWorkspaceState)
    // =========================================================================

    private var workspaceStateStore: WorkspaceStateStore? = null
    private var workspaceStateInitialized = false

    // One-shot guard for loadWorkspace's cold-start auto-open: loadWorkspace is
    // re-issued on activity recreation (e.g. rotation), and must not resurrect a
    // file after the user has closed every tab.
    private var autoOpenConsumed = false
    private var persistPanesDebounceJob: Job? = null
    private var persistScrollJob: Job? = null
    private var treeScrollRestorePending = false

    private val _explorerState = MutableStateFlow(ExplorerUiState())
    val explorerState: StateFlow<ExplorerUiState> = _explorerState.asStateFlow()

    /** True once the full recursive tree list (not the root fast-path) is published. */
    private val _workspaceTreeLoaded = MutableStateFlow(false)
    val workspaceTreeLoaded: StateFlow<Boolean> = _workspaceTreeLoaded.asStateFlow()

    // =========================================================================
    // SHARED DOCUMENT STATE (split-pane safety)
    //
    // Split panes own separate WebViews, and each WebView owns its own editor
    // buffer. Without a shared source of truth the two panes silently diverge
    // and the last save wins. These structures keep a single canonical copy of
    // the live content per path and let us tell which buffers a WebView has.
    // =========================================================================

    /** Latest live content per absolute path, including unsaved edits. */
    private val latestContent = ConcurrentHashMap<String, String>()

    /** Hash of the last content we pushed to other panes, used to ignore echo events. */
    private val syncedContentHashes = ConcurrentHashMap<String, Int>()

    /** Monotonic token handed to each new secondary pane surface. */
    private var editorGenerationCounter = 0

    /**
     * Per-surface buffer bookkeeping (loaded paths + the path each surface's
     * buffer currently displays). The loaded set only says "this surface has
     * seen this file at some point"; the editor buffer itself is single, so
     * anything that injects content into a pane must look at the showing
     * entry, not at the set. See [SurfaceBufferState] for the invariant that
     * tab close used to break.
     */
    private val surfaceBuffers = SurfaceBufferState<WebView>()

    /** Set by the UI: pushes canonical content into every other pane showing this path. */
    var onContentSyncRequested: ((path: String, content: String, sourcePaneId: Int) -> Unit)? = null

    /**
     * Set by the UI: the WebView currently hosting pane [id], if it exists.
     *
     * Pane-targeted operations must never fall back to the *active* surface: those
     * two are different panes in a split, and routing a secondary-pane tab close
     * into the primary WebView replaced the primary editor's buffer with the other
     * pane's file (the "closing a split tab blanks the primary editor" bug).
     */
    var webViewForPane: ((id: Int) -> WebView?)? = null

    /** The surface for [paneId], falling back to [explicit] only when it was passed in. */
    private fun resolveWebView(explicit: WebView?, paneId: Int): WebView? =
        explicit ?: webViewForPane?.invoke(paneId)

    fun isPathLoaded(webView: WebView?, path: String): Boolean {
        if (webView == null) return false
        return surfaceBuffers.isLoaded(webView, path)
    }

    /**
     * Drops all buffer bookkeeping for a freshly created surface.
     *
     * A new WebView starts with an empty buffer and no current file, so any
     * loaded/showing entry for it is stale by definition; keeping it would
     * make `openFile`/adoption skip mounting content and leave the pane blank.
     */
    fun forgetAllPathsLoaded(webView: WebView?) {
        if (webView == null) return
        surfaceBuffers.onSurfaceCreated(webView)
        settingsBufferSync.clearSurface(webView)
    }

    /** Drops all buffer bookkeeping for a surface that was destroyed. */
    fun forgetSurface(webView: WebView?) {
        if (webView == null) return
        surfaceBuffers.reset(webView)
        settingsBufferSync.clearSurface(webView)
    }

    fun markPathLoaded(webView: WebView?, path: String) {
        if (webView == null) return
        surfaceBuffers.markLoaded(webView, path)
    }

    /**
     * Records which buffer a WebView is displaying, so content can be injected into it
     * without replacing whatever else it happens to hold.
     */
    fun markBufferPath(webView: WebView?, path: String) {
        if (webView == null) return
        surfaceBuffers.markShowing(webView, path)
    }

    /** True when [webView] is currently displaying the buffer for [path]. */
    fun isBufferShowing(webView: WebView?, path: String): Boolean {
        if (webView == null || path.isEmpty()) return false
        return surfaceBuffers.isShowing(webView, path)
    }

    /**
     * The JS buffer for [path] on [webView] was closed (`CrestEditorAPI.closeFile`):
     * its model is deleted and, if it was current, the buffer is empty with no
     * current file. Kotlin's belief must match, or a later split reopen trusts
     * `isBufferShowing` and syncs canonical content into a surface that will
     * not paint it — the blank secondary pane after a tab-icon close. Only
     * this surface is touched; another pane showing the same path is unaffected.
     */
    fun forgetClosedBuffer(webView: WebView?, path: String) {
        if (webView == null) return
        surfaceBuffers.onBufferClosed(webView, path)
    }

    /** `CrestEditorAPI.clearEditor()` was sent to [webView]: it now shows nothing. */
    fun forgetClearedBuffer(webView: WebView?) {
        if (webView == null) return
        surfaceBuffers.onBufferCleared(webView)
    }

    /** `renameModel(oldPath, newPath)` was sent to [webView]: its belief follows. */
    fun noteRenamedBuffer(webView: WebView?, oldPath: String, newPath: String) {
        if (webView == null) return
        surfaceBuffers.onPathRenamed(webView, oldPath, newPath)
    }

    /**
     * True when [content] is empty for [filePath] even though the tab is not marked
     * modified and a non-empty canonical copy (or a non-empty file on disk) exists.
     *
     * That combination is never a real edit: it means the WebView answered before its
     * buffer was mounted (freshly created or just adopted surface), and treating it as
     * content would truncate the file or blank the other pane.
     */
    fun isStaleEmptyBuffer(filePath: String, content: String): Boolean {
        val onDiskLength = runCatching { File(filePath).length() }.getOrNull()
        return EmptyBufferGuard.isStaleEmpty(
            content = content,
            tabModified = isTabModified(filePath),
            canonicalContent = latestContent[filePath],
            onDiskLength = onDiskLength
        )
    }

    private fun isTabModified(filePath: String): Boolean =
        _panes.value.any { pane -> pane.tabs.any { it.id == filePath && it.isModified } }

    /**
     * True when [content] reported by [surface] for [filePath] must not be
     * accepted as an edit: the surface is not ready, is not recorded as
     * displaying [filePath] (uninitialized, just closed/cleared, or showing a
     * different file), or is a stale empty answer. See
     * [EmptyBufferGuard.isUntrustedReport].
     *
     * With no surface to verify against, falls back to the stale-empty check
     * only — background flows that legitimately have no live surface (e.g.
     * content already captured in the canonical copy) keep working, while a
     * blank answer for a file with content is still rejected.
     */
    fun isUntrustedBufferReport(filePath: String, content: String, surface: WebView?): Boolean {
        if (surface == null) return isStaleEmptyBuffer(filePath, content)
        val onDiskLength = runCatching { File(filePath).length() }.getOrNull()
        return EmptyBufferGuard.isUntrustedReport(
            content = content,
            surfaceReady = MythicBridge.isEditorReady(surface),
            surfaceShowsPath = isBufferShowing(surface, filePath),
            tabModified = isTabModified(filePath),
            canonicalContent = latestContent[filePath],
            onDiskLength = onDiskLength
        )
    }

    /** Records the canonical content for a path and remembers it to suppress echo broadcasts. */
    fun notePaneContent(path: String, content: String) {
        if (path.isEmpty()) return
        latestContent[path] = content
        syncedContentHashes[path] = content.hashCode()
    }

    /** True when this content is just an echo of what we already pushed to the panes. */
    fun isSyncEcho(path: String, content: String): Boolean =
        syncedContentHashes[path] == content.hashCode()

    fun cachedContent(path: String): String? = latestContent[path]

    private fun syncLegacyFlowsFromActivePane() {
        val activePane = _panes.value.firstOrNull { it.id == _activePaneId.value } ?: _panes.value.firstOrNull()
        if (activePane != null) {
            _openTabs.value = activePane.tabs
            _activeTabId.value = activePane.activeTabId
            _activeLanguage.value = activePane.activeLanguage
        }
    }

    private fun updatePane(paneId: Int, transform: (EditorPaneState) -> EditorPaneState) {
        _panes.value = _panes.value.map { if (it.id == paneId) transform(it) else it }
        syncLegacyFlowsFromActivePane()
    }

    private fun updateAllPanes(transform: (EditorPaneState) -> EditorPaneState) {
        _panes.value = _panes.value.map(transform)
        syncLegacyFlowsFromActivePane()
    }

    fun setActivePane(paneId: Int) {
        if (_panes.value.any { it.id == paneId } && _activePaneId.value != paneId) {
            _activePaneId.value = paneId
            syncLegacyFlowsFromActivePane()
        }
    }

    fun splitEditor() {
        val current = _panes.value
        if (current.size >= 2) {
            // Toggle focus to the secondary pane if already split
            val other = current.firstOrNull { it.id != _activePaneId.value }
            if (other != null) {
                setActivePane(other.id)
            }
            return
        }
        val sourcePane = current.firstOrNull { it.id == _activePaneId.value } ?: current.first()
        // A fresh generation forces a brand-new editor surface for this split, so a
        // WebView destroyed by a previous collapse can never be reused by mistake.
        // The new pane copies the source's active file tab. If the source's
        // terminal tab is the active display, the new pane mirrors it with a
        // NEW independent terminal instance (minted here, only in that case);
        // the source instance/session is never reused or shared.
        val generation = ++editorGenerationCounter
        val newTerminalInstanceId = if (TerminalTabPlan.isTabShowing(sourcePane)) {
            nextTerminalTabInstanceId()
        } else {
            null
        }
        val newPane = TerminalTabPlan.newSplitPane(sourcePane, generation, newTerminalInstanceId)
        _panes.value = current + newPane
        _activePaneId.value = 1
        syncLegacyFlowsFromActivePane()
    }

    fun closeSplitPane(paneId: Int) {
        val current = _panes.value
        if (current.size <= 1) return
        // Pane 0 is the primary slot the single-pane UI renders into, so collapsing a
        // split always removes the secondary pane and keeps editor ids stable.
        val targetId = if (paneId == 0) (current.firstOrNull { it.id != 0 }?.id ?: return) else paneId
        val closing = current.firstOrNull { it.id == targetId } ?: return
        val primary = current.firstOrNull { it.id == 0 } ?: current.first { it.id != targetId }

        // Move the closing pane's tabs into the primary pane instead of dropping them,
        // so collapsing a split can never silently discard unsaved work. The
        // primary keeps its own terminal-tab state (see TerminalTabPlan).
        val mergedPrimary = TerminalTabPlan.mergeClosingPaneIntoPrimary(primary, closing)

        val remaining = current
            .filterNot { it.id == targetId }
            .map { if (it.id == primary.id) mergedPrimary else it }
        _panes.value = remaining
        // The closing pane's terminal-tab instances (if any) die with the
        // pane — every one of them, or its PTY would leak until process
        // end; the primary's own instances and the panel terminal are
        // different instance ids and stay untouched.
        closing.terminalTabInstanceIds.forEach { TerminalSessionManager.terminateSession(it) }
        if (_activePaneId.value == targetId || remaining.none { it.id == _activePaneId.value }) {
            _activePaneId.value = remaining.first().id
        }
        syncLegacyFlowsFromActivePane()
    }

    private val _showTerminal = MutableStateFlow(false)
    val showTerminal: StateFlow<Boolean> = _showTerminal.asStateFlow()

    private val _showSettings = MutableStateFlow(false)
    val showSettings: StateFlow<Boolean> = _showSettings.asStateFlow()

    private val _showExtensions = MutableStateFlow(false)
    val showExtensions: StateFlow<Boolean> = _showExtensions.asStateFlow()

    // Delete dialog states
    private val _showDeleteDialog = MutableStateFlow(false)
    val showDeleteDialog: StateFlow<Boolean> = _showDeleteDialog.asStateFlow()

    private val _deleteTargetItem = MutableStateFlow<FileTreeItem?>(null)
    val deleteTargetItem: StateFlow<FileTreeItem?> = _deleteTargetItem.asStateFlow()

    // File drawer cut/copy clipboard state
    private val _fileClipboard = MutableStateFlow<FileClipboardItem?>(null)
    val fileClipboard: StateFlow<FileClipboardItem?> = _fileClipboard.asStateFlow()

    // Unsaved changes close confirmation state
    private val _pendingCloseTab = MutableStateFlow<CrestTabItem?>(null)
    val pendingCloseTab: StateFlow<CrestTabItem?> = _pendingCloseTab.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    var onFileSavedListener: ((String) -> Unit)? = null

    fun showToastMessage(message: String) {
        _toastMessage.value = message
    }

    fun clearToastMessage() {
        _toastMessage.value = null
    }

    fun loadWorkspace(context: Context, webView: WebView? = null) {
        storeAppContext(context)
        startFileWatcher(context)
        // Capture the cold-start auto-open decision synchronously, before the IO
        // launch, and consume it immediately: repeat passes on recreation skip it.
        val shouldAutoOpen = _openTabs.value.isEmpty() && !autoOpenConsumed
        autoOpenConsumed = true
        viewModelScope.launch(Dispatchers.IO) {
            val workspaceDir = WorkspaceManager.getWorkspaceDir(context)
            val settingsManager = settingsManagerRef
                ?: error("SettingsManager not initialized: initAutoSave must be called before workspace operations")
            val filesExclude = settingsManager.getFilesExclude()
            val showHiddenFiles = settingsManager.showHiddenFiles
            val gitignoreMatcher = if (settingsManager.isSearchUseIgnoreFiles()) {
                GitignoreMatcher.fromDirectory(workspaceDir)
            } else {
                GitignoreMatcher.EMPTY
            }
            val effectiveSearchExcludes = if (settingsManager.isSearchUseIgnoreFiles()) {
                settingsManager.getEffectiveSearchExcludes()
            } else {
                emptyMap()
            }

            // 1. FAST-PATH: Emit root-level items immediately (< 2ms)
            // File drawer shows files instantly with ZERO startup delay!
            val rootItems = WorkspaceManager.listRootFiles(workspaceDir, filesExclude, showHiddenFiles)
            _fileTreeItems.value = rootItems

            // 2. Open first valid code file immediately (skips large files and binaries).
            //    Cold start only (see shouldAutoOpen): later passes have no tabs open
            //    only because the user closed them, and must stay empty.
            if (shouldAutoOpen) {
                val firstFile = rootItems.firstOrNull { item ->
                    !item.isDirectory && WorkspaceManager.isCandidateAutoOpenFile(File(item.path))
                }
                firstFile?.let { item ->
                    openFile(File(item.path), webView)
                }
            }

            // 3. BACKGROUND PATH: Index project files asynchronously in background
            launch {
                projectFileIndex.indexWorkspace(workspaceDir, effectiveSearchExcludes, gitignoreMatcher)
            }

            // 4. Background recursive tree loading for subfolders
            val fullItems = WorkspaceManager.listFilesRecursively(workspaceDir, 0, filesExclude, workspaceDir, showHiddenFiles = showHiddenFiles)
            _fileTreeItems.value = fullItems
            _workspaceTreeLoaded.value = true
        }
    }

    // Multi-layer self-save echo suppression & dirty sync caches
    private val inFlightSaves = ConcurrentHashMap.newKeySet<String>()
    private val lastSavedContentHashes = ConcurrentHashMap<String, Int>()
    private val lastSavedTimestamps = ConcurrentHashMap<String, Long>()

    private var fileWatcher: WorkspaceFileWatcher? = null

    fun startFileWatcher(context: Context) {
        if (fileWatcher != null) return
        val workspaceDir = WorkspaceManager.getWorkspaceDir(context)
        fileWatcher = WorkspaceFileWatcher(
            rootDir = workspaceDir,
            coroutineScope = viewModelScope,
            onFileModified = { file ->
                handleExternalFileModified(file)
            },
            onFileDeleted = { file ->
                handleExternalFileDeleted(file)
            },
            onWorkspaceChanged = {
                refreshWorkspace(context)
            }
        )
        fileWatcher?.start()
    }

    private fun handleExternalFileDeleted(file: File) {
        projectFileIndex.removeFile(file)
        val path = file.absolutePath
        val dirPrefix = path + File.separator
        var marked = false
        updateAllPanes { pane ->
            pane.copy(
                tabs = pane.tabs.map { tab ->
                    if (tab.id == path || tab.id.startsWith(dirPrefix)) {
                        marked = true
                        tab.copy(isOrphaned = true)
                    } else {
                        tab
                    }
                }
            )
        }
        if (marked) {
            _toastMessage.value = "${file.name} (deleted from disk)"
        }
    }

    private fun handleExternalFileModified(file: File) {
        val path = file.absolutePath
        val isOpenInAnyPane = _panes.value.any { p -> p.tabs.any { it.id == path } }
        if (!isOpenInAnyPane) return

        // 1. Origin tracking: Ignore if this file is actively being saved by Crest Editor
        if (inFlightSaves.contains(path)) return

        // 2. Dirty check: NEVER overwrite unsaved / dirty editor models
        val dirtyInAnyPane = _panes.value.any { p -> p.tabs.any { it.id == path && it.isModified } }
        if (dirtyInAnyPane) {
            _toastMessage.value = "External changes detected in ${file.name}. Keeping unsaved changes."
            return
        }

        viewModelScope.launch {
            // 3. Read current disk content
            val readResult = WorkspaceManager.readFileContent(file)
            val diskContent = readResult.getOrNull() ?: return@launch

            // 4. Content validation (Multi-layer echo prevention)
            val diskContentHash = diskContent.hashCode()
            if (diskContentHash == lastSavedContentHashes[path]) {
                // Content identical to our last known/saved version
                return@launch
            }

            // 5. Update cache & synchronize with every pane showing this file
            lastSavedContentHashes[path] = diskContentHash
            lastSavedTimestamps[path] = file.lastModified()
            notePaneContent(path, diskContent)
            onContentSyncRequested?.invoke(path, diskContent, -1)
        }
    }

    fun stopFileWatcher() {
        fileWatcher?.stop()
        fileWatcher = null
    }

    override fun onCleared() {
        super.onCleared()
        stopFileWatcher()
    }

    fun refreshWorkspace(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            val workspaceDir = WorkspaceManager.getWorkspaceDir(context)
            val settingsManager = settingsManagerRef
                ?: error("SettingsManager not initialized: initAutoSave must be called before workspace operations")
            val filesExclude = settingsManager.getFilesExclude()
            val showHiddenFiles = settingsManager.showHiddenFiles
            val gitignoreMatcher = if (settingsManager.isSearchUseIgnoreFiles()) {
                GitignoreMatcher.fromDirectory(workspaceDir)
            } else {
                GitignoreMatcher.EMPTY
            }
            val effectiveSearchExcludes = if (settingsManager.isSearchUseIgnoreFiles()) {
                settingsManager.getEffectiveSearchExcludes()
            } else {
                emptyMap()
            }

            // Fast-path: update root items first
            val rootItems = WorkspaceManager.listRootFiles(workspaceDir, filesExclude, showHiddenFiles)
            _fileTreeItems.value = rootItems

            launch {
                projectFileIndex.indexWorkspace(workspaceDir, effectiveSearchExcludes, gitignoreMatcher)
            }

            _fileTreeItems.value = WorkspaceManager.listFilesRecursively(workspaceDir, 0, filesExclude, workspaceDir, showHiddenFiles = showHiddenFiles)
            _workspaceTreeLoaded.value = true
        }
    }

    // =========================================================================
    // WORKSPACE UI PERSISTENCE
    // Restoration is STATE-ONLY: it must never call openFile(). Restored pane
    // documents are opened by the existing WebView-ready hooks from pane
    // state; non-active tabs load lazily on activation through openFile's
    // normal disk-read + buffer-guard path (dirty buffers are not persisted
    // and keep today's exact behavior). Persistence collectors start only
    // AFTER restoration so defaults can never overwrite stored state.
    // Must be called BEFORE loadWorkspace() (its auto-open step checks tabs).
    // =========================================================================

    fun initWorkspaceState(store: WorkspaceStateStore, workspaceDir: File) {
        if (workspaceStateInitialized) return
        workspaceStateInitialized = true
        workspaceStateStore = store
        val snapshot = store.snapshot()
        val rootAbs = workspaceDir.absolutePath

        val restoredPanes = WorkspaceStateStore.restorePanes(snapshot.panes, rootAbs) { File(it).isFile }
        if (restoredPanes.isNotEmpty()) {
            _panes.value = restoredPanes.mapIndexed { index, pane ->
                EditorPaneState(
                    id = index,
                    tabs = pane.tabs.map { CrestTabItem(id = it, title = File(it).name) },
                    activeTabId = pane.activeTabId,
                    activeLanguage = if (pane.activeTabId.isNotEmpty()) {
                        WorkspaceManager.detectLanguage(File(pane.activeTabId).name)
                    } else "-",
                    // Fresh secondary surface gets a fresh generation, like splitEditor.
                    editorGeneration = if (index == 0) 0 else ++editorGenerationCounter
                )
            }
            _activePaneId.value = if (_panes.value.any { it.id == snapshot.activePaneId }) {
                snapshot.activePaneId
            } else {
                _panes.value.first().id
            }
            syncLegacyFlowsFromActivePane()
        }

        _explorerState.value = ExplorerUiState(
            activeView = runCatching { SideBarView.valueOf(snapshot.activeView) }
                .getOrDefault(SideBarView.EXPLORER),
            projectCollapsed = snapshot.projectCollapsed,
            openEditorsCollapsed = snapshot.openEditorsCollapsed,
            outlineCollapsed = snapshot.outlineCollapsed,
            activeFilesVisible = snapshot.activeFilesVisible,
            outlineVisible = snapshot.outlineVisible,
            expandedPaths = snapshot.expandedPaths
                .mapNotNull { WorkspaceStateStore.absolutize(it, rootAbs) }
                .filter { File(it).isDirectory }
                .toSet(),
            activeFolderPath = snapshot.activeFolderPath
                ?.let { WorkspaceStateStore.absolutize(it, rootAbs) }
                ?.takeIf { File(it).isDirectory },
            treeScrollIndex = snapshot.treeScrollIndex,
            treeScrollOffset = snapshot.treeScrollOffset
        )
        treeScrollRestorePending = snapshot.treeScrollIndex > 0 || snapshot.treeScrollOffset > 0

        launchPersistCollectors(store)
    }

    private fun launchPersistCollectors(store: WorkspaceStateStore) {
        viewModelScope.launch { _panes.collect { schedulePersistPanes(store) } }
        viewModelScope.launch { _activePaneId.collect { schedulePersistPanes(store) } }
    }

    private fun schedulePersistPanes(store: WorkspaceStateStore) {
        persistPanesDebounceJob?.cancel()
        persistPanesDebounceJob = viewModelScope.launch {
            delay(250)
            savePanesNow(store)
        }
    }

    /** Reads CURRENT pane state at write time (never a collector-captured snapshot). */
    private fun savePanesNow(store: WorkspaceStateStore) {
        val snapshots = _panes.value.map { pane ->
            PaneSnapshot(
                // File tabs only: the runtime-only terminal tab is never persisted.
                tabs = TerminalTabPlan.persistableTabIds(pane)
                    .mapNotNull { store.relativize(it) },
                activeTabId = store.relativize(TerminalTabPlan.persistableActiveTabId(pane)) ?: ""
            )
        }
        store.savePanes(snapshots, _activePaneId.value)
    }

    fun updateExplorerState(transform: (ExplorerUiState) -> ExplorerUiState) {
        val next = transform(_explorerState.value)
        if (next == _explorerState.value) return
        _explorerState.value = next
        persistExplorerState(next)
    }

    fun updateTreeScroll(index: Int, offset: Int) {
        val current = _explorerState.value
        if (current.treeScrollIndex == index && current.treeScrollOffset == offset) return
        _explorerState.value = current.copy(treeScrollIndex = index, treeScrollOffset = offset)
        persistScrollJob?.cancel()
        persistScrollJob = viewModelScope.launch {
            delay(400)
            persistExplorerState(_explorerState.value)
        }
    }

    private fun persistExplorerState(state: ExplorerUiState) {
        val store = workspaceStateStore ?: return
        store.saveExplorer(
            ExplorerSnapshot(
                activeView = state.activeView.name,
                projectCollapsed = state.projectCollapsed,
                openEditorsCollapsed = state.openEditorsCollapsed,
                outlineCollapsed = state.outlineCollapsed,
                activeFilesVisible = state.activeFilesVisible,
                outlineVisible = state.outlineVisible,
                expandedPaths = state.expandedPaths.mapNotNull { store.relativize(it) },
                activeFolderPath = state.activeFolderPath?.let { store.relativize(it) },
                treeScrollIndex = state.treeScrollIndex,
                treeScrollOffset = state.treeScrollOffset
            )
        )
    }

    /**
     * One-shot tree-scroll restore token. Consumed (and dropped) when an
     * inline create/rename row is active, so a later drawer reopen can never
     * yank the scroll position away from user-driven scrolling.
     */
    fun consumeTreeScrollRestore(inlineActive: Boolean): Pair<Int, Int>? {
        if (!treeScrollRestorePending) return null
        treeScrollRestorePending = false
        if (inlineActive) return null
        val state = _explorerState.value
        return state.treeScrollIndex to state.treeScrollOffset
    }

    /** Synchronous flush for ON_PAUSE: cancel pending debounces, save current state now. */
    fun flushWorkspaceState() {
        val store = workspaceStateStore ?: return
        persistPanesDebounceJob?.cancel()
        persistScrollJob?.cancel()
        savePanesNow(store)
        persistExplorerState(_explorerState.value)
    }

    private var pendingClosePaneId: Int = 0

    fun openFile(file: File, webView: WebView?, paneId: Int = _activePaneId.value) {
        if (file.isDirectory) return
        // Pane-scoped: a server-side fallback to the *active* WebView would mount the
        // file into whichever pane happens to be focused, not the one that asked.
        val webView = resolveWebView(webView, paneId)

        viewModelScope.launch(Dispatchers.IO) {
            val path = file.absolutePath
            val language = WorkspaceManager.detectLanguage(file.name)
            val targetPane = _panes.value.firstOrNull { it.id == paneId } ?: _panes.value.first()
            val currentTabs = targetPane.tabs
            val existingTab = currentTabs.find { it.id == path }

            // This WebView already holds the live buffer: never replace it with disk
            // content, otherwise unsaved edits are lost when re-selecting a tab or
            // when re-opening a file that is already loaded.
            if (isPathLoaded(webView, path)) {
                updatePane(targetPane.id) { pane ->
                    // Showing a file reveals the editor over any terminal tab in
                    // this pane; the terminal tab itself (and its session) stays.
                    TerminalTabPlan.withEditorTabActivated(
                        pane.copy(activeTabId = path, activeLanguage = language)
                    )
                }
                withContext(Dispatchers.Main) {
                    MythicBridge.openFile(webView, path, null, language, existingTab?.isModified == true)
                    markBufferPath(webView, path)
                }
                return@launch
            }

            // Read content on background thread (safely handles large/binary files)
            val readResult = WorkspaceManager.readFileContent(file)
            if (readResult.isFailure) {
                val errorMsg = readResult.exceptionOrNull()?.message ?: "Could not open ${file.name}"
                _toastMessage.value = errorMsg
                return@launch
            }
            val diskContent = readResult.getOrDefault("")

            // If any pane holds unsaved edits for this path, its in-memory copy is
            // the source of truth. Fall back to disk only when nothing is dirty.
            val dirtyElsewhere = _panes.value.any { p -> p.tabs.any { it.id == path && it.isModified } }
            val content = if (dirtyElsewhere) latestContent[path] ?: diskContent else diskContent

            if (!dirtyElsewhere) {
                lastSavedContentHashes[path] = diskContent.hashCode()
                lastSavedTimestamps[path] = file.lastModified()
            }

            updatePane(targetPane.id) { pane ->
                val next = if (existingTab != null) {
                    pane.copy(activeTabId = path, activeLanguage = language)
                } else {
                    pane.copy(
                        tabs = pane.tabs + CrestTabItem(id = path, title = file.name, isModified = dirtyElsewhere),
                        activeTabId = path,
                        activeLanguage = language
                    )
                }
                // Opening a file shows the editor in this pane again (see above).
                TerminalTabPlan.withEditorTabActivated(next)
            }

            withContext(Dispatchers.Main) {
                notePaneContent(path, content)
                MythicBridge.openFile(webView, path, content, language, (existingTab?.isModified ?: false) || dirtyElsewhere)
                noteSettingsBufferDelivered(webView, path, content)
                markPathLoaded(webView, path)
                markBufferPath(webView, path)
            }
        }
    }

    fun closeTab(tabId: String, webView: WebView?, paneId: Int = _activePaneId.value) {
        // The terminal tab is not a file tab: closing it removes the tab and
        // terminates only that instance's session (see closeTerminalTab). It
        // must not close/clear the editor buffer underneath, nor affect the
        // split-panel terminal or any other pane's terminal tab.
        if (TerminalTabPlan.isTerminalTabId(tabId)) {
            closeTerminalTab(paneId, tabId)
            return
        }
        val targetPane = _panes.value.firstOrNull { it.id == paneId } ?: return
        val newTabs = targetPane.tabs.filterNot { it.id == tabId }

        if (_panes.value.all { p -> p.id == paneId || p.tabs.none { it.id == tabId } }) {
            lastSavedContentHashes.remove(tabId)
            lastSavedTimestamps.remove(tabId)
            inFlightSaves.remove(tabId)
            latestContent.remove(tabId)
            syncedContentHashes.remove(tabId)
        }
        // Resolved through this pane's own surface: passing `null` here used to make
        // the bridge fall back to the *active* WebView, i.e. closing a tab in the
        // secondary pane wrote into the primary editor's buffer.
        val paneWebView = resolveWebView(webView, paneId)
        MythicBridge.closeFile(paneWebView, tabId)
        if (isSettingsPath(tabId)) {
            paneWebView?.let { settingsBufferSync.clearSurface(it) }
        }
        // closeFile deleted this surface's model for tabId and, when it was the
        // current file, left an empty buffer with no current file. Invalidate
        // the showing/loaded belief for this surface only, so reopening the
        // split remounts the file instead of syncing into an empty buffer
        // (the separate split-close button never calls closeFile, which is
        // why it kept working). Another pane's surface is not touched.
        forgetClosedBuffer(paneWebView, tabId)

        if (TerminalTabPlan.shouldCollapseSecondaryAfterFileClose(
                pane = targetPane,
                remainingFileTabs = newTabs.size,
                paneCount = _panes.value.size
            )
        ) {
            // Closing the secondary pane's last tab collapses the split — but
            // only when the pane is genuinely empty (no terminal instance
            // either; see TerminalTabPlan). The primary pane (id 0) stays
            // open even when empty so editor ids never shift.
            // Remove the closed tab from the closing pane *first*: closeSplitPane
            // merges the closing pane's remaining tabs into the primary, and
            // merging before this update resurrected the just-closed tab there.
            updatePane(paneId) {
                it.copy(tabs = newTabs, activeTabId = "", activeLanguage = "-")
            }
            closeSplitPane(paneId)
            return
        }

        if (targetPane.activeTabId == tabId) {
            if (newTabs.isNotEmpty()) {
                updatePane(paneId) {
                    it.copy(tabs = newTabs, activeTabId = newTabs.last().id)
                }
                openFile(File(newTabs.last().id), paneWebView, paneId)
            } else {
                // No files left: the pane's terminal tab (if any) becomes the
                // active display instead of an empty placeholder. Its session
                // is untouched — only display activation flips.
                updatePane(paneId) { TerminalTabPlan.paneAfterLastFileClosed(it) }
                // Only this pane's buffer is cleared; the other pane keeps its file.
                MythicBridge.clearEditor(paneWebView)
                forgetClearedBuffer(paneWebView)
            }
        } else {
            updatePane(paneId) { pane ->
                val next = pane.copy(tabs = newTabs)
                // Background close that empties the pane: same terminal
                // successor as the active-close path above.
                if (newTabs.isEmpty()) TerminalTabPlan.paneAfterLastFileClosed(next) else next
            }
        }
    }

    fun requestCloseTab(tabId: String, webView: WebView?, paneId: Int = _activePaneId.value) {
        // Terminal tab: never prompt to save, never touch the editor buffer.
        if (TerminalTabPlan.isTerminalTabId(tabId)) {
            closeTerminalTab(paneId, tabId)
            return
        }
        val pane = _panes.value.firstOrNull { it.id == paneId } ?: return
        val tab = pane.tabs.find { it.id == tabId } ?: return
        if (tab.isModified) {
            pendingClosePaneId = paneId
            _pendingCloseTab.value = tab
        } else {
            closeTab(tabId, webView, paneId)
        }
    }

    fun dismissCloseDialog() {
        _pendingCloseTab.value = null
    }

    fun discardAndCloseTab(webView: WebView?) {
        val tab = _pendingCloseTab.value ?: return
        val paneId = pendingClosePaneId
        _pendingCloseTab.value = null
        // `closeTab` resolves the pane's own surface; passing the active pane's
        // WebView would let a secondary-tab close touch the primary editor.
        closeTab(tab.id, null, paneId)
    }

    fun saveAndCloseTab(context: Context, webView: WebView?) {
        val tab = _pendingCloseTab.value ?: return
        val paneId = pendingClosePaneId
        val pane = _panes.value.firstOrNull { it.id == paneId }
        _pendingCloseTab.value = null
        // The dialog is opened by whichever pane asked to close, so the passed-in
        // surface belongs to the *active* pane, not necessarily to `paneId`. Reading
        // it saved the wrong pane's buffer and then mounted the closed tab into that
        // other pane. Only the owning pane may fall back to the passed-in surface;
        // for any other pane that surface holds a different file.
        val paneWebView = resolveWebView(null, paneId)
            ?: webView.takeIf { paneId == _activePaneId.value }
        if (!MythicBridge.isEditorReady(paneWebView)) {
            _toastMessage.value = "Editor is still loading, please retry"
            return
        }

        if (pane?.activeTabId == tab.id) {
            // The live buffer is the one on screen: read it directly.
            MythicBridge.getContent(paneWebView) { content ->
                persistAndCloseTab(tab.id, content, paneWebView, paneId)
            }
        } else {
            // Background tab: the WebView still shows another file, so reading it would
            // save the WRONG content. Its buffer was captured when we left the tab.
            val cached = latestContent[tab.id]
            if (cached != null) {
                persistAndCloseTab(tab.id, cached, paneWebView, paneId)
            } else {
                openFile(File(tab.id), paneWebView, paneId)
                MythicBridge.getContent(paneWebView) { content ->
                    persistAndCloseTab(tab.id, content, paneWebView, paneId)
                }
            }
        }
    }

    private fun persistAndCloseTab(path: String, content: String, webView: WebView?, paneId: Int) {
        // Same guard as saveContent: a stale empty answer must never be written
        // to disk (and the tab stays open). A modified tab emptied by the user
        // still passes, as does a genuinely empty file. The showing-path gate
        // is intentionally not applied here: the background-tab branch persists
        // the canonical copy while the surface legitimately shows another file.
        if (isStaleEmptyBuffer(path, content)) {
            _toastMessage.value = "Editor buffer not ready, save skipped"
            return
        }
        // settings.json: route through the Layer 4 merge transaction; the tab
        // closes only on a clean merge (conflict/failure keeps it open+dirty).
        val settingsSm = settingsManagerRef
        if (settingsSm != null && isSettingsPath(path)) {
            saveSettingsContent(settingsSm, path, content, paneId, webView) {
                closeTab(path, webView, paneId)
            }
            return
        }
        viewModelScope.launch {
            val targetFile = File(path)
            val writeResult = WorkspaceManager.writeFileContent(targetFile, content)
            withContext(Dispatchers.Main) {
                writeResult.onSuccess {
                    lastSavedContentHashes[path] = content.hashCode()
                    lastSavedTimestamps[path] = targetFile.lastModified()
                    notePaneContent(path, content)
                    closeTab(path, webView, paneId)
                }.onFailure { ex ->
                    _toastMessage.value = "Save failed: ${ex.localizedMessage}"
                }
            }
        }
    }

    fun markActiveTabModified(isModified: Boolean, paneId: Int = _activePaneId.value) {
        val pane = _panes.value.firstOrNull { it.id == paneId } ?: return
        val currentActive = pane.activeTabId
        if (currentActive.isEmpty()) return

        val activeTab = pane.tabs.find { it.id == currentActive } ?: return
        // Avoid a recomposition storm on every keystroke: skip only when every pane
        // that has this file open already agrees on the dirty flag.
        val alreadyConsistent = _panes.value.all { p ->
            p.tabs.filter { it.id == currentActive }.all { it.isModified == isModified }
        }
        if (alreadyConsistent) return

        // Dirty state belongs to the file, not to a single pane: the same document
        // may be open in both split panes, and saving clears it everywhere.
        updateAllPanes { p ->
            p.copy(
                tabs = p.tabs.map { tab ->
                    if (tab.id == currentActive) tab.copy(isModified = isModified) else tab
                }
            )
        }

        // Trigger auto-save if newly dirty and mode is afterDelay
        if (isModified) {
            scheduleAutoSaveAfterDelay()
        }
    }

    // =========================================================================
    // AUTO-SAVE ENGINE
    // Reads files.autoSave and files.autoSaveDelay from SettingsManager and
    // performs debounced saves after content changes, focus loss, or app switch.
    // =========================================================================

    private var autoSaveJob: Job? = null
    private var settingsManagerRef: SettingsManager? = null
    private var appContextRef: Context? = null

    // Layer 4: per-surface settings buffer sync bookkeeping (Main-confined
    // processing; the state class itself is internally locked).
    private val settingsBufferSync = SettingsBufferSyncState<WebView>()
    private var bufferSyncRegisteredFor: SettingsManager? = null
    private var bufferSyncInProgress = false
    private var bufferSyncRerunRequested = false
    private var bufferSyncRetryJob: Job? = null
    private var lastConflictToastSignature: String? = null
    internal var settingsBufferPusher: (WebView, String, String) -> Boolean = { wv, path, content ->
        if (com.crestide.editor.EditorSurfaceLifecycle.isDestroyed(wv)) {
            false
        } else {
            MythicBridge.syncExternalContent(wv, path, content)
            true
        }
    }

    /**
     * Must be called once from MainActivity after SettingsManager is available.
     */
    fun initAutoSave(settingsManager: SettingsManager) {
        settingsManagerRef = settingsManager
        if (bufferSyncRegisteredFor !== settingsManager) {
            bufferSyncRegisteredFor = settingsManager
            settingsManager.addUserModelChangeListener { _, _ ->
                viewModelScope.launch(Dispatchers.Main) { processSettingsBufferSync() }
            }
        }
    }

    private fun isSettingsPath(path: String): Boolean {
        val sm = settingsManagerRef ?: return false
        if (path == sm.settingsFilePath) return true
        return runCatching { File(path).canonicalPath == File(sm.settingsFilePath).canonicalPath }
            .getOrElse { false }
    }

    /** Per-surface dirty marking from pane content-change callbacks (settings path only). */
    fun noteSettingsBufferEdited(paneId: Int) {
        val path = _panes.value.firstOrNull { it.id == paneId }?.activeTabId.orEmpty()
        if (path.isEmpty() || !isSettingsPath(path)) return
        val surface = webViewForPane?.invoke(paneId) ?: return
        settingsBufferSync.markDirty(surface, true)
    }

    /** Records that [content] was just delivered to [surface]'s buffer for [path]. */
    fun noteSettingsBufferDelivered(surface: WebView?, path: String, content: String) {
        if (surface == null || !isSettingsPath(path)) return
        val sm = settingsManagerRef ?: return
        val parsed = sm.parseUserModelJson(content)
        if (parsed != null) {
            settingsBufferSync.recordDelivery(surface, parsed, sm.serializedHashOfModel(parsed))
        } else {
            settingsBufferSync.recordDelivery(surface, null, null)
        }
    }

    /** Reconciliation entry point for dirty-clear / save / open events (Main-confined). */
    fun reconcileSettingsBuffer() {
        viewModelScope.launch(Dispatchers.Main) { processSettingsBufferSync() }
    }

    private fun processSettingsBufferSync() {
        if (bufferSyncInProgress) {
            bufferSyncRerunRequested = true
            return
        }
        val sm = settingsManagerRef ?: return
        val path = sm.settingsFilePath
        bufferSyncInProgress = true
        try {
            var guard = 0
            do {
                bufferSyncRerunRequested = false
                val failed = settingsBufferSync.reconcileLoop(
                    snapshotProvider = {
                        val snap = sm.getUserModelSnapshot()
                        SettingsBufferSyncState.Input(snap.model, snap.revision, snap.serializedHash, snap.serialized)
                    },
                    surfacesProvider = {
                        _panes.value
                            .filter { pane -> pane.tabs.any { it.id == path } }
                            .mapNotNull { pane -> webViewForPane?.invoke(pane.id) }
                            .distinct()
                    },
                    // Per-surface dirty truth tracked from pane content-change
                    // callbacks; unknown surfaces stay conservative (dirty).
                    isSurfaceDirty = { surface ->
                        settingsBufferSync.stateFor(surface)?.bufferDirty ?: true
                    },
                    pusher = { surface, serialized -> settingsBufferPusher(surface, path, serialized) }
                )
                if (failed.isNotEmpty()) {
                    val snapHash = sm.getUserModelSnapshot().serializedHash
                    if (failed.any { !settingsBufferSync.retryExhausted(it, snapHash) }) {
                        bufferSyncRetryJob?.cancel()
                        bufferSyncRetryJob = viewModelScope.launch(Dispatchers.Main) {
                            delay(500)
                            bufferSyncRetryJob = null
                            processSettingsBufferSync()
                        }
                    }
                    break
                }
            } while (bufferSyncRerunRequested && guard++ < 10)
        } finally {
            bufferSyncInProgress = false
            if (bufferSyncRerunRequested) {
                bufferSyncRerunRequested = false
                viewModelScope.launch(Dispatchers.Main) { processSettingsBufferSync() }
            }
        }
    }

    /** Stash app context for background auto-save (called from loadWorkspace). */
    private fun storeAppContext(context: Context) {
        if (appContextRef == null) {
            appContextRef = context.applicationContext
        }
    }

    /**
     * Schedules a debounced auto-save for the active dirty tab if
     * files.autoSave == "afterDelay". Cancels any pending timer first
     * so only the latest keystroke burst triggers a write.
     */
    private fun scheduleAutoSaveAfterDelay() {
        val sm = settingsManagerRef ?: return
        val ctx = appContextRef ?: return
        val mode = sm.getOrDefault<String>(SettingsManager.KEY_FILES_AUTOSAVE, "off")
        if (mode != "afterDelay") return

        autoSaveJob?.cancel()
        autoSaveJob = viewModelScope.launch {
            val delayMs = sm.getOrDefault<Int>(SettingsManager.KEY_FILES_AUTOSAVE_DELAY, 1000).toLong()
            delay(delayMs)
            autoSaveActiveDirtyTab(ctx, MythicBridge.getActiveWebView())
        }
    }

    /**
     * Called from the host Activity when the editor WebView loses focus
     * (e.g. user taps terminal, drawer, or settings).
     */
    fun onEditorFocusLost() {
        val sm = settingsManagerRef ?: return
        val mode = sm.getOrDefault<String>(SettingsManager.KEY_FILES_AUTOSAVE, "off")
        if (mode == "onFocusChange" || mode == "afterDelay") {
            val ctx = appContextRef ?: return
            autoSaveActiveDirtyTab(ctx, MythicBridge.getActiveWebView())
        }
    }

    /**
     * Called from the host Activity when the app moves to background
     * (onPause / onStop lifecycle).
     */
    fun onWindowFocusLost() {
        val sm = settingsManagerRef ?: return
        val mode = sm.getOrDefault<String>(SettingsManager.KEY_FILES_AUTOSAVE, "off")
        if (mode == "onWindowChange" || mode == "onFocusChange" || mode == "afterDelay") {
            val ctx = appContextRef ?: return
            autoSaveActiveDirtyTab(ctx, MythicBridge.getActiveWebView())
        }
    }

    /**
     * Saves the active tab if it has unsaved changes.
     * Content is fetched live from the editor WebView.
     */
    fun autoSaveActiveDirtyTab(context: Context, webView: WebView?) {
        val activeId = _activeTabId.value
        if (activeId.isEmpty()) return
        val activeTab = _openTabs.value.find { it.id == activeId } ?: return
        if (!activeTab.isModified) return
        if (!MythicBridge.isEditorReady(webView)) return
        // Origin check on the surface actually being read: if it is not
        // displaying the active file (still booting, tab just switched/closed,
        // or a lagging cross-pane pointer), its buffer is not this file's
        // content and must never be auto-saved over it. Skipped silently —
        // the next edit/focus change retries.
        if (webView != null && !isBufferShowing(webView, activeId)) return

        MythicBridge.getContent(webView) { content ->
            saveContent(context, activeId, content)
        }
    }

    fun saveContent(context: Context, filePath: String, content: String, sourcePaneId: Int = _activePaneId.value) {
        // Reject reports whose origin cannot be the live buffer for this path:
        // a not-ready surface, one not currently displaying it (uninitialized,
        // just closed/cleared by a tab close, or showing another file), or a
        // stale empty answer. Writing any of those would truncate the file or
        // save another file's buffer over this one, and every later reopen
        // would show a blank pane. A ready surface showing a legitimately
        // empty (or user-emptied, modified) file still passes.
        val sourceSurface = webViewForPane?.invoke(sourcePaneId)
        if (isUntrustedBufferReport(filePath, content, sourceSurface)) {
            _toastMessage.value = "Editor buffer not ready, save skipped"
            return
        }
        val settingsSm = settingsManagerRef
        if (settingsSm != null && isSettingsPath(filePath)) {
            saveSettingsContent(settingsSm, filePath, content, sourcePaneId, sourceSurface)
            return
        }
        inFlightSaves.add(filePath)
        viewModelScope.launch {
            val targetFile = File(filePath)
            val writeResult = WorkspaceManager.writeFileContent(targetFile, content)

            writeResult.onSuccess {
                lastSavedContentHashes[filePath] = content.hashCode()
                lastSavedTimestamps[filePath] = targetFile.lastModified()
                inFlightSaves.remove(filePath)

                // Disk and memory are now identical: refresh the canonical copy and
                // push it to every other pane so no pane keeps stale text.
                notePaneContent(filePath, content)
                onContentSyncRequested?.invoke(filePath, content, sourcePaneId)

                updateAllPanes { pane ->
                    pane.copy(
                        tabs = pane.tabs.map { tab ->
                            if (tab.id == filePath) tab.copy(isModified = false, isOrphaned = false) else tab
                        }
                    )
                }

                onFileSavedListener?.invoke(filePath)
            }.onFailure { ex ->
                inFlightSaves.remove(filePath)
                _toastMessage.value = "Save failed: ${ex.localizedMessage}"
            }
        }
    }

    /**
     * Layer 4 settings.json save transaction: parse-first, disk adoption,
     * three-way merge through the canonical manager. The editor buffer is
     * never blindly overwritten — conflicts keep disk values in the manager
     * and buffer values in the editor, with the tab left dirty.
     */
    private fun saveSettingsContent(
        sm: SettingsManager,
        filePath: String,
        content: String,
        sourcePaneId: Int,
        sourceSurface: WebView?,
        onCleanSuccess: (() -> Unit)? = null
    ) {
        inFlightSaves.add(filePath)
        viewModelScope.launch {
            val surface = sourceSurface ?: webViewForPane?.invoke(sourcePaneId)
            val baseState = surface?.let { settingsBufferSync.baseStateFor(it) }
                ?: SettingsBaseState.Missing
            val outcome = withContext(Dispatchers.IO) { sm.applyBufferMerge(baseState, content) }
            inFlightSaves.remove(filePath)
            when (outcome) {
                is SettingsManager.BufferMergeOutcome.Success -> {
                    val mergedText = sm.getUserModelSnapshot().serialized
                    lastSavedContentHashes[filePath] = mergedText.hashCode()
                    lastSavedTimestamps[filePath] = File(filePath).lastModified()
                    notePaneContent(filePath, mergedText)
                    if (outcome.conflicts.isEmpty()) {
                        surface?.let {
                            settingsBufferSync.recordDelivery(it, outcome.mergedModel, outcome.serializedHash)
                        }
                        if (surface != null && mergedText != content) {
                            settingsBufferPusher(surface, filePath, mergedText)
                        }
                        lastConflictToastSignature = null
                    } else {
                        surface?.let {
                            settingsBufferSync.advanceBase(it, outcome.nextBase)
                            settingsBufferSync.setPending(it, true)
                            settingsBufferSync.markDirty(it, true)
                        }
                        val sig = (outcome.conflicts + outcome.invalidKeys).joinToString(",")
                        if (sig != lastConflictToastSignature) {
                            lastConflictToastSignature = sig
                            _toastMessage.value =
                                "settings.json conflicts — disk values kept for: ${outcome.conflicts.take(5).joinToString(", ")}"
                        }
                    }
                    if (outcome.invalidKeys.isNotEmpty() && outcome.conflicts.isEmpty()) {
                        _toastMessage.value =
                            "Invalid settings values kept current settings: ${outcome.invalidKeys.take(5).joinToString(", ")}"
                    }
                    // Sync clean panes to the merged state, then recompute dirty per surface.
                    processSettingsBufferSync()
                    updateAllPanes { pane ->
                        pane.copy(
                            tabs = pane.tabs.map { tab ->
                                if (tab.id != filePath) {
                                    tab
                                } else {
                                    val paneSurface = webViewForPane?.invoke(pane.id)
                                    val st = paneSurface?.let { settingsBufferSync.stateFor(it) }
                                    val synced = st != null &&
                                        st.lastDeliveredHash == outcome.serializedHash &&
                                        !st.pending && !st.bufferDirty
                                    tab.copy(isModified = !synced, isOrphaned = false)
                                }
                            }
                        )
                    }
                    onFileSavedListener?.invoke(filePath)
                    if (outcome.conflicts.isEmpty()) {
                        onCleanSuccess?.invoke()
                    }
                }
                is SettingsManager.BufferMergeOutcome.ParseFailure -> {
                    val sig = "parse:${content.hashCode()}"
                    if (sig != lastConflictToastSignature) {
                        lastConflictToastSignature = sig
                        _toastMessage.value =
                            "settings.json invalid JSON: ${outcome.error.message ?: "syntax error"}"
                    }
                }
                SettingsManager.BufferMergeOutcome.DiskInvalid ->
                    _toastMessage.value = "settings.json on disk is invalid; fix it or reopen"
                SettingsManager.BufferMergeOutcome.UntrustedBase ->
                    _toastMessage.value = "Reopen settings.json to resume safe saving"
                is SettingsManager.BufferMergeOutcome.PersistFailed ->
                    _toastMessage.value = if (outcome.diskChangedExhausted) {
                        "settings.json kept changing on disk; save aborted, buffer kept"
                    } else {
                        "Save failed: settings could not be written"
                    }
            }
        }
    }

    fun requestSave(context: Context, webView: WebView?) {
        val currentActive = _activeTabId.value
        if (currentActive.isEmpty()) return
        if (!MythicBridge.isEditorReady(webView)) {
            _toastMessage.value = "Editor is still loading, please retry"
            return
        }
        // The surface being read must actually display the active file;
        // otherwise this would save another pane's (or a just-closed tab's
        // empty) buffer over it.
        if (webView != null && !isBufferShowing(webView, currentActive)) {
            _toastMessage.value = "Editor buffer not ready, save skipped"
            return
        }

        MythicBridge.getContent(webView) { content ->
            saveContent(context, currentActive, content)
        }
    }

    fun setShowTerminal(show: Boolean) {
        // Panel visibility only. The split panel and the per-pane terminal
        // tabs are independent instances with separate sessions: showing or
        // hiding the panel must never convert, replace, deactivate or
        // attach to a terminal tab (and vice versa).
        _showTerminal.value = show
    }

    /** Monotonic counter for terminal-tab instance ids (session-registry keys). Runtime-only, never persisted. */
    private var terminalTabInstanceCounter = 0

    private fun nextTerminalTabInstanceId(): String =
        "${TerminalTabPlan.TERMINAL_TAB_ID_PREFIX}${++terminalTabInstanceCounter}"

    /**
     * Creates a NEW independent terminal tab in [paneId] alongside its
     * file tabs and returns the new tab's instance id.
     *
     * Every call mints a NEW instance id, so the tab's `TerminalScreen`
     * composes a fresh view binding and `TerminalSessionManager` creates
     * a NEW session for it — existing terminal tabs in this pane keep
     * running untouched, and the split panel's terminal is left exactly
     * as it was (still visible if it was visible, still attached to its
     * own session).
     */
    fun openTerminalInTab(paneId: Int = _activePaneId.value): String? {
        if (_panes.value.none { it.id == paneId }) return null
        val newInstanceId = nextTerminalTabInstanceId()
        updatePane(paneId) { TerminalTabPlan.withTerminalTabCreated(it, newInstanceId) }
        setActivePane(paneId)
        return newInstanceId
    }

    /**
     * Makes the terminal instance [instanceId] of [paneId] the active
     * display of that pane and returns its instance id. A null or unknown
     * id is a no-op returning null (activation never invents an instance;
     * [openTerminalInTab] creates one). Other panes' terminal tabs and
     * the split panel are unaffected.
     */
    fun activateTerminalTab(paneId: Int, instanceId: String? = null): String? {
        val pane = _panes.value.firstOrNull { it.id == paneId } ?: return null
        val targetId = instanceId ?: return null
        if (targetId !in pane.terminalTabInstanceIds) return null
        updatePane(paneId) { TerminalTabPlan.withTerminalTabActivated(it, targetId) }
        setActivePane(paneId)
        return targetId
    }

    /**
     * Removes the terminal instance [instanceId] from [paneId] and
     * terminates exactly that instance's session. When the closed
     * instance was the pane's active display, its last remaining instance
     * becomes active (or the editor resumes when none remain); when a
     * secondary pane is left genuinely empty it collapses. Returns the
     * closed instance id, or null when the pane does not host that
     * instance. No other terminal (panel, another instance in this pane,
     * or another pane's tab) is affected.
     */
    fun closeTerminalTab(paneId: Int, instanceId: String? = null): String? {
        val pane = _panes.value.firstOrNull { it.id == paneId } ?: return null
        val closedInstanceId = instanceId ?: return null
        if (closedInstanceId !in pane.terminalTabInstanceIds) return null
        updatePane(paneId) { TerminalTabPlan.withTerminalTabClosed(it, closedInstanceId) }
        // Terminate only this instance's session. The split-panel terminal
        // and the pane's other terminal tabs own different instance ids
        // in the manager and are untouched. Idempotent for unknown ids.
        TerminalSessionManager.terminateSession(closedInstanceId)
        // A secondary pane left with neither files nor a terminal is
        // genuinely empty and collapses, exactly like closing its last file
        // tab always did. (Explicit closeSplitPane is unaffected.)
        val updatedPane = _panes.value.firstOrNull { it.id == paneId }
        if (updatedPane != null &&
            TerminalTabPlan.isGenuinelyEmptySecondary(updatedPane, _panes.value.size)
        ) {
            closeSplitPane(paneId)
        }
        return closedInstanceId
    }

    fun setShowSettings(show: Boolean) {
        _showSettings.value = show
    }

    fun setShowExtensions(show: Boolean) {
        _showExtensions.value = show
    }

    fun createNewItemDirect(parentDir: File?, name: String, isFolder: Boolean, webView: WebView?, context: Context) {
        viewModelScope.launch {
            val targetDir = parentDir ?: WorkspaceManager.getWorkspaceDir(context)
            val trimmed = name.trim()
            val err = WorkspaceManager.validateName(targetDir, trimmed)
            if (err != null) {
                _toastMessage.value = err
                return@launch
            }

            val result = if (isFolder) {
                WorkspaceManager.createNewFolder(targetDir, trimmed)
            } else {
                WorkspaceManager.createNewFile(targetDir, trimmed)
            }

            result.onSuccess { createdFile ->
                if (!createdFile.isDirectory) {
                    val rootDir = WorkspaceManager.getWorkspaceDir(context)
                    projectFileIndex.addFile(createdFile, rootDir)
                }
                refreshWorkspace(context)
                if (!createdFile.isDirectory) {
                    openFile(createdFile, webView)
                }
            }.onFailure { ex ->
                _toastMessage.value = ex.message ?: "Creation failed."
            }
        }
    }

    fun openDeleteDialog(item: FileTreeItem) {
        _deleteTargetItem.value = item
        _showDeleteDialog.value = true
    }

    fun closeDeleteDialog() {
        _showDeleteDialog.value = false
        _deleteTargetItem.value = null
    }

    fun confirmDelete(context: Context, webView: WebView?) {
        val target = _deleteTargetItem.value ?: return
        closeDeleteDialog()
        deleteItem(context, target.path, webView)
    }

    fun deleteItem(context: Context, path: String, webView: WebView?) {
        viewModelScope.launch {
            val file = File(path)
            val isDir = file.isDirectory
            val success = if (isDir) file.deleteRecursively() else file.delete()
            if (success) {
                projectFileIndex.removeFile(file)
                val matchingTab = _openTabs.value.find { it.id == path }
                if (matchingTab != null) {
                    closeTab(path, webView)
                } else if (isDir) {
                    val prefix = path + File.separator
                    val childTabs = _openTabs.value.filter { it.id.startsWith(prefix) }
                    for (tab in childTabs) {
                        closeTab(tab.id, webView)
                    }
                }
                val clip = _fileClipboard.value
                if (clip != null && (clip.path == path || (isDir && clip.path.startsWith(path + File.separator)))) {
                    _fileClipboard.value = null
                }
                refreshWorkspace(context)
                _toastMessage.value = "${file.name} deleted"
            } else {
                _toastMessage.value = "Failed to delete ${file.name}"
            }
        }
    }

    fun cutItem(item: FileTreeItem) {
        _fileClipboard.value = FileClipboardItem(
            path = item.path,
            name = item.name,
            isDirectory = item.isDirectory,
            isCut = true
        )
        _toastMessage.value = "Cut ${item.name}"
    }

    fun copyItem(item: FileTreeItem) {
        _fileClipboard.value = FileClipboardItem(
            path = item.path,
            name = item.name,
            isDirectory = item.isDirectory,
            isCut = false
        )
        _toastMessage.value = "Copied ${item.name}"
    }

    fun pasteItem(targetDir: File?, webView: WebView?, context: Context) {
        val clipboard = _fileClipboard.value ?: return
        val sourceFile = File(clipboard.path)
        val destinationDir = targetDir ?: WorkspaceManager.getWorkspaceDir(context)

        viewModelScope.launch {
            val result = WorkspaceManager.copyOrMoveItem(
                source = sourceFile,
                targetDir = destinationDir,
                isMove = clipboard.isCut
            )
            result.onSuccess { destFile ->
                val wasSameLocation = runCatching {
                    sourceFile.canonicalPath == destFile.canonicalPath
                }.getOrElse { sourceFile.absolutePath == destFile.absolutePath }

                if (clipboard.isCut) {
                    _fileClipboard.value = null
                    if (!wasSameLocation) {
                        applyItemRenamed(sourceFile, destFile, webView)
                        refreshWorkspace(context)
                        _toastMessage.value = "Moved ${destFile.name}"
                    }
                } else {
                    refreshWorkspace(context)
                    _toastMessage.value = "Pasted ${destFile.name}"
                }
            }.onFailure { ex ->
                _toastMessage.value = ex.message ?: "Paste failed."
            }
        }
    }

    fun renameItemDirect(target: FileTreeItem, newName: String, webView: WebView?, context: Context) {
        val trimmed = newName.trim()
        val oldFile = File(target.path)
        val parent = oldFile.parentFile ?: return

        if (trimmed == target.name) return

        val err = WorkspaceManager.validateName(parent, trimmed)
        if (err != null) {
            _toastMessage.value = err
            return
        }

        viewModelScope.launch {
            val result = WorkspaceManager.renameFile(oldFile, trimmed)
            result.onSuccess { newFile ->
                if (!newFile.isDirectory) {
                    val rootDir = WorkspaceManager.getWorkspaceDir(context)
                    projectFileIndex.renameFile(oldFile, newFile, rootDir)
                }
                applyItemRenamed(oldFile, newFile, webView)
                val clip = _fileClipboard.value
                if (clip != null) {
                    val oldPrefix = oldFile.absolutePath + File.separator
                    if (clip.path == oldFile.absolutePath) {
                        _fileClipboard.value = clip.copy(path = newFile.absolutePath, name = newFile.name)
                    } else if (oldFile.isDirectory && clip.path.startsWith(oldPrefix)) {
                        _fileClipboard.value = clip.copy(
                            path = newFile.absolutePath + File.separator + clip.path.removePrefix(oldPrefix)
                        )
                    }
                }
                refreshWorkspace(context)
            }.onFailure { ex ->
                _toastMessage.value = ex.message ?: "Rename failed."
            }
        }
    }

    /**
     * Synchronizes tabs, caches, and Monaco models when a file or directory is renamed.
     */
    private fun applyItemRenamed(oldFile: File, newFile: File, webView: WebView?) {
        val oldPath = oldFile.absolutePath
        val newPath = newFile.absolutePath
        val newLanguage = WorkspaceManager.detectLanguage(newFile.name)

        // Update caches if tracked
        if (lastSavedContentHashes.containsKey(oldPath)) {
            val hash = lastSavedContentHashes.remove(oldPath)
            if (hash != null) lastSavedContentHashes[newPath] = hash
        }
        if (lastSavedTimestamps.containsKey(oldPath)) {
            lastSavedTimestamps.remove(oldPath)
            lastSavedTimestamps[newPath] = newFile.lastModified()
        }

        if (oldFile.isDirectory) {
            val oldPrefix = oldFile.absolutePath + File.separator
            val newPrefix = newFile.absolutePath + File.separator
            updateAllPanes { pane ->
                pane.copy(
                    tabs = pane.tabs.map { tab ->
                        if (tab.id.startsWith(oldPrefix)) {
                            val rel = tab.id.removePrefix(oldPrefix)
                            val newChildPath = newPrefix + rel
                            val childLang = WorkspaceManager.detectLanguage(tab.title)
                            MythicBridge.renameModel(webView, tab.id, newChildPath, childLang)
                            noteRenamedBuffer(webView, tab.id, newChildPath)
                            tab.copy(id = newChildPath)
                        } else {
                            tab
                        }
                    },
                    activeTabId = if (pane.activeTabId.startsWith(oldPrefix)) {
                        newPrefix + pane.activeTabId.removePrefix(oldPrefix)
                    } else {
                        pane.activeTabId
                    }
                )
            }
        } else {
            updateAllPanes { pane ->
                pane.copy(
                    tabs = pane.tabs.map { tab ->
                        if (tab.id == oldPath) {
                            tab.copy(id = newPath, title = newFile.name, isOrphaned = false)
                        } else {
                            tab
                        }
                    },
                    activeTabId = if (pane.activeTabId == oldPath) newPath else pane.activeTabId,
                    activeLanguage = if (pane.activeTabId == oldPath) newLanguage else pane.activeLanguage
                )
            }

            // Update Monaco Editor Model URI & Content
            MythicBridge.renameModel(webView, oldPath, newPath, newLanguage)
            noteRenamedBuffer(webView, oldPath, newPath)
        }
    }
}
