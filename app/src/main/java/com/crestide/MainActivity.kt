package com.crestide

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material3.*
import com.crestide.icons.CrestIcons
import androidx.compose.runtime.*
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.crestide.core.commands.CommandItem
import com.crestide.core.commands.CommandRegistry
import com.crestide.core.commands.EditorCommandProvider
import com.crestide.core.extensions.ExtensionSystemManager
import com.crestide.core.permission.StoragePermissionHelper
import com.crestide.core.platform.KeyboardHelper
import com.crestide.core.settings.SettingsManager
import com.crestide.editor.CrestEditorScreen
import com.crestide.editor.MythicBridge
import com.crestide.runtime.RootfsManager
import com.crestide.runtime.TerminalSessionManager
import com.crestide.ui.EditorPaneState
import com.crestide.ui.MainViewModel
import com.crestide.ui.TerminalScreen
import com.crestide.ui.ExtensionsScreen
import com.crestide.ui.SettingsScreen
import com.crestide.ui.components.*
import com.crestide.ui.components.StoragePermissionDialog
import com.crestide.ui.components.ColorThemePickerDialog
import com.crestide.ui.components.CommandPalette
import com.crestide.ui.components.QuickPickNavBridge
import com.crestide.ui.theme.*
import com.crestide.workspace.WorkspaceManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

enum class ActiveFocus { NONE, MONACO, TERMINAL }

class MainActivity : ComponentActivity() {

    private lateinit var rootfsManager: RootfsManager
    private lateinit var settingsManager: SettingsManager
    private var webView: WebView? = null
    private val paneWebViews = mutableMapOf<Int, WebView?>()
    private var onToggleCommandPalette: ((initialQuery: String) -> Unit)? = null

    // Last known split state, read by teardown code that runs after composition.
    @Volatile
    private var latestPaneCount: Int = 1

