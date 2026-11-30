package com.crestide

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
import com.crestide.editor.MythicBridge
import com.crestide.runtime.RootfsManager
import com.crestide.runtime.TerminalSessionManager
import com.crestide.ui.MainViewModel
import com.crestide.ui.TerminalScreen
import com.crestide.ui.ExtensionsScreen
import com.crestide.ui.SettingsScreen
import com.crestide.ui.components.*
import com.crestide.ui.components.StoragePermissionDialog
import com.crestide.ui.components.CommandPalette
import com.crestide.ui.theme.*
import com.crestide.workspace.WorkspaceManager
import kotlinx.coroutines.launch
import java.io.File

enum class ActiveFocus { NONE, MONACO, TERMINAL }

class MainActivity : ComponentActivity() {

    private lateinit var rootfsManager: RootfsManager
    private lateinit var settingsManager: SettingsManager
    private var webView: WebView? = null
    private var onToggleCommandPalette: ((initialQuery: String) -> Unit)? = null

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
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
        webView?.let {
            it.stopLoading()
            it.destroy()
        }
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
            CrestTheme {
                val context = LocalContext.current
                val viewModel: MainViewModel = viewModel()
                val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
                val scope = rememberCoroutineScope()

                val fileTreeItems by viewModel.fileTreeItems.collectAsState()
                val fileClipboard by viewModel.fileClipboard.collectAsState()
                val openTabs by viewModel.openTabs.collectAsState()
                val activeTabId by viewModel.activeTabId.collectAsState()
                val activeLanguage by viewModel.activeLanguage.collectAsState()
                val showTerminal by viewModel.showTerminal.collectAsState()
                val showSettings by viewModel.showSettings.collectAsState()
                val showExtensions by viewModel.showExtensions.collectAsState()

                var showCommandPalette by remember { mutableStateOf(false) }
                var isTerminalMaximized by remember { mutableStateOf(false) }
                var commandPaletteInitialQuery by remember { mutableStateOf(">") }
                var currentLineCount by remember { mutableStateOf(1) }
                val commandRegistry = remember { CommandRegistry() }
                val extensionSystem = remember {
                    ExtensionSystemManager(
                        context = context.applicationContext,
                        commandRegistry = commandRegistry,
                        onShowMessage = { msg -> viewModel.showToastMessage(msg) }
                    ).also { it.initialize(seedDemoIfEmpty = true) }
                }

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
                            MythicBridge.applySettings(webView, settingsManager.getSettingsJsonObject())
                            val activePath = viewModel.activeTabId.value
                            if (activePath.isNotEmpty()) {
                                viewModel.openFile(File(activePath), webView)
                            } else {
                                val openTabs = viewModel.openTabs.value
                                if (openTabs.isNotEmpty()) {
                                    viewModel.openFile(File(openTabs.first().id), webView)
                                }
                            }
                        },
                        onContentChangedCallback = { versionId ->
                            viewModel.markActiveTabModified(true)
                            val activePath = viewModel.activeTabId.value
                            if (activePath.isNotEmpty()) {
                                extensionSystem.notifyDocumentChanged(activePath, versionId)
                            }
                        },
                        onSaveRequestedCallback = { content ->
                            val activePath = viewModel.activeTabId.value
                            if (activePath.isNotEmpty()) {
                                viewModel.saveContent(context, activePath, content)
                            }
                        }
                    ).also { it.setExtensionTransport(extensionSystem.transport) }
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
                    val listener: (String, Any) -> Unit = { _, _ ->
                        MythicBridge.applySettings(webView, settingsManager.getSettingsJsonObject())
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
                            .background(CrestBackground)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(CrestSurfaceHeader)
                                .statusBarsPadding()
                        ) {
                                CrestTopBar(
                                    projectName = "workspace / " + (openTabs.find { it.id == activeTabId }?.title ?: ""),
                                    onMenuClick = {
                                        scope.launch {
                                            if (drawerState.isClosed) drawerState.open() else drawerState.close()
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
                                if (!showTerminal || !isTerminalMaximized) {
                                    CrestTabBar(
                                        tabs = openTabs,
                                        activeTabId = activeTabId,
                                        onTabSelect = { tabId ->
                                            activeFocus = ActiveFocus.MONACO
                                            viewModel.openFile(File(tabId), webView)
                                        },
                                        onTabClose = { tabId ->
                                            viewModel.requestCloseTab(tabId, webView)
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
                                        Box(modifier = Modifier.fillMaxSize()) {
                                            CrestEditorScreen(
                                                onWebViewCreated = { wv ->
                                                    webView = wv
                                                    mythicBridge.setWebView(wv)
                                                    if (activeTabId.isNotEmpty()) {
                                                        viewModel.openFile(File(activeTabId), wv)
                                                    }
                                                },
                                                bridge = mythicBridge,
                                                backgroundColor = settingsManager.getThemeBackgroundColor(),
                                                onEditorFocus = { activeFocus = ActiveFocus.MONACO }
                                            )

                                            if (!showTerminal && openTabs.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(CrestBackground),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(
                                                imageVector = Icons.Default.Code,
                                                contentDescription = null,
                                                tint = CrestTextSecondary,
                                                modifier = Modifier.size(48.dp)
                                            )
                                            Spacer(modifier = Modifier.height(12.dp))
                                            Text(
                                                text = "No Open Files",
                                                color = CrestTextSecondary,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = "Select a file from the menu drawer to start editing",
                                                color = CrestTextSecondary.copy(alpha = 0.7f),
                                                fontSize = 12.sp
                                            )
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
                                    },
                                    onLockCtrl = {
                                        isCtrlActive = true
                                        isCtrlLocked = true
                                        TerminalSessionManager.activeClient?.isCtrlActive = true
                                        TerminalSessionManager.activeClient?.isCtrlLocked = true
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
                                    },
                                    onLockAlt = {
                                        isAltActive = true
                                        isAltLocked = true
                                        TerminalSessionManager.activeClient?.isAltActive = true
                                        TerminalSessionManager.activeClient?.isAltLocked = true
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
                                        if (activeFocus == ActiveFocus.TERMINAL) {
                                            TerminalSessionManager.activeSession?.write(key)
                                        } else {
                                            when (key) {
                                                "\u001b" -> MythicBridge.handleKey(webView, "ESC")
                                                "\t" -> MythicBridge.handleKey(webView, "TAB")
                                                "\u001b[1~" -> MythicBridge.handleKey(webView, "HOME")
                                                "\u001b[4~" -> MythicBridge.handleKey(webView, "END")
                                                "\u001b[5~" -> MythicBridge.handleKey(webView, "PGUP")
                                                "\u001b[6~" -> MythicBridge.handleKey(webView, "PGDN")
                                                "\u001b[A" -> MythicBridge.handleKey(webView, "UP")
                                                "\u001b[B" -> MythicBridge.handleKey(webView, "DOWN")
                                                "\u001b[C" -> MythicBridge.handleKey(webView, "RIGHT")
                                                "\u001b[D" -> MythicBridge.handleKey(webView, "LEFT")
                                                else -> MythicBridge.typeText(webView, key)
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

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun CrestEditorScreen(
    onWebViewCreated: (WebView) -> Unit,
    bridge: Any,
    backgroundColor: Int = 0xFF1E1E1E.toInt(),
    onEditorFocus: () -> Unit = {}
) {
    val context = LocalContext.current
    val currentOnEditorFocus by rememberUpdatedState(onEditorFocus)
    val webView = remember {
        WebView(context).apply {
            setBackgroundColor(backgroundColor)
            WebView.setWebContentsDebuggingEnabled(true)
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = true
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
            }

            addJavascriptInterface(bridge, "CrestAndroidBridge")

            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    consoleMessage?.let {
                        Log.d("CrestWebView", "[JS Console] ${it.sourceId()}:${it.lineNumber()} -> ${it.message()}")
                    }
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    Log.d("CrestWebView", "WebView page finished loading: $url")
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val url = request?.url?.toString() ?: return null
                    if (url.contains("android_asset/")) {
                        val assetPath = url.substringAfter("android_asset/")
                        try {
                            val inputStream = context.assets.open(assetPath)
                            val mimeType = when {
                                assetPath.endsWith(".wasm") -> "application/wasm"
                                assetPath.endsWith(".scm") -> "text/plain"
                                assetPath.endsWith(".js") -> "application/javascript"
                                assetPath.endsWith(".css") -> "text/css"
                                assetPath.endsWith(".html") -> "text/html"
                                assetPath.endsWith(".json") -> "application/json"
                                else -> "application/octet-stream"
                            }
                            val response = WebResourceResponse(mimeType, "UTF-8", inputStream)
                            response.responseHeaders = mapOf(
                                "Access-Control-Allow-Origin" to "*",
                                "Access-Control-Allow-Methods" to "GET, OPTIONS",
                                "Access-Control-Allow-Headers" to "*"
                            )
                            return response
                        } catch (e: Exception) {
                            Log.e("CrestWebView", "Failed to intercept asset: $assetPath", e)
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }
            }

            setOnTouchListener { v, event ->
                if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                    currentOnEditorFocus()
                    if (!v.hasFocus()) {
                        v.requestFocus()
                    }
                }
                v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }

            loadUrl("file:///android_asset/editor/index.html")
            onWebViewCreated(this)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webView.stopLoading()
        }
    }

    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer(),
        factory = { webView }
    )
}

/**
 * Lays out editor, terminal and bottom bar (extra keys + status bar) in one pass.
 * Insets are read only in the measure phase, so keyboard animation never recomposes.
 *
 * During active keyboard sliding, the WebView measurement is frozen at resting height
 * so the browser engine never reflows intermediate frames, allowing the Extra Keys Bar
 * and Terminal to glide at a locked 60/120 FPS.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkspaceLayout(
    showTerminal: Boolean,
    terminalFocused: Boolean,
    modifier: Modifier = Modifier,
    editor: @Composable () -> Unit,
    terminal: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit
) {
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    val imeTarget = WindowInsets.imeAnimationTarget
    val imeSource = WindowInsets.imeAnimationSource
    Layout(
        modifier = modifier,
        content = {
            Box(Modifier.layoutId("editor")) { editor() }
            if (showTerminal) Box(Modifier.layoutId("terminal")) { terminal() }
            Box(Modifier.layoutId("bar")) { bottomBar() }
        }
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val loose = Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = h)

        val imePx = ime.getBottom(this)
        val navPx = nav.getBottom(this)
        val targetPx = imeTarget.getBottom(this)
        val sourcePx = imeSource.getBottom(this)
        val isAnimating = targetPx != sourcePx
        val keyboardOpen = imePx > navPx

        val bar = measurables.first { it.layoutId == "bar" }.measure(loose)

        // Live animated positions (60/120 FPS smooth hardware tracking)
        val barY = h - (if (keyboardOpen) imePx else navPx) - bar.height
        val normalTop = h - navPx - bar.height // bar top when keyboard is closed

        // Settled target geometry to avoid re-measuring WebView during continuous animation frames:
        val targetKeyboardOpen = targetPx > navPx
        val targetBarY = h - (if (targetKeyboardOpen) targetPx else navPx) - bar.height

        val maxTermH = (if (terminalFocused && targetKeyboardOpen) targetBarY else normalTop).coerceAtLeast(0)
        val termConstraints = Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = maxTermH)
        val term = measurables.firstOrNull { it.layoutId == "terminal" }?.measure(termConstraints)

        val termY = term?.let {
            val y = if (terminalFocused && keyboardOpen) barY - it.height
            else normalTop - it.height
            y.coerceAtLeast(0)
        }

        val targetTermY = term?.let {
            val y = if (terminalFocused && targetKeyboardOpen) targetBarY - it.height
            else normalTop - it.height
            y.coerceAtLeast(0)
        }
        val settledEditorH = (if (targetTermY == null) targetBarY else minOf(targetBarY, targetTermY)).coerceAtLeast(0)

        // During keyboard sliding (isAnimating), freeze editor height at resting/settled height
        // so WebView isn't forced to perform DOM reflow on every frame:
        val editorH = if (isAnimating && targetPx > sourcePx) {
            // Opening: keep editor at resting height so extra keys bar glides smoothly over it at 120 FPS
            (normalTop - (if (!terminalFocused && term != null) term.height else 0)).coerceAtLeast(0)
        } else {
            // Settled or Closing: use target settled height
            settledEditorH
        }

        val ed = measurables.first { it.layoutId == "editor" }
            .measure(Constraints.fixed(w, editorH))

        layout(w, h) {
            ed.place(0, 0)
            if (term != null && termY != null) term.place(0, termY)
            bar.place(0, barY)
        }
    }
}
