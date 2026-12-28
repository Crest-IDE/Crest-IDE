package com.crestide

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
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
import com.crestide.editor.EditorSurfaceLifecycle
import com.crestide.editor.MythicBridge
import com.crestide.runtime.RootfsManager
import com.crestide.runtime.TerminalSessionManager
import com.crestide.ui.EditorPaneState
import com.crestide.ui.ExitConfirmation
import com.crestide.ui.AdoptionPlan
import com.crestide.ui.PaneKeyRouting
import com.crestide.ui.SplitSash
import com.crestide.ui.MainViewModel
import com.crestide.workspace.WorkspaceStateStore
import com.crestide.ui.TerminalPresentation
import com.crestide.ui.TerminalScreen
import com.crestide.ui.TerminalTabPlan
import com.crestide.ui.TerminalThemeColors
import com.crestide.ui.ExtensionsScreen
import com.crestide.ui.SettingsScreen
import com.crestide.ui.components.*
import com.crestide.ui.components.drawer.ExplorerViewOptionsMenu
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

enum class ActiveFocus { NONE, MYTHIC, TERMINAL }

/**
 * Warm-up status of the idle secondary editor surface (see
 * [MainActivity.SecondaryPrewarmSlot]). Drives when Split may reveal it.
 */
internal enum class SecondaryPrewarmState {
    /** Nothing warmed yet (or warming disabled). */
    IDLE,

    /** WebView created and loading the editor runtime. */
    BOOTING,

    /** Editor runtime signalled readiness; the instance may be adopted. */
    READY,

    /** Warm-up failed or timed out; Split falls back to lazy creation. */
    FAILED;

    companion object {
        /**
         * Status after a surface reports its WebView.
         *
         * A surface that was parked once already (it was promoted into a split and
         * later parked again) is still booted, so it stays [READY]; a fresh instance
         * starts [BOOTING] and waits for the runtime's readiness signal.
         */
        fun afterSurfaceCreated(alreadyReady: Boolean): SecondaryPrewarmState =
            if (alreadyReady) READY else BOOTING

        /**
         * Status after the warm-up watchdog fires. Only a surface that never reported
         * readiness is demoted: a booted one must not lose its warm instance.
         */
        fun afterWatchdog(current: SecondaryPrewarmState): SecondaryPrewarmState =
            if (current == BOOTING) FAILED else current

        /**
         * Whether the idle secondary surface should be pre-warmed, from the raw
         * `workbench.prewarmSecondaryPane` setting value. Absent or non-boolean values
         * fall back to [DEFAULT_ENABLED] (the historical always-warm behaviour).
         */
        fun isPrewarmEnabled(settingValue: Any?): Boolean =
            (settingValue as? Boolean) ?: DEFAULT_ENABLED

        const val DEFAULT_ENABLED: Boolean = true
    }
}

class MainActivity : ComponentActivity() {

    private lateinit var rootfsManager: RootfsManager
    private lateinit var settingsManager: SettingsManager

    /** The single workspace UI-state store instance for this process (created in onCreate). */
    private lateinit var workspaceStateStore: WorkspaceStateStore
    private var webView: WebView? = null
    /**
     * The live editor surface per pane id.
     *
     * Compose's `mutableStateMapOf` because it is written from one pane's effects and
     * read by another's (theme pushes, key routing, adoption). A plain map offered no
     * guarantee that a reader saw a registration that already happened, which made a
     * freshly reopened split intermittently route commands to the wrong pane.
     */
    private val paneWebViews = mutableStateMapOf<Int, WebView?>()
    private var onToggleCommandPalette: ((initialQuery: String) -> Unit)? = null

    /**
     * Native canvas colour for every editor surface. Kept current from the active
     * theme so the very first frame of a freshly created WebView (before the HTML
     * paints) is the theme background instead of the platform's black default.
     * Backed by snapshot state so a theme change recomposes and pushes the new
     * colour into CrestEditorScreen immediately (a plain field lagged until the
     * next unrelated recomposition).
     */
    private var editorBackgroundColor: Int by mutableIntStateOf(0xFF1E1E1E.toInt())

    /**
     * Idle pre-warmed secondary editor surface.
     *
     * Set only while the app is *not* split: a single, invisible WebView that keeps
     * the composition slot the split will later move it into, so activating Split
     * does not have to boot the editor engine. It is parked off-screen (zero alpha,
     * not drawn) and has never been registered as a pane.
     *
     * The slot holds the composable's callbacks, the observable warm-up status and
     * the warmed instance once (and only once) ready.
     */
    private class SecondaryPrewarmSlot {
        /** Created-callback published by the parked surface; the warm instance lands here. */
        var onWebViewCreated: ((WebView) -> Unit)? = null

        /** The parked instance, set/cleared by the surface that owns it. Never a pane yet. */
        var webView: WebView? = null

        /** Warm-up status of that instance (written from the UI thread only). */
        var state: SecondaryPrewarmState = SecondaryPrewarmState.IDLE

        /** True once the runtime signalled readiness for [webView]. */
        @Volatile
        var ready: Boolean = false

        /** Instance [startBoot] already ran for, so settings are never applied twice. */
        private var bootedFor: WebView? = null

        /**
         * Applies the settings a normal pane receives on creation. Never makes the
         * instance the active WebView.
         *
         * Deliberately does *not* push document content. The editor runtime treats
         * both `openFile` and `syncExternalContent` as "this surface now shows that
         * file", so seeding a hidden surface left it claiming a buffer that was never
         * painted — and the split pane then came up blank.
         */
        fun startBoot(settingsManager: SettingsManager) {
            val wv = webView ?: return
            if (bootedFor === wv) return
            bootedFor = wv
            runCatching { MythicBridge.applySettings(wv, settingsManager.getEffectiveSettingsJsonObject()) }
        }

        /** Drops a destroyed instance so it is never adopted or booted again. */
        fun forget(destroyed: WebView) {
            if (webView === destroyed) webView = null
            if (bootedFor === destroyed) bootedFor = null
            ready = false
            state = SecondaryPrewarmState.IDLE
        }

        /** Clears all parked state (used when the Activity tears the slot down). */
        fun forgetAll() {
            onWebViewCreated = null
            webView = null
            bootedFor = null
            ready = false
            state = SecondaryPrewarmState.IDLE
        }

        /** True when the warm instance may be handed to the split pane right now. */
        val isAdoptable: Boolean
            get() = webView != null && ready && state == SecondaryPrewarmState.READY

        /**
         * The warmed instance, but only once its runtime signalled readiness. Anything
         * else (still booting, failed, watchdog expired) returns null so the caller
         * falls back to creating the pane lazily.
         */
        fun warmWebView(): WebView? = if (isAdoptable) webView else null
    }