    /**
     * Native canvas colour for every editor surface. Kept current from the active
     * theme so the very first frame of a freshly created WebView (before the HTML
     * paints) is the theme background instead of the platform's black default.
     */
    @Volatile
    private var editorBackgroundColor: Int = 0xFF1E1E1E.toInt()

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            if (QuickPickNavBridge.dispatch(event.keyCode)) {
                return true
            }
            if (event.keyCode == android.view.KeyEvent.KEYCODE_F1 ||
                (event.isCtrlPressed && event.isShiftPressed && event.keyCode == android.view.KeyEvent.KEYCODE_P)
            ) {
                onToggleCommandPalette?.invoke(">")
                return true
            }
            if (event.isCtrlPressed && !event.isShiftPressed && event.keyCode == android.view.KeyEvent.KEYCODE_P) {
                onToggleCommandPalette?.invoke("")
                return true
            }
            if (event.isCtrlPressed && event.keyCode == android.view.KeyEvent.KEYCODE_G) {
                onToggleCommandPalette?.invoke(":")
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Editor surfaces destroy themselves when they leave composition; anything
        // still registered here is torn down through the same guarded path so no
        // WebView is ever destroyed twice.
        paneWebViews.values.filterNotNull().distinct().forEach { wv ->
            com.crestide.editor.EditorSurfaceLifecycle.destroy(wv)
        }
        paneWebViews.clear()
        webView = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        rootfsManager = RootfsManager(this)
        settingsManager = SettingsManager(applicationContext)

        // Pre-warm workspace loading immediately on app launch so file tree is ready before Compose renders
        val initialViewModel = androidx.lifecycle.ViewModelProvider(this)[MainViewModel::class.java]
        initialViewModel.loadWorkspace(applicationContext)
        initialViewModel.initAutoSave(settingsManager)

        setContent {
            val context = LocalContext.current
            val viewModel: MainViewModel = viewModel()
            val commandRegistry = remember { CommandRegistry() }
            val extensionSystem = remember {
                ExtensionSystemManager(
                    context = context.applicationContext,
                    commandRegistry = commandRegistry,
                    onShowMessage = { msg -> viewModel.showToastMessage(msg) }
                ).also { it.initialize() }
            }
            val settingsMap by settingsManager.settingsState.collectAsState()
            val availableThemes by extensionSystem.themeRegistry.themes.collectAsState()
            val committedThemeId = (settingsMap[SettingsManager.KEY_EDITOR_THEME] as? String) ?: "vs-dark"

            // Live theme preview (VS Code parity): while the Color Theme QuickPick is
            // open, the highlighted theme is applied immediately without being written
            // to settings. Dismissing without committing rolls back to the committed one.
            var themePreview by remember { mutableStateOf<ThemePreview?>(null) }
            val activeThemeId = themePreview?.previewedThemeId ?: committedThemeId
            val activeTheme = remember(activeThemeId, availableThemes) {
                extensionSystem.themeRegistry.resolve(activeThemeId)
            }
            // Read from newly created panes' bridge callbacks, which are captured once,
            // so they must see the *current* theme (including a live preview).
            val currentThemeIdState = rememberUpdatedState(activeThemeId)

            // Always paint new editor surfaces in the active theme's background.
            SideEffect {
                editorBackgroundColor = androidx.compose.ui.graphics.toArgb(activeTheme.colors.background)
            }

            val panes by viewModel.panes.collectAsState()

            // Only re-push theme tokens when the theme itself changes. Newly created
            // panes receive them from their bridge's onEditorReady callback, so keying
            // this on `panes` only added bridge traffic on every tab/split change.
            LaunchedEffect(activeTheme) {
                // Live preview changes the theme on every arrow key and each push costs
                // a JS eval per pane, so settle briefly first. A new preview cancels
                // this effect, which keeps the WebView tone in step with the Compose UI.
                kotlinx.coroutines.delay(40)
                val cssVars = activeTheme.mythicCssVarsJson()
                paneWebViews.values.filterNotNull().forEach { wv ->
                    MythicBridge.applyThemeCssVars(wv, cssVars)
                }
            }

            CrestTheme(colors = activeTheme.colors) {
                val colors = LocalCrestColors.current
                val focusManager = LocalFocusManager.current
                val keyboardController = LocalSoftwareKeyboardController.current
                val localView = LocalView.current
                val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
                val scope = rememberCoroutineScope()

                // --- Split-pane content sync ---------------------------------
                // Each pane owns its own WebView and therefore its own editor
                // buffer. Keep one canonical copy per file so the panes can never
                // silently diverge (which used to make the last save win).
                // Bridge change-events arrive on a WebView thread, so this map must
                // be safe for concurrent access from the UI and JavaBridge threads.
                val contentSyncJobs = remember { java.util.concurrent.ConcurrentHashMap<String, Job>() }

                val broadcastPaneContent: (Int, String, String) -> Unit = { paneId, path, content ->
                    if (path.isNotEmpty() && !viewModel.isSyncEcho(path, content)) {
                        viewModel.notePaneContent(path, content)
                        viewModel.onContentSyncRequested?.invoke(path, content, paneId)
                    }
                }

                // Debounced: push the live buffer to the other panes after typing stops.
                val schedulePaneContentSync: (Int) -> Unit = { paneId ->
                    val path = viewModel.panes.value.firstOrNull { it.id == paneId }?.activeTabId.orEmpty()
                    if (path.isNotEmpty()) {
                        contentSyncJobs[path]?.cancel()
                        contentSyncJobs[path] = scope.launch {
                            delay(150)
                            // The pane may have switched tabs meanwhile: the WebView
                            // would then return content for a different file.
                            val currentPath = viewModel.panes.value.firstOrNull { it.id == paneId }?.activeTabId.orEmpty()
                            if (currentPath != path) return@launch
                            val wv = paneWebViews[paneId] ?: return@launch
                            // A WebView that is still booting reports empty content,
                            // which must never be broadcast over a real buffer.
                            if (!MythicBridge.isEditorReady(wv)) return@launch
                            MythicBridge.getContent(wv) { content ->
                                broadcastPaneContent(paneId, path, content)
                            }
                        }
                    }
                }

                // Captures the live buffer before a pane is split or torn down.
                val flushPaneContent: (Int, () -> Unit) -> Unit = { paneId, action ->
                    val path = viewModel.panes.value.firstOrNull { it.id == paneId }?.activeTabId.orEmpty()
                    val wv = paneWebViews[paneId]
                    if (path.isEmpty() || wv == null || !MythicBridge.isEditorReady(wv)) {
                        action()
                    } else {
                        contentSyncJobs.remove(path)?.cancel()
                        var resumed = false
                        MythicBridge.getContent(wv) { content ->
                            if (!resumed) {
                                resumed = true
                                if (viewModel.panes.value.firstOrNull { it.id == paneId }?.activeTabId == path) {
                                    broadcastPaneContent(paneId, path, content)
                                }
                                action()
                            }
                        }
                        // Safety net: never leave the UI stuck if the WebView does not answer.
                        scope.launch {
                            delay(500)
                            if (!resumed) {
                                resumed = true
                                action()
                            }
                        }
                    }
                }

                DisposableEffect(viewModel) {
                    viewModel.onContentSyncRequested = { path, content, sourcePaneId ->
                        viewModel.panes.value.forEach { paneState ->
                            if (paneState.id != sourcePaneId && paneState.tabs.any { it.id == path }) {
                                paneWebViews[paneState.id]?.let { target ->
                                    MythicBridge.syncExternalContent(target, path, content)
                                }
                            }
                        }
                    }
                    onDispose { viewModel.onContentSyncRequested = null }
                }

                val hideKeyboardForSidebar = {
                    keyboardController?.hide()
                    val focusedView = this@MainActivity.currentFocus ?: localView
                    KeyboardHelper.hide(focusedView)
                    focusManager.clearFocus()
                    webView?.clearFocus()
                    TerminalSessionManager.activeClient?.terminalView?.clearFocus()
                }

                // Automatically dismiss soft keyboard whenever the left sidebar starts opening
                val isDrawerOpening = drawerState.targetValue == DrawerValue.Open
                LaunchedEffect(isDrawerOpening) {
                    if (isDrawerOpening) {
                        hideKeyboardForSidebar()
                    }
                }

                val fileTreeItems by viewModel.fileTreeItems.collectAsState()
                val fileClipboard by viewModel.fileClipboard.collectAsState()
                val activePaneId by viewModel.activePaneId.collectAsState()
                val openTabs by viewModel.openTabs.collectAsState()
                val activeTabId by viewModel.activeTabId.collectAsState()
                val activeLanguage by viewModel.activeLanguage.collectAsState()

                LaunchedEffect(activePaneId, panes) {
                    val activeWv = paneWebViews[activePaneId] ?: paneWebViews[0]
                    webView = activeWv
                    MythicBridge.setActiveWebView(activeWv)
                }
                val showTerminal by viewModel.showTerminal.collectAsState()
                val showSettings by viewModel.showSettings.collectAsState()
                val showExtensions by viewModel.showExtensions.collectAsState()

                var showCommandPalette by remember { mutableStateOf(false) }
                var showThemePicker by remember { mutableStateOf(false) }
                var isTerminalMaximized by remember { mutableStateOf(false) }
                var commandPaletteInitialQuery by remember { mutableStateOf(">") }
                var currentLineCount by remember { mutableStateOf(1) }

                DisposableEffect(extensionSystem) {
                    viewModel.onFileSavedListener = { path ->
                        extensionSystem.notifyDocumentSaved(path)
                    }
                    onDispose {
                        viewModel.onFileSavedListener = null
                        extensionSystem.dispose()
                    }
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                var hasStoragePermission by remember {
                    mutableStateOf(StoragePermissionHelper.hasStoragePermission(context))
                }
                var showStoragePermissionDialog by remember {
                    mutableStateOf(!hasStoragePermission)
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            val granted = StoragePermissionHelper.hasStoragePermission(context)
                            val wasGranted = hasStoragePermission
                            hasStoragePermission = granted
                            if (granted) {
                                showStoragePermissionDialog = false
                                if (!wasGranted) {
                                    viewModel.refreshWorkspace(this@MainActivity)
                                }
                            }
                        }
                        // Auto-save on window change (app going to background)
                        if (event == Lifecycle.Event.ON_PAUSE) {
                            viewModel.autoSaveActiveDirtyTab(context, webView)
                            viewModel.onWindowFocusLost()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                LaunchedEffect(showTerminal) {
                    if (!showTerminal) {
                        isTerminalMaximized = false
                    }
                }

                DisposableEffect(Unit) {
                    onToggleCommandPalette = { prefix ->
                        commandPaletteInitialQuery = prefix
                        MythicBridge.getLineCount(webView) { count ->
                            currentLineCount = count
                        }
                        showCommandPalette = true
                    }
                    onDispose { onToggleCommandPalette = null }
                }

                LaunchedEffect(openTabs, activeTabId, drawerState.isOpen, showTerminal, showSettings) {
                    commandRegistry.clear()
                    commandRegistry.registerAll(
                        EditorCommandProvider.buildCommands(
                            context = context,
                            viewModel = viewModel,
                            getWebView = { webView },
                            drawerState = drawerState,
                            coroutineScope = scope,
                            onToggleCommandPalette = { prefix -> onToggleCommandPalette?.invoke(prefix) },
                            onReloadWindow = { viewModel.refreshWorkspace(this@MainActivity) }
                        )
                    )
                    extensionSystem.reapplyCommandContributions()
                    commandRegistry.register(
                        CommandItem(
                            id = "workbench.action.selectTheme",
                            title = "Preferences: Color Theme",
                            category = "Preferences",
                            shortcut = "Ctrl+K Ctrl+T",
                            action = { showThemePicker = true }
                        )
                    )
                }

                var isCtrlActive by remember { mutableStateOf(false) }
                var isCtrlLocked by remember { mutableStateOf(false) }
                var isAltActive by remember { mutableStateOf(false) }
                var isAltLocked by remember { mutableStateOf(false) }

                DisposableEffect(Unit) {
                    TerminalSessionManager.onModifiersChanged = { ctrl, alt ->
                        isCtrlActive = ctrl
                        isAltActive = alt
                        if (!ctrl) isCtrlLocked = false
                        if (!alt) isAltLocked = false
                    }
                    onDispose {
                        TerminalSessionManager.onModifiersChanged = null
                    }
                }

                val showDeleteDialog by viewModel.showDeleteDialog.collectAsState()
                val deleteTargetItem by viewModel.deleteTargetItem.collectAsState()
                val toastMessage by viewModel.toastMessage.collectAsState()

                val mythicBridge = remember {
                    MythicBridge(
                        context = context.applicationContext,
                        onReadyCallback = {
                            extensionSystem.transport.markReady()
                            // This bridge belongs to pane 0 only. Use its own WebView
                            // instead of the mutable "active pane" pointer, which may
                            // already point at the secondary pane if the user split
                            // before the initial editor finished booting.
                            val paneZeroWv = paneWebViews[0] ?: webView
                            MythicBridge.applySettings(paneZeroWv, settingsManager.getSettingsJsonObject())
                            val currentThemeId = currentThemeIdState.value
                            MythicBridge.applyThemeCssVars(
                                paneZeroWv,
                                extensionSystem.themeRegistry.resolve(currentThemeId).mythicCssVarsJson()
                            )
                            val paneZero = viewModel.panes.value.firstOrNull { it.id == 0 }
                            val activePath = paneZero?.activeTabId.orEmpty()
                            if (activePath.isNotEmpty()) {
                                viewModel.openFile(File(activePath), paneZeroWv, 0)
                            } else {
                                val fallback = paneZero?.tabs?.firstOrNull()?.id.orEmpty()
                                if (fallback.isNotEmpty()) {
                                    viewModel.openFile(File(fallback), paneZeroWv, 0)
                                }
                            }
                        },
                        onContentChangedCallback = { versionId ->
                            // Only the focused pane receives real keystrokes; change
                            // events elsewhere are echoes of our own pane sync.
                            val panePath = viewModel.panes.value.firstOrNull { it.id == 0 }?.activeTabId.orEmpty()
                            if (viewModel.activePaneId.value == 0) {
                                viewModel.markActiveTabModified(true, 0)
                            }
                            if (panePath.isNotEmpty()) {
                                extensionSystem.notifyDocumentChanged(panePath, versionId)
                            }
                            schedulePaneContentSync(0)
                        },
                        onSaveRequestedCallback = { content ->
                            val panePath = viewModel.panes.value.firstOrNull { it.id == 0 }?.activeTabId.orEmpty()
                            if (panePath.isNotEmpty()) {
                                viewModel.saveContent(context, panePath, content, 0)
                            }
                        }
                    ).also {
                        it.setExtensionTransport(extensionSystem.transport)
                        it.setLanguageFeaturesHandler(extensionSystem.languageFeaturesHandler)
                        it.setModifierHandlers(
                            onConsumeOneShotModifiers = {
                                if (isCtrlActive && !isCtrlLocked) {
                                    isCtrlActive = false
                                    TerminalSessionManager.activeClient?.isCtrlActive = false
                                }
                                if (isAltActive && !isAltLocked) {
                                    isAltActive = false
                                    TerminalSessionManager.activeClient?.isAltActive = false
                                }
                                MythicBridge.setModifiers(webView, isCtrlActive, isAltActive)
                            },
                            onOpenCommandPalette = { prefix ->
                                onToggleCommandPalette?.invoke(prefix)
                            }
                        )
                    }
                }

                LaunchedEffect(activeTabId) {
                    if (activeTabId.isNotEmpty()) {
                        val lang = com.crestide.core.model.FileTypeRegistry.getDescriptor(File(activeTabId).name).languageId
                        extensionSystem.notifyDocumentOpened(activeTabId, lang)
                    }
                }

                val workspaceDir = remember { WorkspaceManager.getWorkspaceDir(context) }

                LaunchedEffect(Unit) {
                    viewModel.loadWorkspace(context, webView)
                }

                DisposableEffect(settingsManager, webView) {
                    val listener: (String, Any) -> Unit = { key, _ ->
                        val settingsJson = settingsManager.getSettingsJsonObject()
                        paneWebViews.values.filterNotNull().forEach { wv ->
                            MythicBridge.applySettings(wv, settingsJson)
                        }
                        if (key == SettingsManager.KEY_FILES_SHOW_HIDDEN ||
                            key == SettingsManager.KEY_FILES_EXCLUDE
                        ) {
                            viewModel.refreshWorkspace(context)
                        }
                    }
                    settingsManager.addChangeListener(listener)
                    onDispose {
                        settingsManager.removeChangeListener(listener)
                    }
                }

                LaunchedEffect(toastMessage) {
                    toastMessage?.let { msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        viewModel.clearToastMessage()
                    }
                }

                // Delete Confirmation Dialog
                if (showDeleteDialog && deleteTargetItem != null) {
                    val isDir = deleteTargetItem!!.isDirectory
                    ModalDialog(
                        title = if (isDir) "Delete Folder" else "Delete File",
                        message = "Are you sure you want to delete '${deleteTargetItem!!.name}'? This cannot be undone.",
                        confirmButtonText = "Delete",
                        dismissButtonText = "Cancel",
                        isDestructive = true,
                        onConfirm = { viewModel.confirmDelete(context, webView) },
                        onDismiss = { viewModel.closeDeleteDialog() },
                        onDismissRequest = { viewModel.closeDeleteDialog() }
                    )
                }

                // Unsaved Changes Confirmation Dialog
                val pendingCloseTab by viewModel.pendingCloseTab.collectAsState()
                if (pendingCloseTab != null) {
                    val tab = pendingCloseTab!!
                    ModalDialog(
                        title = "Do you want to save the changes you made to ${tab.title}?",
                        message = "Your changes will be lost if you don't save them.",
                        confirmButtonText = "Save",
                        neutralButtonText = "Don't Save",
                        dismissButtonText = "Cancel",
                        onConfirm = { viewModel.saveAndCloseTab(context, webView) },
                        onNeutral = { viewModel.discardAndCloseTab(webView) },
                        onDismiss = { viewModel.dismissCloseDialog() },
                        onDismissRequest = { viewModel.dismissCloseDialog() }
                    )
                }

                var activeFocus by remember { mutableStateOf(ActiveFocus.NONE) }

                // Auto-save when editor loses focus (onFocusChange mode)
                LaunchedEffect(activeFocus) {
                    if (activeFocus != ActiveFocus.MONACO) {
                        viewModel.autoSaveActiveDirtyTab(context, webView)
                        viewModel.onEditorFocusLost()
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    ModalNavigationDrawer(
                        drawerState = drawerState,
                        gesturesEnabled = drawerState.isOpen,
                    drawerContent = {
                        ModalDrawerSheet(
                            drawerContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                            drawerShape = androidx.compose.ui.graphics.RectangleShape
                        ) {
                            CrestFileDrawer(
                                projectName = workspaceDir.name,
                                fileList = fileTreeItems,
                                activeTabId = activeTabId,
                                workspaceDir = workspaceDir,
                                fileClipboard = fileClipboard,
                                onFileSelect = { item ->
                                    scope.launch {
                                        drawerState.close()
                                        if (!item.isDirectory) {
                                            activeFocus = ActiveFocus.MONACO
                                            viewModel.openFile(File(item.path), webView)
                                        }
                                    }
                                },
                                onMatchSelect = { path, line, col ->
                                    scope.launch {
                                        drawerState.close()
                                    }
                                    activeFocus = ActiveFocus.MONACO
                                    viewModel.openFile(File(path), webView)
                                    webView?.postDelayed({
                                        MythicBridge.revealLine(webView, line, col)
                                    }, 150)
                                },
                                onCreateItem = { parentDir, name, isFolder ->
                                    viewModel.createNewItemDirect(parentDir, name, isFolder, webView, this@MainActivity)
                                },
                                onRenameItem = { item, newName ->
                                    viewModel.renameItemDirect(item, newName, webView, this@MainActivity)
                                },
                                onCutItem = { item ->
                                    viewModel.cutItem(item)
                                },
                                onCopyItem = { item ->
                                    viewModel.copyItem(item)
                                },
                                onPasteItem = { targetDir ->
                                    viewModel.pasteItem(targetDir, webView, this@MainActivity)
                                },
                                onRefreshClick = {
                                    viewModel.refreshWorkspace(this@MainActivity)
                                },
                                onDeleteClick = { item ->
                                    viewModel.openDeleteDialog(item)
                                },
                                onExtensionsClick = {
                                    scope.launch {
                                        drawerState.close()
                                        viewModel.setShowExtensions(true)
                                    }
                                },
                                onTerminalClick = {
                                    scope.launch {
                                        drawerState.close()
                                        viewModel.setShowTerminal(true)
                                        activeFocus = ActiveFocus.TERMINAL
                                    }
                                },
                                onSettingsClick = {
                                    scope.launch {
                                        drawerState.close()
                                        viewModel.setShowSettings(true)
                                    }
                                },
                                onCloseDrawer = {
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.background)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.surfaceHeader)
                                .statusBarsPadding()
                        ) {
                                CrestTopBar(
                                    projectName = "workspace / " + (openTabs.find { it.id == activeTabId }?.title ?: ""),
                                    onMenuClick = {
                                        scope.launch {
                                            if (drawerState.isClosed) {
                                                hideKeyboardForSidebar()
                                                drawerState.open()
                                            } else {
                                                drawerState.close()
                                            }
                                        }
                                    },
                                    onSaveClick = {
                                        viewModel.requestSave(context, webView)
                                    },
                                    onUndoClick = {
                                        MythicBridge.undo(webView)
                                    },
                                    onRedoClick = {
                                        MythicBridge.redo(webView)
                                    },
                                    onExtensionsClick = {
                                        viewModel.setShowExtensions(true)
                                    },
                                    onSettingsClick = {
                                        viewModel.setShowSettings(true)
                                    },
                                    onSearchClick = {
                                        onToggleCommandPalette?.invoke("")
                                    }
                                )
                                if ((!showTerminal || !isTerminalMaximized) && panes.size == 1) {
                                    CrestTabBar(
                                        tabs = openTabs,
                                        activeTabId = activeTabId,
                                        onTabSelect = { tabId ->
                                            activeFocus = ActiveFocus.MONACO
                                            // Flush the outgoing tab before switching so its live
                                            // buffer is captured even if the user switches fast.
                                            flushPaneContent(activePaneId) {
                                                viewModel.openFile(File(tabId), webView, activePaneId)
                                            }
                                        },
                                        onTabClose = { tabId ->
                                            viewModel.requestCloseTab(tabId, webView, activePaneId)
                                        },
                                        onSplitClick = {
                                            flushPaneContent(activePaneId) { viewModel.splitEditor() }
                                        }
                                    )
                                }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                val totalContainerHeight = maxHeight

                                WorkspaceLayout(
                                    showTerminal = showTerminal,
                                    terminalFocused = activeFocus == ActiveFocus.TERMINAL,
                                    modifier = Modifier.fillMaxSize(),
                                    editor = {
                                        // Pane 0's editor is kept in movable content so that toggling
                                        // between single and split moves the existing WebView between
                                        // layouts instead of disposing it. Recreating it reloaded
                                        // index.html and showed a blank/black WebView until Monaco
                                        // finished booting (the split/unsplit "splash").
                                        val primaryPaneEditor = remember {
                                            movableContentOf<EditorPaneState, Boolean> { pane, showPlaceholder ->
                                                val paneColors = LocalCrestColors.current
                                                Box(modifier = Modifier.fillMaxSize()) {
                                                    CrestEditorScreen(
                                                        onWebViewCreated = { wv ->
                                                            // A fresh surface has an empty buffer, so any
                                                            // loaded-path bookkeeping for this pane is stale.
                                                            viewModel.forgetAllPathsLoaded(wv)
                                                            paneWebViews[0] = wv
                                                            if (viewModel.activePaneId.value == 0) {
                                                                webView = wv
                                                                MythicBridge.setActiveWebView(wv)
                                                            }
                                                            mythicBridge.setWebView(wv)
                                                            val targetPath = pane.activeTabId
                                                            if (targetPath.isNotEmpty()) {
                                                                viewModel.openFile(File(targetPath), wv, 0)
                                                            }
                                                        },
                                                        bridge = mythicBridge,
                                                        backgroundColor = editorBackgroundColor,
                                                        onEditorFocus = {
                                                            viewModel.setActivePane(0)
                                                            paneWebViews[0]?.let { focused ->
                                                                webView = focused
                                                                MythicBridge.setActiveWebView(focused)
                                                            }
                                                            activeFocus = ActiveFocus.MONACO
                                                        }
                                                    )

                                                    if (showPlaceholder) {
                                                        EmptyEditorPlaceholder(paneColors)
                                                    }
                                                }
                                            }
                                        }

                                        // The preserved pane-0 WebView never re-runs
                                        // onWebViewCreated, so after a split collapses onto an
                                        // empty pane 0 it must load the merged-in active tab itself.
                                        val lastPaneCount = remember { mutableStateOf(panes.size) }
                                        LaunchedEffect(panes.size) {
                                            val wasSplit = lastPaneCount.value > 1
                                            lastPaneCount.value = panes.size
                                            if (wasSplit && panes.size <= 1) {
                                                // closeSplitPane() merges the secondary pane's
                                                // tabs into pane 0. If pane 0 had no active tab,
                                                // its preserved WebView still has to open the tab
                                                // that just became active.
                                                val path = panes.firstOrNull { it.id == 0 }
                                                    ?.activeTabId.orEmpty()
                                                val paneZero = paneWebViews[0]
                                                if (path.isNotEmpty() && paneZero != null &&
                                                    !viewModel.isPathLoaded(paneZero, path)
                                                ) {
                                                    viewModel.openFile(File(path), paneZero, 0)
                                                }
                                            }
                                        }

                                        // Declared outside the split branch so the divider position
                                        // survives collapsing and re-opening the split.
                                        var splitFraction by rememberSaveable { mutableStateOf(0.5f) }
                                        var isSashDragging by remember { mutableStateOf(false) }

                                        // Read by the teardown below, which can run after this
                                        // composition has already been replaced.
                                        SideEffect { latestPaneCount = panes.size }

                                        if (panes.size <= 1) {
                                            val primaryPane = panes.firstOrNull()
                                                ?: EditorPaneState(id = 0)
                                            primaryPaneEditor(
                                                primaryPane,
                                                !showTerminal && primaryPane.tabs.isEmpty()
                                            )
                                        } else {
                                            // A plain Box (not BoxWithConstraints) keeps pane 0's
                                            // movable editor inside the same composition as the
                                            // single-pane layout. BoxWithConstraints is a
                                            // SubcomposeLayout, and moving movable content across
                                            // that subcomposition boundary can drop its state.
                                            var splitAreaSize by remember { mutableStateOf(IntSize.Zero) }
                                            val density = LocalDensity.current
                                            val isSideBySide = LocalConfiguration.current.screenWidthDp >= 600
                                            val totalAxisPx = (if (isSideBySide) splitAreaSize.width
                                                else splitAreaSize.height).toFloat().coerceAtLeast(1f)
                                            // Keep both panes usable instead of a fixed 25% clamp:
                                            // on a phone 25% is barely three lines of code.
                                            val minPanePx = with(density) { 140.dp.toPx() }
                                            val minFraction = (minPanePx / totalAxisPx).coerceIn(0.12f, 0.4f)
                                            val maxFraction = 1f - minFraction

                                                @Composable
                                                fun RenderSplitPane(pane: com.crestide.ui.EditorPaneState, paneModifier: Modifier) {
                                                    val isPaneActive = pane.id == activePaneId
                                                    // Generation of the surface whose editor has finished
                                                    // booting; drives the split splash ghost below.
                                                    var editorReadyGeneration by remember { mutableStateOf(-1) }
                                                    val paneBridge = if (pane.id == 0) {
                                                        mythicBridge
                                                    } else {
                                                        remember(pane.id) {
                                                            MythicBridge(
                                                                context = context.applicationContext,
                                                                onReadyCallback = {
                                                                    val pwv = paneWebViews[pane.id]
                                                                    MythicBridge.applySettings(pwv, settingsManager.getSettingsJsonObject())
                                                                    val currentThemeId = currentThemeIdState.value
                                                                    MythicBridge.applyThemeCssVars(
                                                                        pwv,
                                                                        extensionSystem.themeRegistry.resolve(currentThemeId).mythicCssVarsJson()
                                                                    )
                                                                    val currentPane = viewModel.panes.value.firstOrNull { it.id == pane.id }
                                                                    val activePath = currentPane?.activeTabId.orEmpty()
                                                                    if (activePath.isNotEmpty()) {
                                                                        viewModel.openFile(File(activePath), pwv, pane.id)
                                                                    }
                                                                    // Reveal the real surface: it now holds a mounted
                                                                    // editor, so the ghost can fade away onto it.
                                                                    editorReadyGeneration = currentPane?.editorGeneration ?: 0
                                                                },
                                                                onContentChangedCallback = { _ ->
                                                                    // Background panes only fire here as echo of a
                                                                    // programmatic sync, so they must not report edits.
                                                                    if (activePaneId == pane.id) {
                                                                        viewModel.markActiveTabModified(true, pane.id)
                                                                    }
                                                                    schedulePaneContentSync(pane.id)
                                                                },
                                                                onSaveRequestedCallback = { content ->
                                                                    val currentPane = viewModel.panes.value.firstOrNull { it.id == pane.id }
                                                                    val activePath = currentPane?.activeTabId.orEmpty()
                                                                    if (activePath.isNotEmpty()) {
                                                                        viewModel.saveContent(context, activePath, content, pane.id)
                                                                    }
                                                                }
                                                            )
                                                        }
                                                    }

                                                    DisposableEffect(pane.id) {
                                                        onDispose {
                                                            if (pane.id != 0) {
                                                                // CrestEditorScreen owns and destroys its
                                                                // own WebView; this only drops the registry
                                                                // entry so a destroyed instance can never be
                                                                // focused or read again. Staying split means
                                                                // this pane is merely re-keyed (new surface),
                                                                // not torn down.
                                                                if (latestPaneCount <= 1) {
                                                                    paneWebViews.remove(pane.id)
                                                                }
                                                            }
                                                        }
                                                    }

                                                    Column(
                                                        // No accent ring: VS Code separates groups with
                                                        // `editorGroup.border` on the sash and dims the
                                                        // unfocused group's tabs instead.
                                                        modifier = paneModifier
                                                            .background(colors.background)
                                                    ) {
                                                        CrestTabBar(
                                                            tabs = pane.tabs,
                                                            activeTabId = pane.activeTabId,
                                                            isFocused = isPaneActive,
                                                            onTabSelect = { tabId ->
                                                                viewModel.setActivePane(pane.id)
                                                                activeFocus = ActiveFocus.MONACO
                                                                flushPaneContent(pane.id) {
                                                                    viewModel.openFile(File(tabId), paneWebViews[pane.id], pane.id)
                                                                }
                                                            },
                                                            onTabClose = { tabId ->
                                                                viewModel.requestCloseTab(tabId, paneWebViews[pane.id], pane.id)
                                                            },
                                                            // Already split: VS Code's split action would add a
                                                            // third group, which this two-pane layout does not
                                                            // support, so only the close affordance is shown.
                                                            onSplitClick = null,
                                                            // Only the secondary pane can be closed: pane 0 is the
                                                            // primary slot the single-pane UI re-uses.
                                                            onCloseSplitClick = if (pane.id != 0) {
                                                                { flushPaneContent(pane.id) { viewModel.closeSplitPane(pane.id) } }
                                                            } else null
                                                        )

                                                        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                                                            if (pane.id == 0) {
                                                                // Reuse the movable pane-0 editor instead of
                                                                // building a second WebView for the same file.
                                                                primaryPaneEditor(pane, pane.tabs.isEmpty())
                                                            } else {
                                                                // Content the ghost cover shows while the new
                                                                // surface boots. A fresh WebView has no buffer
                                                                // yet, so this mirrors what its editor is about
                                                                // to mount (the same cached buffer, not disk).
                                                                var bootContent by remember(pane.editorGeneration) {
                                                                    mutableStateOf<String?>(null)
                                                                }
                                                                // The freshly created surface paints its own
                                                                // background (and later the real buffer) only a
                                                                // moment after layout. Until the editor inside it
                                                                // signals readiness, the pane is covered by an
                                                                // opaque theme-coloured ghost showing the very
                                                                // content the editor is about to mount, so the
                                                                // native canvas is never caught mid-creation.
                                                                var ghostTimedOut by remember(pane.editorGeneration) {
                                                                    mutableStateOf(false)
                                                                }
                                                                LaunchedEffect(pane.editorGeneration) {
                                                                    // Hard cap: a ghost must never outlive a slow
                                                                    // or failed editor boot.
                                                                    kotlinx.coroutines.delay(1500)
                                                                    ghostTimedOut = true
                                                                }

                                                                key(pane.editorGeneration) {
                                                                    CrestEditorScreen(
                                                                        onWebViewCreated = { wv ->
                                                                            // A fresh surface has an empty buffer, so any
                                                                            // loaded-path bookkeeping for this pane is stale.
                                                                            viewModel.forgetAllPathsLoaded(wv)
                                                                            paneWebViews[pane.id] = wv
                                                                            if (viewModel.activePaneId.value == pane.id) {
                                                                                webView = wv
                                                                                MythicBridge.setActiveWebView(wv)
                                                                            }
                                                                            paneBridge.setWebView(wv)
                                                                            val path = pane.activeTabId
                                                                            if (path.isNotEmpty()) {
                                                                                // Keep the exact content the editor mounts so the
                                                                                // ghost shows the same text while it boots.
                                                                                bootContent = viewModel.cachedContent(path) ?: bootContent
                                                                                viewModel.openFile(File(path), wv, pane.id)
                                                                            }
                                                                        },
                                                                        bridge = paneBridge,
                                                                        backgroundColor = editorBackgroundColor,
                                                                        onEditorFocus = {
                                                                            viewModel.setActivePane(pane.id)
                                                                            paneWebViews[pane.id]?.let { focused ->
                                                                                webView = focused
                                                                                MythicBridge.setActiveWebView(focused)
                                                                            }
                                                                            activeFocus = ActiveFocus.MONACO
                                                                        },
                                                                        onWebViewDestroyed = { destroyed ->
                                                                            if (paneWebViews[pane.id] === destroyed) {
                                                                                paneWebViews.remove(pane.id)
                                                                            }
                                                                        }
                                                                    )

                                                                    val editorReady = editorReadyGeneration == pane.editorGeneration
                                                                    // Deliberately a plain `if`: the cover must be present on the
                                                                    // very first frame (before the WebView paints anything), and it
                                                                    // is removed only once the real editor is already mounted
                                                                    // underneath, so removing it cannot flash.
                                                                    if (pane.tabs.isNotEmpty() && !editorReady && !ghostTimedOut) {
                                                                        SplitSplashCover(
                                                                            colors = colors,
                                                                            seedContent = bootContent
                                                                        )
                                                                    }

                                                                    if (pane.tabs.isEmpty()) {
                                                                        EmptyEditorPlaceholder(colors)
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }

                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .onSizeChanged { splitAreaSize = it }
                                            ) {
                                                // VS Code's sash: a thin `editorGroup.border` seam that
                                                // only turns accent-coloured while being dragged. The drag
                                                // detector is axis-aware so vertical editor scrolling that
                                                // starts near the seam is not hijacked.
                                                val sashDragModifier = Modifier
                                                    .then(
                                                        if (isSideBySide) {
                                                            Modifier.pointerInput(totalAxisPx, minFraction, maxFraction) {
                                                                detectHorizontalDragGestures(
                                                                    onDragStart = { isSashDragging = true },
                                                                    onDragEnd = { isSashDragging = false },
                                                                    onDragCancel = { isSashDragging = false }
                                                                ) { change, dragAmount ->
                                                                    change.consume()
                                                                    splitFraction = (splitFraction + dragAmount / totalAxisPx)
                                                                        .coerceIn(minFraction, maxFraction)
                                                                }
                                                            }
                                                        } else {
                                                            Modifier.pointerInput(totalAxisPx, minFraction, maxFraction) {
                                                                detectVerticalDragGestures(
                                                                    onDragStart = { isSashDragging = true },
                                                                    onDragEnd = { isSashDragging = false },
                                                                    onDragCancel = { isSashDragging = false }
                                                                ) { change, dragAmount ->
                                                                    change.consume()
                                                                    splitFraction = (splitFraction + dragAmount / totalAxisPx)
                                                                        .coerceIn(minFraction, maxFraction)
                                                                }
                                                            }
                                                        }
                                                    )
                                                    // Double-tap resets 50/50, like VS Code's sash reset.
                                                    .pointerInput(isSideBySide) {
                                                        detectTapGestures(onDoubleTap = { splitFraction = 0.5f })
                                                    }

                                                if (isSideBySide) {
                                                    Box(modifier = Modifier.fillMaxSize()) {
                                                        Row(modifier = Modifier.fillMaxSize()) {
                                                            RenderSplitPane(
                                                                pane = panes[0],
                                                                paneModifier = Modifier.fillMaxHeight().weight(splitFraction)
                                                            )
                                                            RenderSplitPane(
                                                                pane = panes[1],
                                                                paneModifier = Modifier.fillMaxHeight().weight(1f - splitFraction)
                                                            )
                                                        }
                                                        // Invisible 24dp hit area centred on the 1dp seam,
                                                        // so the draggable area is finger-sized without adding
                                                        // a fat gap between the panes.
                                                        val seamCenterPx = (totalAxisPx * splitFraction) - with(density) { 12.dp.toPx() }
                                                        Box(
                                                            modifier = sashDragModifier
                                                                .offset { IntOffset(seamCenterPx.roundToInt(), 0) }
                                                                .fillMaxHeight()
                                                                .width(24.dp),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .fillMaxHeight()
                                                                    .width(if (isSashDragging) 3.dp else 1.dp)
                                                                    .background(
                                                                        if (isSashDragging) colors.sashHoverBorder
                                                                        else colors.editorGroupBorder
                                                                    )
                                                            )
                                                        }
                                                    }
                                                } else {
                                                    Box(modifier = Modifier.fillMaxSize()) {
                                                        Column(modifier = Modifier.fillMaxSize()) {
                                                            RenderSplitPane(
                                                                pane = panes[0],
                                                                paneModifier = Modifier.fillMaxWidth().weight(splitFraction)
                                                            )
                                                            RenderSplitPane(
                                                                pane = panes[1],
                                                                paneModifier = Modifier.fillMaxWidth().weight(1f - splitFraction)
                                                            )
                                                        }
                                                        val seamCenterPx = (totalAxisPx * splitFraction) - with(density) { 12.dp.toPx() }
                                                        Box(
                                                            modifier = sashDragModifier
                                                                .offset { IntOffset(0, seamCenterPx.roundToInt()) }
                                                                .fillMaxWidth()
                                                                .height(24.dp),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .height(if (isSashDragging) 3.dp else 1.dp)
                                                                    .background(
                                                                        if (isSashDragging) colors.sashHoverBorder
                                                                        else colors.editorGroupBorder
                                                                    )
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    terminal = {
                                        TerminalScreen(
                                            onClose = {
                                                isTerminalMaximized = false
                                                viewModel.setShowTerminal(false)
                                                activeFocus = ActiveFocus.MONACO
                                            },
                                            initialPath = workspaceDir.absolutePath,
                                            totalContainerHeight = totalContainerHeight,
                                            isMaximized = isTerminalMaximized,
                                            onMaximizeChange = { isTerminalMaximized = it },
                                            onTerminalFocus = { activeFocus = ActiveFocus.TERMINAL }
                                        )
                                    },
                                    bottomBar = {
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                TermuxExtraKeysToolbar(
                                    isCtrlActive = isCtrlActive,
                                    isCtrlLocked = isCtrlLocked,
                                    isAltActive = isAltActive,
                                    isAltLocked = isAltLocked,
                                    onToggleCtrl = {
                                        if (isCtrlActive) {
                                            isCtrlActive = false
                                            isCtrlLocked = false
                                        } else {
                                            isCtrlActive = true
                                            isCtrlLocked = false
                                        }
                                        TerminalSessionManager.activeClient?.isCtrlActive = isCtrlActive
                                        TerminalSessionManager.activeClient?.isCtrlLocked = isCtrlLocked
                                        MythicBridge.setModifiers(webView, isCtrlActive, isAltActive)
                                    },
                                    onLockCtrl = {
                                        isCtrlActive = true
                                        isCtrlLocked = true
                                        TerminalSessionManager.activeClient?.isCtrlActive = true
                                        TerminalSessionManager.activeClient?.isCtrlLocked = true
                                        MythicBridge.setModifiers(webView, true, isAltActive)
                                    },
                                    onToggleAlt = {
                                        if (isAltActive) {
                                            isAltActive = false
                                            isAltLocked = false
                                        } else {
                                            isAltActive = true
                                            isAltLocked = false
                                        }
                                        TerminalSessionManager.activeClient?.isAltActive = isAltActive
                                        TerminalSessionManager.activeClient?.isAltLocked = isAltLocked
                                        MythicBridge.setModifiers(webView, isCtrlActive, isAltActive)
                                    },
                                    onLockAlt = {
                                        isAltActive = true
                                        isAltLocked = true
                                        TerminalSessionManager.activeClient?.isAltActive = true
                                        TerminalSessionManager.activeClient?.isAltLocked = true
                                        MythicBridge.setModifiers(webView, isCtrlActive, true)
                                    },
                                    onToggleKeyboard = {
                                        val targetView = if (activeFocus == ActiveFocus.TERMINAL) {
                                            TerminalSessionManager.activeClient?.terminalView
                                        } else {
                                            webView
                                        }
                                        targetView?.let { view ->
                                            KeyboardHelper.toggle(view)
                                        }
                                    },
                                    onKeyClick = { key ->
                                        val quickPickHandled = when (key) {
                                            "\u001b" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_ESCAPE)
                                            "\u001b[A" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_DPAD_UP)
                                            "\u001b[B" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                                            "\t" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_ENTER)
                                            else -> false
                                        }
                                        if (!quickPickHandled) {
                                            if (activeFocus == ActiveFocus.TERMINAL) {
                                                TerminalSessionManager.activeSession?.write(key)
                                            } else {
                                                when (key) {
                                                    "\u001b" -> MythicBridge.handleKey(webView, "ESCAPE", isCtrlActive, isAltActive)
                                                    "\t" -> MythicBridge.handleKey(webView, "TAB", isCtrlActive, isAltActive)
                                                    "\u001b[1~" -> MythicBridge.handleKey(webView, "HOME", isCtrlActive, isAltActive)
                                                    "\u001b[4~" -> MythicBridge.handleKey(webView, "END", isCtrlActive, isAltActive)
                                                    "\u001b[5~" -> MythicBridge.handleKey(webView, "PGUP", isCtrlActive, isAltActive)
                                                    "\u001b[6~" -> MythicBridge.handleKey(webView, "PGDN", isCtrlActive, isAltActive)
                                                    "\u001b[A" -> MythicBridge.handleKey(webView, "UP", isCtrlActive, isAltActive)
                                                    "\u001b[B" -> MythicBridge.handleKey(webView, "DOWN", isCtrlActive, isAltActive)
                                                    "\u001b[C" -> MythicBridge.handleKey(webView, "RIGHT", isCtrlActive, isAltActive)
                                                    "\u001b[D" -> MythicBridge.handleKey(webView, "LEFT", isCtrlActive, isAltActive)
                                                    else -> {
                                                        if (isCtrlActive || isAltActive) {
                                                            MythicBridge.handleKey(webView, key, isCtrlActive, isAltActive)
                                                        } else {
                                                            MythicBridge.typeText(webView, key)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        // Deactivate single-tap (non-locked) modifiers after key action
                                        if (isCtrlActive && !isCtrlLocked) {
                                            isCtrlActive = false
                                            TerminalSessionManager.activeClient?.isCtrlActive = false
                                        }
                                        if (isAltActive && !isAltLocked) {
                                            isAltActive = false
                                            TerminalSessionManager.activeClient?.isAltActive = false
                                        }
                                        MythicBridge.setModifiers(webView, isCtrlActive, isAltActive)
                                    }
                                )
                                CrestStatusBar(
                                    language = activeLanguage
                                )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showSettings,
                    enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically(initialOffsetY = { it / 8 }),
                    exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.slideOutVertically(targetOffsetY = { it / 8 })
                ) {
                    SettingsScreen(
                        settingsManager = settingsManager,
                        availableThemes = availableThemes,
                        onOpenJson = {
                            viewModel.setShowSettings(false)
                            viewModel.openFile(settingsManager.getSettingsFile(), webView)
                        },
                        onClose = {
                            viewModel.setShowSettings(false)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showExtensions,
                    enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically(initialOffsetY = { it / 8 }),
                    exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.slideOutVertically(targetOffsetY = { it / 8 })
                ) {
                    ExtensionsScreen(
                        extensionSystem = extensionSystem,
                        onClose = {
                            viewModel.setShowExtensions(false)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (showThemePicker) {
                    ColorThemePickerDialog(
                        themes = availableThemes,
                        activeThemeId = activeThemeId,
                        onPreviewTheme = { theme ->
                            // Recolor the whole IDE + every editor WebView live, but keep
                            // the persisted setting untouched until the user commits.
                            val base = themePreview ?: ThemePreview(committedThemeId)
                            themePreview = base.preview(theme.id)
                        },
                        onSelectTheme = { theme ->
                            // Persist, then keep rendering the committed theme so the UI
                            // never flashes back to the pre-picker theme mid-transition.
                            settingsManager.set(SettingsManager.KEY_EDITOR_THEME, theme.id)
                            themePreview = themePreview?.commit(theme.id)
                        },
                        onDismiss = {
                            // Escape / tap-outside: revert the preview.
                            themePreview = null
                            showThemePicker = false
                        }
                    )
                }

                if (showCommandPalette) {
                    CommandPalette(
                        initialQuery = commandPaletteInitialQuery,
                        commandRegistry = commandRegistry,
                        fileTreeItems = fileTreeItems,
                        projectFileIndex = viewModel.projectFileIndex,
                        openTabs = openTabs,
                        activeTabId = activeTabId,
                        currentLineCount = currentLineCount,
                        effectiveExcludes = remember(showCommandPalette) {
                            if (settingsManager.isSearchUseIgnoreFiles()) {
                                settingsManager.getEffectiveSearchExcludes()
                            } else {
                                emptyMap()
                            }
                        },
                        onDismiss = { showCommandPalette = false },
                        onCommandExecute = { cmd ->
                            showCommandPalette = false
                            commandRegistry.execute(cmd)
                        },
                        onOpenFile = { path, targetLine, targetCol ->
                            showCommandPalette = false
                            viewModel.openFile(File(path), webView)
                            if (targetLine != null) {
                                webView?.postDelayed({
                                    MythicBridge.revealLine(webView, targetLine, targetCol ?: 1)
                                }, 150)
                            }
                        },
                        onNavigateLine = { line, col ->
                            showCommandPalette = false
                            MythicBridge.revealLine(webView, line, col)
                        },
                        onOpenView = { viewId ->
                            showCommandPalette = false
                            when (viewId) {
                                "workbench.view.explorer" -> {
                                    scope.launch {
                                        if (drawerState.isClosed) drawerState.open() else drawerState.close()
                                    }
                                }
                                "workbench.view.terminal" -> {
                                    viewModel.setShowTerminal(!viewModel.showTerminal.value)
                                }
                                "workbench.view.settings" -> {
                                    viewModel.setShowSettings(true)
                                }
                                "workbench.view.reload" -> {
                                    viewModel.refreshWorkspace(this@MainActivity)
                                }
                            }
                        }
                    )
                }

                if (showStoragePermissionDialog && !hasStoragePermission) {
                    StoragePermissionDialog(
                        onDismissRequest = {
                            showStoragePermissionDialog = false
                        },
                        onGrantPermission = {
                            StoragePermissionHelper.requestStoragePermission(context)
                        }
                    )
                }
                }
            }
        }
    }
}

/**
 * Opaque, theme-coloured stand-in shown over a pane's editor between the moment its
 * WebView is created and the moment the editor inside it reports readiness.
 *
 * It is the fix for the split "black splash": a fresh WebView paints the platform's
 * default (black) canvas on its first frame, before our HTML/background colour lands.
 * Covering that window with the editor background plus the first screenful of the
 * file being mounted makes the split appear instantly and then resolve into the real
 * editor with no visible flash.
 */
@Composable
private fun SplitSplashCover(
    colors: com.crestide.ui.theme.CrestColors,
    seedContent: String?
) {
    val previewLines = remember(seedContent) {
        buildSplashPreviewLines(seedContent)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        Row(modifier = Modifier.fillMaxSize().padding(top = 6.dp)) {
            // Gutter, mirroring the editor's line-number column.
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(34.dp)
                    .padding(end = 6.dp),
                horizontalAlignment = Alignment.End
            ) {
                previewLines.indices.forEach { index ->
                    Text(
                        text = "${index + 1}",
                        color = colors.textSecondary.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                }
            }
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                previewLines.forEach { line ->
                    Text(
                        text = line.ifEmpty { " " },
                        color = colors.textPrimary.copy(alpha = 0.85f),
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/**
 * Builds the placeholder lines for [SplitSplashCover]: the head of the file the new
 * pane is about to mount, roughly a screenful. Blank lines are preserved and very
 * long lines clipped so the ghost has the same shape as the editor replacing it.
 */
internal fun buildSplashPreviewLines(
    content: String?,
    maxLines: Int = 24
): List<String> {
    if (content.isNullOrEmpty()) return emptyList()
    val lines = content.lineSequence()
        .take(maxLines)
        .map { line -> if (line.length > 160) line.substring(0, 160) else line }
        .toList()
    return if (lines.size == 1 && lines[0].isEmpty()) emptyList() else lines
}

private fun EmptyEditorPlaceholder(colors: com.crestide.ui.theme.CrestColors) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = CrestIcons.Code,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(48.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "No Open Files",
                color = colors.textSecondary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Select a file from the menu drawer to start editing",
                color = colors.textSecondary.copy(alpha = 0.7f),
                fontSize = 12.sp
            )
        }
    }
}
