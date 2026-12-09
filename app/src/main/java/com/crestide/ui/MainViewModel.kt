package com.crestide.ui

import android.content.Context
import android.webkit.WebView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.crestide.core.filesystem.GitignoreMatcher
import com.crestide.editor.MythicBridge
import com.crestide.ui.components.CrestTabItem
import com.crestide.ui.components.FileClipboardItem
import com.crestide.ui.components.FileTreeItem
import com.crestide.workspace.ProjectFileIndex
import com.crestide.workspace.WorkspaceManager
import com.crestide.workspace.WorkspaceFileWatcher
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
    val activeLanguage: String = "-"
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
        val activeTab = sourcePane.tabs.find { it.id == sourcePane.activeTabId }
        val newPane = if (activeTab != null) {
            EditorPaneState(
                id = 1,
                tabs = listOf(activeTab.copy(isModified = false)),
                activeTabId = activeTab.id,
                activeLanguage = sourcePane.activeLanguage
            )
        } else {
            EditorPaneState(id = 1)
        }
        _panes.value = current + newPane
        _activePaneId.value = 1
        syncLegacyFlowsFromActivePane()
    }

    fun closeSplitPane(paneId: Int) {
        val current = _panes.value
        if (current.size <= 1) return
        val remaining = current.filterNot { it.id == paneId }
        _panes.value = remaining
        if (_activePaneId.value == paneId || remaining.none { it.id == _activePaneId.value }) {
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
        viewModelScope.launch(Dispatchers.IO) {
            val workspaceDir = WorkspaceManager.getWorkspaceDir(context)
            val settingsManager = com.crestide.core.settings.SettingsManager(context)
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

            // 2. Open first valid code file immediately (skips large files and binaries)
            if (_openTabs.value.isEmpty()) {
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
        val matchingTab = _openTabs.value.find { it.id == path } ?: return

        // 1. Origin tracking: Ignore if this file is actively being saved by Crest Editor
        if (inFlightSaves.contains(path)) return

        // 2. Dirty check: NEVER overwrite unsaved / dirty editor models
        if (matchingTab.isModified) {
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

            // 5. Update cache & synchronize with Monaco editor model
            lastSavedContentHashes[path] = diskContentHash
            lastSavedTimestamps[path] = file.lastModified()

            val webView = MythicBridge.getActiveWebView()
            MythicBridge.syncExternalContent(webView, path, diskContent)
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
            val settingsManager = com.crestide.core.settings.SettingsManager(context)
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
        }
    }

    private var pendingClosePaneId: Int = 0

    fun openFile(file: File, webView: WebView?, paneId: Int = _activePaneId.value) {
        if (file.isDirectory) return

        viewModelScope.launch(Dispatchers.IO) {
            val path = file.absolutePath
            val language = WorkspaceManager.detectLanguage(file.name)
            val targetPane = _panes.value.firstOrNull { it.id == paneId } ?: _panes.value.first()
            val currentTabs = targetPane.tabs
            val existingTab = currentTabs.find { it.id == path }

            // Read content on background thread (safely handles large/binary files)
            val readResult = WorkspaceManager.readFileContent(file)
            if (readResult.isFailure) {
                val errorMsg = readResult.exceptionOrNull()?.message ?: "Could not open ${file.name}"
                _toastMessage.value = errorMsg
                return@launch
            }
            val content = readResult.getOrDefault("")

            lastSavedContentHashes[path] = content.hashCode()
            lastSavedTimestamps[path] = file.lastModified()

            if (existingTab != null) {
                // Tab is ALREADY OPEN in this pane: switch active focus and ensure model has content if not loaded yet
                updatePane(targetPane.id) { pane ->
                    pane.copy(activeTabId = path, activeLanguage = language)
                }
                withContext(Dispatchers.Main) {
                    MythicBridge.openFile(webView, path, content, language, existingTab.isModified)
                }
                return@launch
            }

            updatePane(targetPane.id) { pane ->
                pane.copy(
                    tabs = pane.tabs + CrestTabItem(id = path, title = file.name, isModified = false),
                    activeTabId = path,
                    activeLanguage = language
                )
            }

            withContext(Dispatchers.Main) {
                MythicBridge.openFile(webView, path, content, language, false)
            }
        }
    }

    fun closeTab(tabId: String, webView: WebView?, paneId: Int = _activePaneId.value) {
        val targetPane = _panes.value.firstOrNull { it.id == paneId } ?: return
        val newTabs = targetPane.tabs.filterNot { it.id == tabId }

        if (_panes.value.all { p -> p.id == paneId || p.tabs.none { it.id == tabId } }) {
            lastSavedContentHashes.remove(tabId)
            lastSavedTimestamps.remove(tabId)
            inFlightSaves.remove(tabId)
        }
        MythicBridge.closeFile(webView, tabId)

        if (newTabs.isEmpty() && _panes.value.size > 1) {
            closeSplitPane(paneId)
            return
        }

        if (targetPane.activeTabId == tabId) {
            if (newTabs.isNotEmpty()) {
                updatePane(paneId) { it.copy(tabs = newTabs) }
                openFile(File(newTabs.last().id), webView, paneId)
            } else {
                updatePane(paneId) {
                    it.copy(tabs = emptyList(), activeTabId = "", activeLanguage = "-")
                }
                MythicBridge.clearEditor(webView)
            }
        } else {
            updatePane(paneId) { it.copy(tabs = newTabs) }
        }
    }

    fun requestCloseTab(tabId: String, webView: WebView?, paneId: Int = _activePaneId.value) {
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
        closeTab(tab.id, webView, paneId)
    }

    fun saveAndCloseTab(context: Context, webView: WebView?) {
        val tab = _pendingCloseTab.value ?: return
        val paneId = pendingClosePaneId
        val pane = _panes.value.firstOrNull { it.id == paneId }
        _pendingCloseTab.value = null
        if (pane?.activeTabId == tab.id) {
            MythicBridge.getContent(webView) { content ->
                viewModelScope.launch {
                    val targetFile = File(tab.id)
                    val writeResult = WorkspaceManager.writeFileContent(targetFile, content)
                    withContext(Dispatchers.Main) {
                        writeResult.onSuccess {
                            lastSavedContentHashes[tab.id] = content.hashCode()
                            lastSavedTimestamps[tab.id] = targetFile.lastModified()
                            closeTab(tab.id, webView, paneId)
                        }.onFailure { ex ->
                            _toastMessage.value = "Save failed: ${ex.localizedMessage}"
                        }
                    }
                }
            }
        } else {
            openFile(File(tab.id), webView, paneId)
            MythicBridge.getContent(webView) { content ->
                viewModelScope.launch {
                    val targetFile = File(tab.id)
                    val writeResult = WorkspaceManager.writeFileContent(targetFile, content)
                    withContext(Dispatchers.Main) {
                        writeResult.onSuccess {
                            lastSavedContentHashes[tab.id] = content.hashCode()
                            lastSavedTimestamps[tab.id] = targetFile.lastModified()
                            closeTab(tab.id, webView, paneId)
                        }.onFailure { ex ->
                            _toastMessage.value = "Save failed: ${ex.localizedMessage}"
                        }
                    }
                }
            }
        }
    }

    fun markActiveTabModified(isModified: Boolean, paneId: Int = _activePaneId.value) {
        val pane = _panes.value.firstOrNull { it.id == paneId } ?: return
        val currentActive = pane.activeTabId
        if (currentActive.isEmpty()) return

        val activeTab = pane.tabs.find { it.id == currentActive } ?: return
        if (activeTab.isModified == isModified) return // ALREADY MATCHES: Avoid recomposition storm on every keystroke!

        updatePane(paneId) { p ->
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

    /**
     * Must be called once from MainActivity after SettingsManager is available.
     */
    fun initAutoSave(settingsManager: SettingsManager) {
        settingsManagerRef = settingsManager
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

        MythicBridge.getContent(webView) { content ->
            saveContent(context, activeId, content)
        }
    }

    fun saveContent(context: Context, filePath: String, content: String) {
        inFlightSaves.add(filePath)
        viewModelScope.launch {
            val targetFile = File(filePath)
            val writeResult = WorkspaceManager.writeFileContent(targetFile, content)

            writeResult.onSuccess {
                lastSavedContentHashes[filePath] = content.hashCode()
                lastSavedTimestamps[filePath] = targetFile.lastModified()
                inFlightSaves.remove(filePath)

                updateAllPanes { pane ->
                    pane.copy(
                        tabs = pane.tabs.map { tab ->
                            if (tab.id == filePath) tab.copy(isModified = false, isOrphaned = false) else tab
                        }
                    )
                }

                // Sync live SettingsManager state if settings.json was saved in Mythic Editor
                val sm = settingsManagerRef
                if (sm != null) {
                    val isSettingsFile = runCatching {
                        targetFile.canonicalPath == sm.getSettingsFile().canonicalPath
                    }.getOrElse { filePath == sm.getSettingsFile().absolutePath }
                    if (isSettingsFile) {
                        val applyResult = sm.setRawJson(content, persistFormatted = false)
                        if (applyResult.isFailure) {
                            _toastMessage.value = "settings.json saved, but invalid JSON: ${applyResult.exceptionOrNull()?.message ?: "syntax error"}"
                        }
                    }
                }

                onFileSavedListener?.invoke(filePath)
            }.onFailure { ex ->
                inFlightSaves.remove(filePath)
                _toastMessage.value = "Save failed: ${ex.localizedMessage}"
            }
        }
    }

    fun requestSave(context: Context, webView: WebView?) {
        val currentActive = _activeTabId.value
        if (currentActive.isEmpty()) return

        MythicBridge.getContent(webView) { content ->
            saveContent(context, currentActive, content)
        }
    }

    fun setShowTerminal(show: Boolean) {
        _showTerminal.value = show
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
        }
    }
}