    /**
     * Placeholder handed to the parked surface: it needs the pane id its live
     * counterpart will use, but no pane state exists yet (Split creates it).
     */
    private val secondaryParkedPane = EditorPaneState(id = 1)
    private val secondaryPrewarm = SecondaryPrewarmSlot()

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
        // The parked pre-warm surface is never a pane, so it has no registry entry.
        // Tear it down explicitly here; the guarded path keeps this idempotent with
        // any disposal that already ran during composition teardown.
        secondaryPrewarm.webView?.let { com.crestide.editor.EditorSurfaceLifecycle.destroy(it) }
        secondaryPrewarm.forgetAll()
        webView = null
    }

    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        rootfsManager = RootfsManager(this)
        settingsManager = SettingsManager(applicationContext)
        workspaceStateStore = WorkspaceStateStore(applicationContext)

        // Pre-warm workspace loading immediately on app launch so file tree is ready before Compose renders.
        // Restoration MUST run before loadWorkspace(): its auto-open step checks
        // for existing tabs, and persistence collectors start inside restore.
        val initialViewModel = androidx.lifecycle.ViewModelProvider(this)[MainViewModel::class.java]
        initialViewModel.initWorkspaceState(
            workspaceStateStore,
            WorkspaceManager.getWorkspaceDir(applicationContext)
        )
        initialViewModel.initAutoSave(settingsManager)
        initialViewModel.loadWorkspace(applicationContext)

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
            // Configured terminal font size (sp) converted to px exactly once for the
            // whole tree; new sessions capture it, existing sessions keep their own size.
            val terminalFontSizePx = (
                ((settingsMap[SettingsManager.KEY_TERMINAL_FONT_SIZE] as? Int) ?: 13)
                    .coerceIn(8, 28) *
                    context.resources.displayMetrics.density
                ).roundToInt()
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

            // Secondary editor surface pre-warm (see SecondaryPrewarmSlot). Off skips
            // the idle WebView entirely; Split then creates its pane lazily. Defaults
            // to true, matching the historical behaviour.
            val prewarmEnabled = SecondaryPrewarmState.isPrewarmEnabled(
                settingsMap[SettingsManager.KEY_EDITOR_PREWARM_SECONDARY]
            )

            // Window visibility preferences (Window category). Both only *remove* chrome
            // that Crest itself draws (the Termux extra keys toolbar and Crest's own
            // workbench status bar), so the existing geometry stays authoritative:
            // WorkspaceLayout measures the real bottom bar height and reads the real
            // insets, and the Android system bars are untouched.
            val hideExtraKeys = settingsMap[SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS] as? Boolean ?: false
            val hideEditorStatusBar = settingsMap[SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR] as? Boolean ?: false

            // Always paint new editor surfaces in the active theme's background.
            SideEffect {
                val background = activeTheme.colors.background.toArgb()
                if (editorBackgroundColor != background) {
                    editorBackgroundColor = background
                }
            }

            val panes by viewModel.panes.collectAsState()

            // Live OSC titles by terminal instance id; tab strips resolve
            // each terminal tab's label from it (fallback: "Terminal").
            val terminalTabTitles by TerminalSessionManager.sessionTitles.collectAsState()

            // Only re-push theme tokens when the theme itself changes. Newly created
            // panes receive them from their bridge's onEditorReady callback, so keying
            // this on `panes` only added bridge traffic on every tab/split change.
            LaunchedEffect(activeTheme, paneWebViews.size) {
                // Live preview changes the theme on every arrow key and each push costs
                // a JS eval per pane, so settle briefly first. A new preview cancels
                // this effect, which keeps the WebView tone in step with the Compose UI.
                kotlinx.coroutines.delay(40)
                val cssVars = activeTheme.mythicCssVarsJson()
                // `paneWebViews.size` is part of the key: a surface that only becomes a
                // pane *after* the theme was last pushed (a split opening, or the warm
                // instance being adopted) booted with default tokens and kept them —
                // that is the "secondary pane shows the default theme" report.
                paneWebViews.values.filterNotNull().forEach { wv ->
                    MythicBridge.applyThemeCssVars(wv, cssVars)
                }
                // Same push for every terminal instance (panel + tabs): the
                // active theme's palette is written into the emulator color
                // scheme and live emulators redraw — sessions/views are not
                // recreated. Runs before any terminal exists on first launch,
                // so sessions created later inherit the active scheme.
                TerminalSessionManager.applyThemeColors(
                    TerminalThemeColors.fromCrestColors(activeTheme.colors)
                )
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
                    // Only a ready surface currently displaying this path may
                    // report an edit. A booting surface, or one whose buffer was
                    // just closed/cleared by a tab close, reporting "" is not an
                    // edit: broadcasting it would blank the other pane (and poison
                    // the canonical copy every later reopen restores from). A
                    // legitimately empty file reported by a ready, showing
                    // surface still passes.
                    val sourceSurface = paneWebViews[paneId]
                    if (path.isNotEmpty() &&
                        !viewModel.isSyncEcho(path, content) &&
                        !viewModel.isUntrustedBufferReport(path, content, sourceSurface)
                    ) {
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
                            // which must never be broadcast over a real buffer. The
                            // same applies once its buffer was closed/cleared:
                            // it is no longer displaying this path.
                            if (!MythicBridge.isEditorReady(wv)) return@launch
                            if (!viewModel.isBufferShowing(wv, path)) return@launch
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
                    // Nothing trustworthy to capture from a not-ready surface or
                    // one no longer displaying this path (e.g. its tab was just
                    // closed): run the action and keep the canonical copy intact.
                    if (path.isEmpty() || wv == null || !MythicBridge.isEditorReady(wv) ||
                        !viewModel.isBufferShowing(wv, path)
                    ) {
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
                    // Pane-targeted model operations resolve their surface here instead of
                    // falling back to whichever pane happens to be focused.
                    viewModel.webViewForPane = { id -> paneWebViews[id] }
                    viewModel.onContentSyncRequested = { path, content, sourcePaneId ->
                        viewModel.panes.value.forEach { paneState ->
                            if (paneState.id != sourcePaneId && paneState.tabs.any { it.id == path }) {
                                paneWebViews[paneState.id]?.let { target ->
                                    MythicBridge.syncExternalContent(target, path, content)
                                    viewModel.noteSettingsBufferDelivered(target, path, content)
                                }
                            }
                        }
                    }
                    onDispose {
                        viewModel.onContentSyncRequested = null
                        viewModel.webViewForPane = null
                    }
                }

                // Which terminal instance currently owns input when a terminal
                // is focused: the split-panel terminal or one pane's terminal
                // tab. Extra-keys/keyboard routing must target this instance
                // only — the two terminals coexist with separate sessions.
                var focusedTerminalInstanceId by remember {
                    mutableStateOf(TerminalSessionManager.PANEL_INSTANCE_ID)
                }
                val focusedTerminalClient: () -> com.crestide.runtime.NativeTerminalClient? = {
                    TerminalSessionManager.clientFor(focusedTerminalInstanceId)
                }

                val hideKeyboardForSidebar = {
                    keyboardController?.hide()
                    val focusedView = this@MainActivity.currentFocus ?: localView
                    KeyboardHelper.hide(focusedView)
                    focusManager.clearFocus()
                    webView?.clearFocus()
                    focusedTerminalClient()?.terminalView?.clearFocus()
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
                val explorerState by viewModel.explorerState.collectAsState()
                val workspaceTreeLoaded by viewModel.workspaceTreeLoaded.collectAsState()

                LaunchedEffect(activePaneId, panes) {
                    // Route to the *focused* pane only. The old `?: paneWebViews[0]`
                    // fallback meant that while the secondary pane's WebView was not
                    // registered yet, every key press and editor command was sent to
                    // pane 0 — the "arrow keys move the other pane's cursor" bug.
                    val activeWv = PaneKeyRouting.target(activePaneId) { paneWebViews[it] }
                    if (activeWv != null) {
                        webView = activeWv
                        MythicBridge.setActiveWebView(activeWv)
                    }
                }
                val showTerminal by viewModel.showTerminal.collectAsState()
                val showSettings by viewModel.showSettings.collectAsState()
                val showExtensions by viewModel.showExtensions.collectAsState()

                var showCommandPalette by remember { mutableStateOf(false) }
                var showThemePicker by remember { mutableStateOf(false) }
                var isTerminalMaximized by remember { mutableStateOf(false) }
                var commandPaletteInitialQuery by remember { mutableStateOf(">") }
                var currentLineCount by remember { mutableStateOf(1) }
                // Trigger bounds (window coordinates) for the Explorer View Options
                // menu. Non-null = menu open. The menu is rendered as a same-window
                // overlay at the root of this composition, above the drawer.
                var viewOptionsAnchor by remember { mutableStateOf<Rect?>(null) }

                // A captured anchor is only valid while the drawer is open. Close the
                // View Options menu as soon as the drawer starts closing (gesture,
                // command, or item selection) so a stale rectangle can never be reused.
                LaunchedEffect(drawerState.targetValue) {
                    if (drawerState.targetValue == DrawerValue.Closed) {
                        viewOptionsAnchor = null
                    }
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
                            viewModel.flushWorkspaceState()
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
                            MythicBridge.applySettings(paneZeroWv, settingsManager.getEffectiveSettingsJsonObject())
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
                                viewModel.noteSettingsBufferEdited(0)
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
                        it.setSettingsManager(settingsManager)
                        it.setModifierHandlers(
                            onConsumeOneShotModifiers = {
                                if (isCtrlActive && !isCtrlLocked) {
                                    isCtrlActive = false
                                    TerminalSessionManager.allClients().forEach { it.isCtrlActive = false }
                                }
                                if (isAltActive && !isAltLocked) {
                                    isAltActive = false
                                    TerminalSessionManager.allClients().forEach { it.isAltActive = false }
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
                        val settingsJson = settingsManager.getEffectiveSettingsJsonObject()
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

                // If the focused terminal-tab instance disappears without going
                // through a tab close (e.g. its split pane collapses), fall back
                // to the panel instance instead of routing input to a dead id.
                LaunchedEffect(panes, focusedTerminalInstanceId) {
                    if (focusedTerminalInstanceId != TerminalSessionManager.PANEL_INSTANCE_ID &&
                        panes.none { focusedTerminalInstanceId in it.terminalTabInstanceIds }
                    ) {
                        focusedTerminalInstanceId = TerminalSessionManager.PANEL_INSTANCE_ID
                        if (activeFocus == ActiveFocus.TERMINAL) {
                            activeFocus = ActiveFocus.MYTHIC
                        }
                    }
                }

                // Auto-save when editor loses focus (onFocusChange mode)
                LaunchedEffect(activeFocus) {
                    if (activeFocus != ActiveFocus.MYTHIC) {
                        viewModel.autoSaveActiveDirtyTab(context, webView)
                        viewModel.onEditorFocusLost()
                    }
                }

                // The soft keyboard follows the *Android view* focus, not our own
                // "active pane" bookkeeping. When the focused pane changes (a tab tap,
                // the pane's own onEditorFocus, or a split opening) hand real focus to
                // that pane's WebView; otherwise it keeps typing into the pane that was
                // focused last, which is how arrow keys landed in the primary editor
                // while the secondary one looked selected.
                LaunchedEffect(activePaneId, activeFocus) {
                    if (activeFocus != ActiveFocus.MYTHIC) return@LaunchedEffect
                    val target = PaneKeyRouting.target(activePaneId) { paneWebViews[it] }
                        ?: return@LaunchedEffect
                    if (!target.hasFocus()) {
                        target.requestFocus()
                    }
                }

                // Quick Controls panel visibility, hoisted here so the panel can be
                // rendered as a root-level overlay above the whole workspace.
                var quickControlsExpanded by rememberSaveable { mutableStateOf(false) }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // While the View Options menu is open, consume Escape before
                        // Material3's drawer key handler can close the drawer. System
                        // Back is handled by the overlay's BackHandler.
                        .onPreviewKeyEvent { event ->
                            if (viewOptionsAnchor != null && event.key == Key.Escape) {
                                // Close on key-up, matching the drawer's own trigger, and
                                // consume down as well so nothing else reacts to it.
                                if (event.type == KeyEventType.KeyUp) {
                                    viewOptionsAnchor = null
                                }
                                true
                            } else {
                                false
                            }
                        }
                ) {
                    ModalNavigationDrawer(
                        drawerState = drawerState,
                        gesturesEnabled = drawerState.isOpen,
                    drawerContent = {
                        ModalDrawerSheet(
                            drawerContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                            drawerShape = androidx.compose.ui.graphics.RectangleShape
                        ) {
                            CrestFileDrawer(
                                settingsManager = settingsManager,
                                projectName = workspaceDir.name,
                                fileList = fileTreeItems,
                                openTabs = openTabs,
                                activeTabId = activeTabId,
                                workspaceDir = workspaceDir,
                                fileClipboard = fileClipboard,
                                explorerState = explorerState,
                                workspaceTreeLoaded = workspaceTreeLoaded,
                                onExplorerStateChange = { transform ->
                                    viewModel.updateExplorerState(transform)
                                },
                                onTreeScrollChanged = { index, offset ->
                                    viewModel.updateTreeScroll(index, offset)
                                },
                                onConsumeTreeScrollRestore = { inlineActive ->
                                    viewModel.consumeTreeScrollRestore(inlineActive)
                                },
                                onViewOptionsOpen = { anchor ->
                                    viewOptionsAnchor = anchor
                                },
                                viewOptionsOpen = viewOptionsAnchor != null,
                                onFileSelect = { item ->
                                    scope.launch {
                                        drawerState.close()
                                        if (!item.isDirectory) {
                                            activeFocus = ActiveFocus.MYTHIC
                                            viewModel.openFile(File(item.path), webView)
                                        }
                                    }
                                },
                                onSymbolSelect = { symbol ->
                                    scope.launch {
                                        drawerState.close()
                                    }
                                    activeFocus = ActiveFocus.MYTHIC
                                    MythicBridge.revealLine(webView, symbol.line, symbol.column)
                                },
                                onMatchSelect = { path, line, col ->
                                    scope.launch {
                                        drawerState.close()
                                    }
                                    activeFocus = ActiveFocus.MYTHIC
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
                                        // Existing Terminal button behaviour: show the split
                                        // PANEL terminal (its own session). Terminal tabs in
                                        // panes are separate instances and stay untouched.
                                        viewModel.setShowTerminal(true)
                                        focusedTerminalInstanceId = TerminalSessionManager.PANEL_INSTANCE_ID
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
                                // Focused pane's displayed surface, from the same pane state the
                                // title below already reads: a terminal tab showing in the
                                // focused pane makes editor Undo/Redo inapplicable (the editor
                                // surface stays composed underneath, so pane routing alone
                                // would still undo the hidden editor). Recomputed on every
                                // recomposition, so Editor <-> Terminal switches apply at once.
                                val isActiveTerminalTab = panes.firstOrNull { it.id == activePaneId }
                                    ?.let { TerminalTabPlan.isTabShowing(it) } == true
                                CrestTopBar(
                                    projectName = "workspace / " + (
                                        if (isActiveTerminalTab) {
                                            TerminalTabPlan.TERMINAL_TAB_TITLE
                                        } else {
                                            openTabs.find { it.id == activeTabId }?.title ?: ""
                                        }
                                    ),
                                    undoRedoEnabled = !isActiveTerminalTab,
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
                                    // The top bar is outside both panes, so it must resolve the
                                    // focused pane's surface; the captured `webView` can lag one
                                    // recomposition behind a focus change (saving/undoing the other
                                    // pane was the visible symptom).
                                    onSaveClick = {
                                        viewModel.requestSave(
                                            context,
                                            PaneKeyRouting.target(activePaneId) { paneWebViews[it] } ?: webView
                                        )
                                    },
                                    onUndoClick = {
                                        // Terminal tab active in the focused pane: editor
                                        // Undo must never dispatch (terminals have no
                                        // Undo/Redo; the buttons are disabled too).
                                        if (!isActiveTerminalTab) {
                                            MythicBridge.undo(
                                                PaneKeyRouting.target(activePaneId) { paneWebViews[it] } ?: webView
                                            )
                                        }
                                    },
                                    onRedoClick = {
                                        if (!isActiveTerminalTab) {
                                            MythicBridge.redo(
                                                PaneKeyRouting.target(activePaneId) { paneWebViews[it] } ?: webView
                                            )
                                        }
                                    },
                                    onExtensionsClick = {
                                        viewModel.setShowExtensions(true)
                                    },
                                    onSettingsClick = {
                                        viewModel.setShowSettings(true)
                                    },
                                    // Top-bar three-dot menu: creates a NEW independent
                                    // terminal tab (own session) in the active editor
                                    // pane. The split-panel terminal is untouched.
                                    onOpenTerminalInTabClick = {
                                        viewModel.openTerminalInTab()
                                    },
                                    // Cascading-menu entries backed by capabilities that
                                    // already exist: the settings JSON file, the theme
                                    // picker state, the ">" commands palette, registry
                                    // commands, and drawer side-bar views.
                                    onSettingsFileClick = {
                                        viewModel.openFile(
                                            settingsManager.getSettingsFile(),
                                            PaneKeyRouting.target(activePaneId) { paneWebViews[it] } ?: webView
                                        )
                                    },
                                    onSelectThemeClick = {
                                        showThemePicker = true
                                    },
                                    onCommandPaletteClick = {
                                        onToggleCommandPalette?.invoke(">")
                                    },
                                    onCommandClick = { commandId ->
                                        commandRegistry.getCommands().find { it.id == commandId }
                                            ?.let { commandRegistry.execute(it) }
                                    },
                                    onOpenSideBarView = { view ->
                                        if (drawerState.isClosed) {
                                            hideKeyboardForSidebar()
                                            scope.launch { drawerState.open() }
                                        }
                                        viewModel.updateExplorerState { it.copy(activeView = view) }
                                    },
                                    onOutlinePanelClick = {
                                        if (drawerState.isClosed) {
                                            hideKeyboardForSidebar()
                                            scope.launch { drawerState.open() }
                                        }
                                        viewModel.updateExplorerState {
                                            it.copy(
                                                activeView = SideBarView.EXPLORER,
                                                outlineVisible = true
                                            )
                                        }
                                    },
                                    onSearchClick = {
                                        onToggleCommandPalette?.invoke("")
                                    },
                                    onQuickControlsOpen = {
                                        quickControlsExpanded = true
                                    }
                                )
                                // Single-pane tab strip: hide the whole row (and the Split
                                // View button it carries) when nothing is open. Emptiness is
                                // judged on the *display* list (file tabs plus any terminal
                                // tab), so an open terminal tab always keeps its strip visible.
                                val activePaneForTabs = panes.firstOrNull { it.id == activePaneId }
                                val displayTabs = activePaneForTabs
                                    ?.let { TerminalTabPlan.displayTabs(it, terminalTabTitles) } ?: openTabs
                                if ((!showTerminal || !isTerminalMaximized) && panes.size == 1 &&
                                    displayTabs.isNotEmpty()
                                ) {
                                    CrestTabBar(
                                        // Display lists synthesize the terminal tab (if open in
                                        // this pane) alongside the file tabs; the pane's own
                                        // tabs/activeTabId stay file-only underneath.
                                        tabs = displayTabs,
                                        activeTabId = activePaneForTabs
                                            ?.let { TerminalTabPlan.displayActiveTabId(it) } ?: activeTabId,
                                        onTabSelect = { tabId ->
                                            if (TerminalTabPlan.isTerminalTabId(tabId)) {
                                                // Reveal this pane's terminal tab instance: the editor
                                                // surface below stays composed (buffer preserved) and
                                                // the tab re-attaches to ITS session. The split-panel
                                                // terminal, if visible, is a different instance.
                                                viewModel.activateTerminalTab(activePaneId, tabId)?.let {
                                                    focusedTerminalInstanceId = it
                                                }
                                                activeFocus = ActiveFocus.TERMINAL
                                            } else {
                                                activeFocus = ActiveFocus.MYTHIC
                                                // Flush the outgoing tab before switching so its live
                                                // buffer is captured even if the user switches fast.
                                                flushPaneContent(activePaneId) {
                                                    viewModel.openFile(File(tabId), webView, activePaneId)
                                                }
                                            }
                                        },
                                        onTabClose = { tabId ->
                                            if (TerminalTabPlan.isTerminalTabId(tabId)) {
                                                // Terminates only this tab instance's session (in the
                                                // ViewModel); the panel terminal is unaffected.
                                                val closedId = viewModel.closeTerminalTab(activePaneId, tabId)
                                                if (closedId != null &&
                                                    focusedTerminalInstanceId == closedId
                                                ) {
                                                    focusedTerminalInstanceId =
                                                        TerminalSessionManager.PANEL_INSTANCE_ID
                                                    activeFocus = ActiveFocus.MYTHIC
                                                }
                                            } else {
                                                viewModel.requestCloseTab(tabId, webView, activePaneId)
                                            }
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
                                    splitActive = panes.size > 1,
                                    // Only the lower (secondary) pane's focus lifts the split
                                    // editor above the keyboard (terminal-focused style). The
                                    // primary pane's focus - and side-by-side splits, where
                                    // neither pane is "lower" - keep the overlay behavior.
                                    splitPaneFocused = panes.size > 1 && activePaneId != 0 &&
                                        LocalConfiguration.current.screenWidthDp < 600,
                                    modifier = Modifier.fillMaxSize(),
                                    editor = {
                                        // Pane 0's editor is kept in movable content so that toggling
                                        // between single and split moves the existing WebView between
                                        // layouts instead of disposing it. Recreating it reloaded
                                        // index.html and showed a blank/black WebView until Mythic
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
                                                            activeFocus = ActiveFocus.MYTHIC
                                                        },
                                                        onWebViewDestroyed = { destroyed ->
                                                            // Unregister exactly this instance (rotation /
                                                            // teardown): its showing/loaded belief must not
                                                            // survive into a recreated surface.
                                                            if (paneWebViews[0] === destroyed) {
                                                                paneWebViews.remove(0)
                                                            }
                                                            viewModel.forgetSurface(destroyed)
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

                                        // --- Secondary editor surface (Option A) --------
                                        // Exactly one secondary WebView exists at any time: the pre-warmed surface and
                                        // the live split pane are the *same* composable, created once into this slot and
                                        // then moved by movable content (the pattern pane 0 uses above). In single mode
                                        // it is parked: created and booted, but never registered as a pane, never the
                                        // active WebView and never composited (zero alpha), so it costs no drawing.
                                        // Split moves the already booted instance on-screen instead of creating one; if
                                        // nothing is warm the same composable simply creates it there (lazy fallback).
                                        //
                                        // Everything below is per surface *instance*: the bridge, the WebView and the
                                        // boot flags are deliberately not keyed on the pane generation, because adopting
                                        // a parked surface must not dispose the warmed instance. A new split starts with
                                        // a disposed surface, which Compose recreates naturally.
                                        val secondaryPaneEditor = remember {
                                            movableContentOf<Boolean, EditorPaneState> { asLivePane, livePane ->
                                                val slot = secondaryPrewarm
                                                // Mode is part of the surface identity: the bridge below is keyed
                                                // on it, so parked callbacks can never report edits/saves after the
                                                // surface became the live pane (and vice versa).
                                                val isLive = asLivePane
                                                val paneId = livePane.id
                                                // Read inside the bridge callbacks, which are installed once on
                                                // the WebView's JS interface and therefore outlive this
                                                // composition: they must see the *current* mode, not the one the
                                                // surface was created with.
                                                val isLiveState = rememberUpdatedState(asLivePane)
                                                val paneIdState = rememberUpdatedState(livePane.id)

                                                var prewarmState by remember { mutableStateOf(SecondaryPrewarmState.IDLE) }
                                                var editorBooted by remember { mutableStateOf(false) }
                                                var bootContent by remember { mutableStateOf<String?>(null) }
                                                var ghostTimedOut by remember { mutableStateOf(false) }
                                                // The surface's WebView, in both modes. `onWebViewCreated` only
                                                // runs once (it lives in the WebView's own `remember`), so this is
                                                // the only reliable handle after the surface is moved onto screen.
                                                var surfaceWebView by remember { mutableStateOf<WebView?>(null) }

                                                // Deliberately remembers no keys: the JS interface
                                                // (`addJavascriptInterface`) is installed once, when the WebView
                                                // is created, so JS keeps calling *this* instance forever. Keying
                                                // the bridge on the mode meant parking -> live swapped in a bridge
                                                // the WebView never bound, which silently dropped saves, dirty
                                                // tracking and content sync for an adopted split pane.
                                                val paneBridge = remember {
                                                    MythicBridge(
                                                        context = context.applicationContext,
                                                        onReadyCallback = {
                                                            // Readiness is signalled last, after any queued file has been
                                                            // mounted into the buffer.
                                                            if (isLiveState.value) {
                                                                editorBooted = true
                                                                // A lazily created pane (no warm instance: watchdog
                                                                // expired, first split) boots the editor runtime with
                                                                // *default* settings/theme. Push the real ones, exactly
                                                                // like the parked surface's boot does.
                                                                surfaceWebView?.let { wv ->
                                                                    runCatching {
                                                                        MythicBridge.applySettings(
                                                                            wv,
                                                                            settingsManager.getEffectiveSettingsJsonObject()
                                                                        )
                                                                        MythicBridge.applyThemeCssVars(
                                                                            wv,
                                                                            extensionSystem.themeRegistry
                                                                                .resolve(currentThemeIdState.value)
                                                                                .mythicCssVarsJson()
                                                                        )
                                                                    }
                                                                }
                                                            } else {
                                                                // Mirrored on the (stable) slot: adoption is driven from
                                                                // outside this scope.
                                                                slot.ready = true
                                                                prewarmState = SecondaryPrewarmState.READY
                                                                // Booted and hidden: stop its animation/timer work until
                                                                // Split adopts it, so an idle warm surface costs no CPU.
                                                                slot.webView?.onPause()
                                                            }
                                                        },
                                                        onContentChangedCallback = { _ ->
                                                            // Only the live pane reports edits; the parked one must not.
                                                            if (isLiveState.value) {
                                                                val currentPaneId = paneIdState.value
                                                                if (viewModel.activePaneId.value == currentPaneId) {
                                                                    viewModel.markActiveTabModified(true, currentPaneId)
                                                                    viewModel.noteSettingsBufferEdited(currentPaneId)
                                                                }
                                                                schedulePaneContentSync(currentPaneId)
                                                            }
                                                        },
                                                        onSaveRequestedCallback = { content ->
                                                            if (isLiveState.value) {
                                                                val currentPaneId = paneIdState.value
                                                                val path = viewModel.panes.value
                                                                    .firstOrNull { it.id == currentPaneId }
                                                                    ?.activeTabId.orEmpty()
                                                                if (path.isNotEmpty()) {
                                                                    viewModel.saveContent(context, path, content, currentPaneId)
                                                                }
                                                            }
                                                        }
                                                    ).also {
                                                        it.setSettingsManager(settingsManager)
                                                    }
                                                }

                                                if (!isLive) {
                                                    // Published during composition: the editor below reports its WebView
                                                    // synchronously from its own `remember`, so a SideEffect would install
                                                    // this one composition too late.
                                                    slot.onWebViewCreated = { wv ->
                                                        // Republished by every (re)appearance of the parking slot, so
                                                        // adoption never holds an instance that was disposed and
                                                        // recreated in between.
                                                        slot.webView = wv
                                                        surfaceWebView = wv
                                                        // A surface parked after an earlier split is still booted: keep its
                                                        // readiness instead of demoting it (that would re-boot on Split).
                                                        val next = SecondaryPrewarmState.afterSurfaceCreated(slot.ready)
                                                        slot.state = next
                                                        prewarmState = next
                                                        viewModel.forgetAllPathsLoaded(wv)
                                                        // Background binding only: the parked surface must not steal the
                                                        // process-wide active WebView.
                                                        paneBridge.setWebView(wv, setActive = false)
                                                    }
                                                    // Warm-up watchdog: never leave Split waiting on a surface that cannot
                                                    // boot, it creates the editor live instead.
                                                    LaunchedEffect(Unit) {
                                                        kotlinx.coroutines.delay(8000)
                                                        prewarmState = SecondaryPrewarmState.afterWatchdog(prewarmState)
                                                    }
                                                    LaunchedEffect(prewarmState) {
                                                        slot.state = prewarmState
                                                    }
                                                }

                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .then(
                                                            if (isLive) Modifier
                                                            else Modifier.graphicsLayer {
                                                                // Parked, not drawn: zero alpha keeps the paused surface
                                                                // out of composition, so it costs no GPU time while idle.
                                                                alpha = 0f
                                                                translationX = -100_000f
                                                            }
                                                        )
                                                ) {
                                                    CrestEditorScreen(
                                                        onWebViewCreated = { wv ->
                                                            // A fresh surface has an empty buffer, so any loaded-path
                                                            // bookkeeping for it is stale.
                                                            viewModel.forgetAllPathsLoaded(wv)
                                                            surfaceWebView = wv
                                                            if (isLiveState.value) {
                                                                paneWebViews[paneId] = wv
                                                                if (viewModel.activePaneId.value == paneId) {
                                                                    webView = wv
                                                                    MythicBridge.setActiveWebView(wv)
                                                                }
                                                                // Binding the instance marks the bridge ready for JS,
                                                                // which flushes the file queued below instead of
                                                                // leaving it in `pendingOpenFiles` until the next
                                                                // `onEditorReady` (that only ever fires once).
                                                                paneBridge.setWebView(wv)
                                                                val path = livePane.activeTabId
                                                                if (path.isNotEmpty()) {
                                                                    bootContent = viewModel.cachedContent(path) ?: bootContent
                                                                    viewModel.openFile(File(path), wv, paneId)
                                                                }
                                                            } else {
                                                                // Hidden: never becomes the active WebView and never gets a
                                                                // pane registry entry.
                                                                slot.onWebViewCreated?.invoke(wv)
                                                                // Boot it exactly like a fresh pane would.
                                                                slot.startBoot(settingsManager)
                                                            }
                                                        },
                                                        bridge = paneBridge,
                                                        backgroundColor = editorBackgroundColor,
                                                        onEditorFocus = {
                                                            if (isLiveState.value) {
                                                                val currentPaneId = paneIdState.value
                                                                viewModel.setActivePane(currentPaneId)
                                                                paneWebViews[currentPaneId]?.let { focused ->
                                                                    webView = focused
                                                                    MythicBridge.setActiveWebView(focused)
                                                                }
                                                                activeFocus = ActiveFocus.MYTHIC
                                                            }
                                                        },
                                                        onWebViewDestroyed = { destroyed ->
                                                            // Exactly-once cleanup: the registry entry and the warm slot are
                                                            // dropped here, whichever mode this surface was in.
                                                            paneWebViews.entries
                                                                .filter { it.value === destroyed }
                                                                .forEach { paneWebViews.remove(it.key) }
                                                            if (slot.webView === destroyed) {
                                                                slot.forget(destroyed)
                                                            }
                                                            if (surfaceWebView === destroyed) {
                                                                surfaceWebView = null
                                                            }
                                                            viewModel.forgetSurface(destroyed)
                                                        }
                                                    )

                                                    if (isLive) {
                                                        // Re-register whenever the surface becomes the live pane.
                                                        //
                                                        // `onWebViewCreated` fires exactly once per WebView, so it
                                                        // cannot do this for a surface that was created while
                                                        // parked (the common case: pre-warmed) or that was already
                                                        // live before this composition. Without it, reopening a
                                                        // split left `paneWebViews[1]` empty, so nothing could
                                                        // open its file, sync its theme or route keys to it — the
                                                        // pane came up blank until the user tapped it.
                                                        LaunchedEffect(isLive, paneId) {
                                                            if (!isLive) return@LaunchedEffect
                                                            val wv = surfaceWebView ?: return@LaunchedEffect
                                                            paneWebViews[paneId] = wv
                                                            paneBridge.setWebView(wv)
                                                            if (viewModel.activePaneId.value == paneId) {
                                                                webView = wv
                                                                MythicBridge.setActiveWebView(wv)
                                                            }
                                                            // Only mount when this surface does not already hold
                                                            // the file. This is the blank-pane guard: remounting a
                                                            // surface that already shows the buffer resets it, and
                                                            // mounting one that was never re-created leaves it
                                                            // empty. `openFile` re-reads disk (or the dirty
                                                            // canonical copy) when the mount is genuinely needed.
                                                            val path = viewModel.panes.value
                                                                .firstOrNull { it.id == paneId }?.activeTabId.orEmpty()
                                                            if (AdoptionPlan.mustMountOnActivation(
                                                                    path,
                                                                    viewModel.isBufferShowing(wv, path)
                                                                )
                                                            ) {
                                                                viewModel.openFile(File(path), wv, paneId)
                                                            }
                                                        }

                                                        // Read from the model, never from the parameter: those
                                                        // two branches draw opaque placeholders over the editor,
                                                        // and acting on a stale pane value blanks the whole pane
                                                        // (the split "blank file" symptom).
                                                        val livePane = viewModel.panes.value
                                                            .firstOrNull { it.id == paneId }
                                                        val liveTabs = livePane?.tabs.orEmpty()
                                                        val liveTabShowing = livePane?.let {
                                                            TerminalTabPlan.isTabShowing(it)
                                                        } ?: false
                                                        // Adopted-while-warm surfaces need no ghost: their editor
                                                        // is already mounted and painted.
                                                        val editorReady = editorBooted || slot.isAdoptable
                                                        // Deliberately a plain `if`: the cover must exist on the
                                                        // very first frame and is removed only once the real
                                                        // editor is mounted beneath it.
                                                        if (liveTabs.isNotEmpty() && !editorReady && !ghostTimedOut) {
                                                            SplitSplashCover(
                                                                colors = colors,
                                                                seedContent = bootContent
                                                            )
                                                        }
                                                        // No placeholder while this pane's terminal tab is
                                                        // showing: the terminal (not the empty editor) is
                                                        // the pane's display. File-tab emptiness alone does
                                                        // not mean the pane displays nothing.
                                                        if (liveTabs.isEmpty() && !liveTabShowing) {
                                                            EmptyEditorPlaceholder(colors)
                                                        }
                                                    }
                                                }

                                                if (isLive) {
                                                    LaunchedEffect(Unit) {
                                                        ghostTimedOut = false
                                                        // Hard cap: a ghost must never outlive a slow or failed boot.
                                                        kotlinx.coroutines.delay(1500)
                                                        ghostTimedOut = true
                                                    }
                                                }
                                            }
                                        }

                                        // --- Adopt the pre-warmed instance on Split ----------
                                        // A warm surface is moved into the split layout by the very
                                        // same composable, so nothing needs re-registering except the
                                        // pane/active bookkeeping. Settings, theme tokens and the
                                        // canonical buffer are pushed here, before the layout reveals
                                        // the pane, so it never appears stale.
                                        val splitActive = panes.size > 1
                                        LaunchedEffect(splitActive) {
                                            if (!splitActive) {
                                                // Collapsed: the merged-in tabs now live in pane 0, and
                                                // the split surface is moved straight back into the
                                                // parking slot — it is *not* necessarily destroyed.
                                                //
                                                // Forgetting it here (as this used to) threw away a
                                                // perfectly warm, still-alive WebView and forced the
                                                // next Split to boot a new one, which is what made a
                                                // reopened split come up blank. Only
                                                // `onWebViewDestroyed` drops the instance now.
                                                return@LaunchedEffect
                                            }
                                            val pane = viewModel.panes.value.firstOrNull { it.id != 0 }
                                                ?: return@LaunchedEffect
                                            // A warm instance may land a few frames after the split
                                            // (the parked surface is disposed/moved while this effect
                                            // runs), so poll briefly instead of racing it.
                                            var polled: WebView? = secondaryPrewarm.warmWebView()
                                                ?.takeUnless { EditorSurfaceLifecycle.isDestroyed(it) }
                                            var attempt = 0
                                            while (polled == null && attempt < 20) {
                                                attempt++
                                                kotlinx.coroutines.delay(50)
                                                polled = secondaryPrewarm.warmWebView()
                                                    ?.takeUnless { EditorSurfaceLifecycle.isDestroyed(it) }
                                            }
                                            // Handle the instance the parking slot publishes a frame
                                            // later too: adoption used to miss it entirely and nothing
                                            // ever applied settings/theme to the pane that got it.
                                            var adopted = polled
                                            var waited = 0
                                            while (adopted == null && waited < 20) {
                                                waited++
                                                kotlinx.coroutines.delay(50)
                                                // Pane registration is the signal the live surface
                                                // published itself; do not require `ready` here, or a
                                                // warning-free but slow boot never receives the settings
                                                // and theme pushes and shows the default theme.
                                                adopted = (paneWebViews[pane.id] ?: secondaryPrewarm.webView)
                                                    ?.takeUnless { EditorSurfaceLifecycle.isDestroyed(it) }
                                            }
                                            if (adopted != null) {
                                                // Push everything a fresh pane would have been given,
                                                // *before* the layout shows it: settings, theme tokens and
                                                // the canonical buffer of the tab it displays.
                                                MythicBridge.applySettings(
                                                    adopted,
                                                    settingsManager.getEffectiveSettingsJsonObject()
                                                )
                                                val themeId = currentThemeIdState.value
                                                MythicBridge.applyThemeCssVars(
                                                    adopted,
                                                    extensionSystem.themeRegistry
                                                        .resolve(themeId).mythicCssVarsJson()
                                                )
                                                val path = pane.activeTabId
                                                val canonical = viewModel.cachedContent(path)
                                                when (
                                                    AdoptionPlan.plan(
                                                        path = path,
                                                        isBufferShowing = viewModel.isBufferShowing(adopted, path),
                                                        hasCanonicalContent = canonical != null
                                                    )
                                                ) {
                                                    AdoptionPlan.Step.Nothing -> Unit
                                                    // Already on this file: only make its buffer match the
                                                    // canonical one (never disk, that would drop unsaved
                                                    // edits made in pane 0).
                                                    AdoptionPlan.Step.SyncExistingBuffer -> {
                                                        MythicBridge.syncExternalContent(adopted, path, canonical!!)
                                                        viewModel.noteSettingsBufferDelivered(adopted, path, canonical!!)
                                                    }
                                                    // Showing something else, or nothing yet: mount the file
                                                    // properly instead of replacing a foreign buffer behind
                                                    // the editor's back.
                                                    AdoptionPlan.Step.OpenFile ->
                                                        viewModel.openFile(File(path), adopted, pane.id)
                                                }
                                                // Nothing is hidden any more: resume the runtime that
                                                // was idled while parked.
                                                adopted.onResume()
                                            }
                                            // The surface registers itself as the pane's WebView when it
                                            // is created (or adopted); this only makes sure commands are
                                            // routed to the pane the user just opened.
                                            (adopted ?: paneWebViews[pane.id])?.let { target ->
                                                paneWebViews[pane.id] = target
                                                // Only steal focus when the split really focuses this
                                                // pane. Blindly activating it here sent every key press
                                                // of a freshly opened split to the secondary pane even
                                                // when pane 0 kept the focus ring.
                                                if (viewModel.activePaneId.value == pane.id) {
                                                    webView = target
                                                    MythicBridge.setActiveWebView(target)
                                                }
                                            }
                                        }

                                        // Warming starts only once the app is actually visible: no editor
                                        // boot happens for a screen the user never sees. It is remembered
                                        // for the rest of this composition so a short background trip does
                                        // not throw the warmed instance away (destroying it is what makes
                                        // the next Split boot again).
                                        var hasBeenResumed by remember { mutableStateOf(false) }
                                        LaunchedEffect(lifecycleOwner) {
                                            lifecycleOwner.lifecycle.currentStateFlow.collect { state ->
                                                if (state.isAtLeast(Lifecycle.State.RESUMED)) {
                                                    hasBeenResumed = true
                                                }
                                            }
                                        }

                                        if (panes.size <= 1) {
                                            // Single mode: primary editor plus, parked beside it,
                                            // the idle secondary surface.
                                            Box(modifier = Modifier.fillMaxSize()) {
                                                val primaryPane = panes.firstOrNull()
                                                    ?: EditorPaneState(id = 0)
                                                primaryPaneEditor(
                                                    primaryPane,
                                                    // No placeholder while the terminal tab is the
                                                    // pane's active display (it overlays this editor).
                                                    !showTerminal && primaryPane.tabs.isEmpty() &&
                                                        !TerminalTabPlan.isTabShowing(primaryPane)
                                                )
                                                if (hasBeenResumed && prewarmEnabled &&
                                                    primaryPane.tabs.isNotEmpty()
                                                ) {
                                                    // The parked slot stays composed for as long as this
                                                    // layout is single-paned, so the warmed WebView is never
                                                    // destroyed by a terminal/settings overlay, by the
                                                    // Activity pausing, or by a recomposition. It is not
                                                    // drawn: the surface parks itself at zero alpha.
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .clearAndSetSemantics { }
                                                    ) {
                                                        secondaryPaneEditor(false, secondaryParkedPane)
                                                    }
                                                }
                                                // Terminal-as-tab: this pane's INDEPENDENT terminal
                                                // instance, overlaid on the still-composed editor
                                                // surface. It coexists with the split-panel terminal
                                                // (own session, below); switching tabs neither destroys
                                                // the editor buffer nor recreates this tab's session.
                                                if (TerminalTabPlan.isTabShowing(primaryPane)) {
                                                    val tabInstanceId = primaryPane.activeTerminalTabInstanceId!!
                                                    key(tabInstanceId) {
                                                        TerminalScreen(
                                                            presentation = TerminalPresentation.TAB,
                                                            sessionInstanceId = tabInstanceId,
                                                            terminalFontSizePx = terminalFontSizePx,
                                                            onClose = {
                                                                val closedId =
                                                                    viewModel.closeTerminalTab(primaryPane.id, tabInstanceId)
                                                                if (closedId != null &&
                                                                    focusedTerminalInstanceId == closedId
                                                                ) {
                                                                    focusedTerminalInstanceId =
                                                                        TerminalSessionManager.PANEL_INSTANCE_ID
                                                                    activeFocus = ActiveFocus.MYTHIC
                                                                }
                                                            },
                                                            initialPath = workspaceDir.absolutePath,
                                                            totalContainerHeight = totalContainerHeight,
                                                            isMaximized = false,
                                                            onMaximizeChange = {},
                                                            onTerminalFocus = { instanceId ->
                                                                focusedTerminalInstanceId = instanceId
                                                                activeFocus = ActiveFocus.TERMINAL
                                                            },
                                                            modifier = Modifier.fillMaxSize()
                                                        )
                                                    }
                                                }
                                            }
                                        } else {
                                            // A plain Box (not BoxWithConstraints) keeps pane 0's
                                            // movable editor inside the same composition as the
                                            // single-pane layout. BoxWithConstraints is a
                                            // SubcomposeLayout, and moving movable content across
                                            // that subcomposition boundary can drop its state.
                                            var splitAreaSize by remember { mutableStateOf(IntSize.Zero) }
                                            var splitFraction by remember { mutableStateOf(0.5f) }
                                            var isSashDragging by remember { mutableStateOf(false) }
                                            val density = LocalDensity.current
                                            val isSideBySide = LocalConfiguration.current.screenWidthDp >= 600
                                            // Read through State objects inside the gesture handler: keying
                                            // pointerInput on the measured size restarted the detector on the
                                            // first layout pass and cancelled every drag that just began.
                                            val totalAxisPxState = rememberUpdatedState(
                                                (if (isSideBySide) splitAreaSize.width else splitAreaSize.height)
                                                    .toFloat()
                                            )
                                            val minPanePx = with(density) { 140.dp.toPx() }
                                            // Settled keyboard state for pane allocation only:
                                            // WorkspaceLayout still owns every inset height
                                            // calculation. Reading the animation *target*
                                            // (not the live IME) through derivedStateOf flips
                                            // once per show/hide, so this subtree does not
                                            // recompose per keyboard-animation frame.
                                            val imeTargetInsets = WindowInsets.imeAnimationTarget
                                            val navBarInsets = WindowInsets.navigationBars
                                            val keyboardSettledOpen by remember(density, imeTargetInsets, navBarInsets) {
                                                derivedStateOf {
                                                    imeTargetInsets.getBottom(density) >
                                                        navBarInsets.getBottom(density)
                                                }
                                            }
                                            val focusedLowerExpanded =
                                                SplitSash.stackedAllocation(
                                                    isSideBySide = isSideBySide,
                                                    lowerPaneFocused = activePaneId == panes[1].id,
                                                    keyboardSettledOpen = keyboardSettledOpen,
                                                ) == SplitSash.StackedAllocation.FOCUSED_LOWER_EXPANDED

                                                @Composable
                                                fun RenderSplitPane(pane: com.crestide.ui.EditorPaneState, paneModifier: Modifier) {
                                                    val isPaneActive = pane.id == activePaneId
                                                    Column(
                                                        // No accent ring: VS Code separates groups with
                                                        // `editorGroup.border` on the sash and dims the
                                                        // unfocused group's tabs instead.
                                                        modifier = paneModifier
                                                            .background(colors.background)
                                                    ) {
                                                        CrestTabBar(
                                                            tabs = TerminalTabPlan.displayTabs(pane, terminalTabTitles),
                                                            activeTabId = TerminalTabPlan.displayActiveTabId(pane),
                                                            isFocused = isPaneActive,
                                                            onTabSelect = { tabId ->
                                                                if (TerminalTabPlan.isTerminalTabId(tabId)) {
                                                                    // Same contract as single-pane mode: reveal THIS
                                                                    // pane's terminal tab instance over its
                                                                    // still-composed editor. Other panes' tabs and
                                                                    // the panel terminal are separate instances.
                                                                    viewModel.activateTerminalTab(pane.id, tabId)?.let {
                                                                        focusedTerminalInstanceId = it
                                                                    }
                                                                    activeFocus = ActiveFocus.TERMINAL
                                                                } else {
                                                                    viewModel.setActivePane(pane.id)
                                                                    activeFocus = ActiveFocus.MYTHIC
                                                                    flushPaneContent(pane.id) {
                                                                        viewModel.openFile(File(tabId), paneWebViews[pane.id], pane.id)
                                                                    }
                                                                }
                                                            },
                                                            onTabClose = { tabId ->
                                                                if (TerminalTabPlan.isTerminalTabId(tabId)) {
                                                                    val closedId = viewModel.closeTerminalTab(pane.id, tabId)
                                                                    if (closedId != null &&
                                                                        focusedTerminalInstanceId == closedId
                                                                    ) {
                                                                        focusedTerminalInstanceId =
                                                                            TerminalSessionManager.PANEL_INSTANCE_ID
                                                                        activeFocus = ActiveFocus.MYTHIC
                                                                    }
                                                                } else {
                                                                    viewModel.requestCloseTab(tabId, paneWebViews[pane.id], pane.id)
                                                                }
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
                                                                primaryPaneEditor(
                                                                    pane,
                                                                    pane.tabs.isEmpty() &&
                                                                        !TerminalTabPlan.isTabShowing(pane)
                                                                )
                                                            } else {
                                                                // Same slot the parked surface lives in: when a
                                                                // warm instance exists it is moved here and
                                                                // already booted, otherwise it is created now.
                                                                secondaryPaneEditor(true, pane)
                                                            }
                                                            // Terminal-as-tab for this pane only (see the
                                                            // single-pane overlay): this pane's independent
                                                            // instance over its still-composed editor.
                                                            if (TerminalTabPlan.isTabShowing(pane)) {
                                                                val tabInstanceId = pane.activeTerminalTabInstanceId!!
                                                                key(tabInstanceId) {
                                                                    TerminalScreen(
                                                                        presentation = TerminalPresentation.TAB,
                                                                        sessionInstanceId = tabInstanceId,
                                                                        terminalFontSizePx = terminalFontSizePx,
                                                                        onClose = {
                                                                            val closedId =
                                                                                viewModel.closeTerminalTab(pane.id, tabInstanceId)
                                                                            if (closedId != null &&
                                                                                focusedTerminalInstanceId == closedId
                                                                            ) {
                                                                                focusedTerminalInstanceId =
                                                                                    TerminalSessionManager.PANEL_INSTANCE_ID
                                                                                activeFocus = ActiveFocus.MYTHIC
                                                                            }
                                                                        },
                                                                        initialPath = workspaceDir.absolutePath,
                                                                        totalContainerHeight = totalContainerHeight,
                                                                        isMaximized = false,
                                                                        onMaximizeChange = {},
                                                                        onTerminalFocus = { instanceId ->
                                                                            focusedTerminalInstanceId = instanceId
                                                                            activeFocus = ActiveFocus.TERMINAL
                                                                        },
                                                                        modifier = Modifier.fillMaxSize()
                                                                    )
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
                                                // VS Code's sash. It owns a real 12 dp slot *between* the
                                                // panes instead of being an invisible strip overlaid on
                                                // them: the editor panes are real Android WebViews, so an
                                                // overlay never received the touch at all — that was why
                                                // dragging the divider did nothing.
                                                val sashModifier = Modifier
                                                    .pointerInput(isSideBySide) {
                                                        var lastTapUpTime = 0L
                                                        awaitEachGesture {
                                                            val down = awaitFirstDown(requireUnconsumed = false)
                                                            val bounds = SplitSash.fractionBounds(
                                                                totalAxisPxState.value,
                                                                minPanePx
                                                            )
                                                            // Not measured yet: never start a drag that
                                                            // would be scaled by a 1 px axis.
                                                            if (bounds != null) {
                                                                val dragOrigin = down.position
                                                                var dragging = false
                                                                var up = false
                                                                while (!up) {
                                                                    val event = awaitPointerEvent()
                                                                    val change = event.changes.firstOrNull {
                                                                        it.id == down.id
                                                                    } ?: break
                                                                    if (change.changedToUpIgnoreConsumed()) {
                                                                        up = true
                                                                        continue
                                                                    }
                                                                    // Only the axis the sash moves along counts, so a
                                                                    // slightly diagonal finger still resizes.
                                                                    val delta = if (isSideBySide) {
                                                                        change.positionChange().x
                                                                    } else {
                                                                        change.positionChange().y
                                                                    }
                                                                    if (!dragging) {
                                                                        val travelled = if (isSideBySide) {
                                                                            kotlin.math.abs(change.position.x - dragOrigin.x)
                                                                        } else {
                                                                            kotlin.math.abs(change.position.y - dragOrigin.y)
                                                                        }
                                                                        if (travelled > viewConfiguration.touchSlop) {
                                                                            dragging = true
                                                                            isSashDragging = true
                                                                        }
                                                                    }
                                                                    if (dragging && delta != 0f) {
                                                                        change.consume()
                                                                        splitFraction = SplitSash.applyDrag(
                                                                            splitFraction,
                                                                            delta,
                                                                            totalAxisPxState.value,
                                                                            bounds
                                                                        )
                                                                    }
                                                                }
                                                                if (dragging) {
                                                                    isSashDragging = false
                                                                } else {
                                                                    // Double-tap resets 50/50, like VS Code.
                                                                    val now = System.currentTimeMillis()
                                                                    if (now - lastTapUpTime <= viewConfiguration.doubleTapTimeoutMillis) {
                                                                        splitFraction = SplitSash.RESET_FRACTION
                                                                        lastTapUpTime = 0L
                                                                    } else {
                                                                        lastTapUpTime = now
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }

                                                if (isSideBySide) {
                                                    Row(modifier = Modifier.fillMaxSize()) {
                                                        RenderSplitPane(
                                                            pane = panes[0],
                                                            paneModifier = Modifier.fillMaxHeight().weight(splitFraction)
                                                        )
                                                        SashSeam(
                                                            modifier = sashModifier,
                                                            thickness = Modifier.width(SplitSash.SASH_SIZE_DP.dp),
                                                            lineThickness = if (isSashDragging) 3.dp else 1.dp,
                                                            vertical = true,
                                                            color = if (isSashDragging) colors.sashHoverBorder
                                                            else colors.editorGroupBorder,
                                                            pillColor = if (isSashDragging) colors.sashHoverBorder
                                                            else colors.editorGroupBorder
                                                        )
                                                        RenderSplitPane(
                                                            pane = panes[1],
                                                            paneModifier = Modifier.fillMaxHeight().weight(1f - splitFraction)
                                                        )
                                                    }
                                                } else {
                                                    Column(modifier = Modifier.fillMaxSize()) {
                                                        RenderSplitPane(
                                                            pane = panes[0],
                                                            paneModifier = if (focusedLowerExpanded) {
                                                                // Keyboard open with the lower pane focused:
                                                                // the upper pane keeps only its tab bar
                                                                // (still tappable to refocus it) so the
                                                                // focused pane gets the full keyboard-safe
                                                                // height. splitFraction is not touched, so
                                                                // closing the keyboard restores the exact
                                                                // proportions the sash left behind.
                                                                Modifier.fillMaxWidth()
                                                                    .height(SplitSash.UNFOCUSED_TAB_BAR_ONLY_DP.dp)
                                                            } else {
                                                                Modifier.fillMaxWidth().weight(splitFraction)
                                                            }
                                                        )
                                                        SashSeam(
                                                            modifier = sashModifier,
                                                            thickness = Modifier.height(SplitSash.SASH_SIZE_DP.dp),
                                                            lineThickness = if (isSashDragging) 3.dp else 1.dp,
                                                            vertical = false,
                                                            color = if (isSashDragging) colors.sashHoverBorder
                                                            else colors.editorGroupBorder,
                                                            pillColor = if (isSashDragging) colors.sashHoverBorder
                                                            else colors.editorGroupBorder
                                                        )
                                                        RenderSplitPane(
                                                            pane = panes[1],
                                                            paneModifier = if (focusedLowerExpanded) {
                                                                Modifier.fillMaxWidth().weight(1f)
                                                            } else {
                                                                Modifier.fillMaxWidth().weight(1f - splitFraction)
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    terminal = {
                                        TerminalScreen(
                                            // The split-panel terminal instance. Its session/header
                                            // stay here regardless of terminal tabs in the panes.
                                            presentation = TerminalPresentation.PANEL,
                                            sessionInstanceId = TerminalSessionManager.PANEL_INSTANCE_ID,
                                            terminalFontSizePx = terminalFontSizePx,
                                            // No "Open Terminal in Tab" entry here by design: that
                                            // action lives in the app top-bar three-dot menu and
                                            // creates a separate tab instance/session.
                                            onClose = {
                                                // Hides only the panel; its session keeps running
                                                // (existing behaviour) and no tab instance is affected.
                                                isTerminalMaximized = false
                                                viewModel.setShowTerminal(false)
                                                activeFocus = ActiveFocus.MYTHIC
                                            },
                                            initialPath = workspaceDir.absolutePath,
                                            totalContainerHeight = totalContainerHeight,
                                            isMaximized = isTerminalMaximized,
                                            onMaximizeChange = { isTerminalMaximized = it },
                                            onTerminalFocus = { instanceId ->
                                                focusedTerminalInstanceId = instanceId
                                                activeFocus = ActiveFocus.TERMINAL
                                            }
                                        )
                                    },
                                    bottomBar = {
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                // Extra keys are a typing aid, not chrome: hiding them
                                // leaves the workbench status bar below untouched. The
                                // bar slot's height is measured by WorkspaceLayout, so
                                // dropping the toolbar here is all that the keyboard /
                                // terminal / split geometry needs to follow along.
                                if (!hideExtraKeys) {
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
                                        TerminalSessionManager.allClients().forEach { it.isCtrlActive = isCtrlActive }
                                        TerminalSessionManager.allClients().forEach { it.isCtrlLocked = isCtrlLocked }
                                        MythicBridge.setModifiers(webView, isCtrlActive, isAltActive)
                                    },
                                    onLockCtrl = {
                                        isCtrlActive = true
                                        isCtrlLocked = true
                                        TerminalSessionManager.allClients().forEach { it.isCtrlActive = true }
                                        TerminalSessionManager.allClients().forEach { it.isCtrlLocked = true }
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
                                        TerminalSessionManager.allClients().forEach { it.isAltActive = isAltActive }
                                        TerminalSessionManager.allClients().forEach { it.isAltLocked = isAltLocked }
                                        MythicBridge.setModifiers(webView, isCtrlActive, isAltActive)
                                    },
                                    onLockAlt = {
                                        isAltActive = true
                                        isAltLocked = true
                                        TerminalSessionManager.allClients().forEach { it.isAltActive = true }
                                        TerminalSessionManager.allClients().forEach { it.isAltLocked = true }
                                        MythicBridge.setModifiers(webView, isCtrlActive, true)
                                    },
                                    onToggleKeyboard = {
                                        val targetView = if (activeFocus == ActiveFocus.TERMINAL) {
                                            focusedTerminalClient()?.terminalView
                                        } else {
                                            webView
                                        }
                                        targetView?.let { view ->
                                            KeyboardHelper.toggle(view)
                                        }
                                    },
                                    onKeyClick = { key ->
                                        // The extra-keys toolbar sits outside both panes, so the
                                        // captured `webView` can lag behind the pane the user is
                                        // typing in (focus changes while a surface is still being
                                        // registered). Resolve the focused pane's surface first:
                                        // otherwise arrow keys landed in pane 0 and moved the
                                        // *primary* cursor while the secondary editor looked focused.
                                        val keyTarget = PaneKeyRouting.target(
                                            viewModel.activePaneId.value
                                        ) { id -> paneWebViews[id] }
                                            // Single-pane layouts keep their only surface in
                                            // `webView`; the split never falls back across panes.
                                            ?: webView
                                        val quickPickHandled = when (key) {
                                            "\u001b" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_ESCAPE)
                                            "\u001b[A" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_DPAD_UP)
                                            "\u001b[B" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                                            "\t" -> QuickPickNavBridge.dispatch(android.view.KeyEvent.KEYCODE_ENTER)
                                            else -> false
                                        }
                                        if (!quickPickHandled) {
                                            if (activeFocus == ActiveFocus.TERMINAL) {
                                                TerminalSessionManager.sessionFor(focusedTerminalInstanceId)?.write(key)
                                            } else {
                                                when (key) {
                                                    "\u001b" -> MythicBridge.handleKey(keyTarget, "ESCAPE", isCtrlActive, isAltActive)
                                                    "\t" -> MythicBridge.handleKey(keyTarget, "TAB", isCtrlActive, isAltActive)
                                                    "\u001b[1~" -> MythicBridge.handleKey(keyTarget, "HOME", isCtrlActive, isAltActive)
                                                    "\u001b[4~" -> MythicBridge.handleKey(keyTarget, "END", isCtrlActive, isAltActive)
                                                    "\u001b[5~" -> MythicBridge.handleKey(keyTarget, "PGUP", isCtrlActive, isAltActive)
                                                    "\u001b[6~" -> MythicBridge.handleKey(keyTarget, "PGDN", isCtrlActive, isAltActive)
                                                    "\u001b[A" -> MythicBridge.handleKey(keyTarget, "UP", isCtrlActive, isAltActive)
                                                    "\u001b[B" -> MythicBridge.handleKey(keyTarget, "DOWN", isCtrlActive, isAltActive)
                                                    "\u001b[C" -> MythicBridge.handleKey(keyTarget, "RIGHT", isCtrlActive, isAltActive)
                                                    "\u001b[D" -> MythicBridge.handleKey(keyTarget, "LEFT", isCtrlActive, isAltActive)
                                                    else -> {
                                                        if (isCtrlActive || isAltActive) {
                                                            MythicBridge.handleKey(keyTarget, key, isCtrlActive, isAltActive)
                                                        } else {
                                                            MythicBridge.typeText(keyTarget, key)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        // Deactivate single-tap (non-locked) modifiers after key action
                                        if (isCtrlActive && !isCtrlLocked) {
                                            isCtrlActive = false
                                            TerminalSessionManager.allClients().forEach { it.isCtrlActive = false }
                                        }
                                        if (isAltActive && !isAltLocked) {
                                            isAltActive = false
                                            TerminalSessionManager.allClients().forEach { it.isAltActive = false }
                                        }
                                        MythicBridge.setModifiers(keyTarget, isCtrlActive, isAltActive)
                                    }
                                )
                                }
                                // Crest's own workbench status bar (branch, Ln/Col,
                                // status info). Hiding it removes only chrome that
                                // Crest draws itself; WorkspaceLayout re-measures the
                                // bottom slot so keyboard/terminal geometry follows.
                                if (!hideEditorStatusBar) CrestStatusBar(
                                    language = activeLanguage
                                )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                // Explorer View Options: same-window overlay above the drawer. Its
                // full-window scrim consumes outside taps, so the editor, drawer rows
                // and the drawer scrim never see the dismissing gesture.
                viewOptionsAnchor?.let { anchor ->
                    ExplorerViewOptionsMenu(
                        anchorBounds = anchor,
                        activeFilesVisible = explorerState.activeFilesVisible,
                        outlineVisible = explorerState.outlineVisible,
                        onDismiss = { viewOptionsAnchor = null },
                        onToggleActiveFiles = {
                            viewOptionsAnchor = null
                            viewModel.updateExplorerState {
                                it.copy(activeFilesVisible = !it.activeFilesVisible)
                            }
                        },
                        onToggleOutline = {
                            viewOptionsAnchor = null
                            viewModel.updateExplorerState {
                                it.copy(outlineVisible = !it.outlineVisible)
                            }
                        }
                    )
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
                        },
                        extraKeysVisible = !hideExtraKeys,
                        editorStatusBarVisible = !hideEditorStatusBar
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
                        },
                        // The picker leaves the bottom bars tappable; reserve only the
                        // strips that are actually drawn (status bar unless
                        // window.hideStatusBar, plus extra keys unless
                        // window.hideExtraKeys).
                        extraKeysVisible = !hideExtraKeys,
                        editorStatusBarVisible = !hideEditorStatusBar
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

                // Double-back-to-exit. This root handler is registered last, so every
                // nested BackHandler above (drawer, settings, extensions, quick pick,
                // terminal, dialogs) claims Back first whenever it has something to
                // close; only a press nothing consumed reaches here, and the first one
                // warns instead of leaving the IDE.
                val exitConfirmation = remember { ExitConfirmation() }
                val activity = context as? android.app.Activity
                BackHandler {
                    if (exitConfirmation.onBackPress()) {
                        activity?.finish()
                    } else {
                        Toast.makeText(
                            context,
                            ExitConfirmation.MESSAGE,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                // Quick Controls: back dismisses the panel first. Registered after the
                // exit handler above so it takes precedence (BackHandler is LIFO).
                BackHandler(enabled = quickControlsExpanded) {
                    quickControlsExpanded = false
                }
                // Root-level overlay: drawn above the workspace and top bar, so opening
                // it never reflows the editor, terminal, keyboard or bottom bars.
                QuickControlsPanel(
                    visible = quickControlsExpanded,
                    onDismiss = { quickControlsExpanded = false }
                )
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

@Composable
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

/**
 * The split editor's draggable sash.
 *
 * It is a real sibling in the layout (inside the Row/Column between the two panes),
 * not an overlay: the panes host Android WebViews, which are real platform views and
 * consume touches before Compose's pointer input can see them, so an overlaid hit
 * strip silently received nothing.
 *
 * The visible line is thin (`editorGroup.border`); the surrounding slot is the finger
 * target. Nothing is drawn inside the slot, so the theme background shows through.
 */
@Composable
private fun SashSeam(
    modifier: Modifier,
    thickness: Modifier,
    lineThickness: androidx.compose.ui.unit.Dp,
    vertical: Boolean,
    color: androidx.compose.ui.graphics.Color,
    pillColor: androidx.compose.ui.graphics.Color
) {
    Box(
        modifier = modifier
            .then(thickness)
            .then(if (vertical) Modifier.fillMaxHeight() else Modifier.fillMaxWidth()),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .then(if (vertical) Modifier.fillMaxHeight().width(lineThickness)
                else Modifier.fillMaxWidth().height(lineThickness))
                .background(color)
        )
        // Center grab pill (touch affordance, same language as the terminal
        // splitter pill): draw-only, the sash slot's pointerInput still owns drags.
        DividerGrabPill(color = pillColor, vertical = vertical)
    }
}
