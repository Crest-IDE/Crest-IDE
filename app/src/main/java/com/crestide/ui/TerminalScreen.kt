package com.crestide.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.crestide.core.platform.KeyboardHelper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.crestide.icons.CrestIcons
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.crestide.runtime.NativeTerminalClient
import com.crestide.runtime.RootfsManager
import com.crestide.runtime.TerminalService
import com.crestide.runtime.TerminalSessionManager
import com.crestide.ui.components.DividerGrabPill
import com.crestide.ui.theme.LocalCrestColors

/**
 * Where a terminal instance is hosted. [PANEL] is the existing VS Code-style
 * bottom dock (split-screen, resizable, maximizable). [TAB] fills an editor
 * pane as one of its tabs.
 *
 * The two presentations are INDEPENDENT terminal instances, not two views
 * of one terminal: each `TerminalScreen` binds to exactly one
 * [sessionInstanceId] in `TerminalSessionManager` and owns its session,
 * client, view binding, header status and lifecycle. The panel terminal
 * stays in the panel with its session when a tab terminal is created, and
 * vice versa.
 */
enum class TerminalPresentation { PANEL, TAB }

/**
 * Whether this presentation shows the terminal's internal header bar
 * (title/status dot, restart, clear, keyboard, maximize, close).
 *
 * - [TerminalPresentation.PANEL]: yes — the existing split-panel header is
 *   preserved exactly (it just has no overflow/ellipsis button; "Open
 *   Terminal in Tab" lives in the app top-bar menu instead).
 * - [TerminalPresentation.TAB]: no header at all — the editor tab bar is
 *   the tab's header (title + close), and the terminal content fills the
 *   whole pane area.
 */
fun TerminalPresentation.showsInternalHeader(): Boolean =
    this == TerminalPresentation.PANEL

/** Process-lifetime guard so panel + tab terminals never prompt for notifications twice. */
private var hasRequestedNotificationPermission = false

/**
 * Exact VS Code Integrated Terminal Panel (Bottom Docked Overlay).
 * Features:
 * - Default 40% height matching VS Code (preferredHeight = 0.4)
 * - Draggable top splitter handle to resize panel smoothly
 * - Double-tap splitter or click Maximize (^) for full-screen view
 * - Clean VS Code Panel Header with active tab bar & action buttons
 * - Persistent Void Linux shell session in background
 *
 * With [TerminalPresentation.TAB] only the body fills its editor pane: no
 * splitter, no fractional height, and NO internal header at all (see
 * [showsInternalHeader]) — the editor tab bar titles/closes the tab. The
 * panel header is preserved in [TerminalPresentation.PANEL], minus any
 * overflow button: creating a terminal tab is an app top-bar menu action
 * (`CrestTopBar`), never an entry in this header.
 *
 * [onTerminalFocus] reports this instance's id so the host can route
 * extra-keys/keyboard input to this instance rather than the other one.
 */
@Composable
fun TerminalScreen(
    onClose: () -> Unit,
    initialPath: String? = null,
    totalContainerHeight: Dp = 600.dp,
    isMaximized: Boolean = false,
    onMaximizeChange: (Boolean) -> Unit = {},
    onTerminalFocus: (String) -> Unit = {},
    presentation: TerminalPresentation = TerminalPresentation.PANEL,
    sessionInstanceId: String = TerminalSessionManager.PANEL_INSTANCE_ID,
    terminalFontSizePx: Int,
    modifier: Modifier = Modifier
) {
    val isTabPresentation = presentation == TerminalPresentation.TAB
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    val currentOnTerminalFocus by androidx.compose.runtime.rememberUpdatedState(onTerminalFocus)
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var statusText by remember { mutableStateOf("Initializing...") }
    // This instance's session/client only — never another terminal's.
    var currentSession by remember { mutableStateOf(TerminalSessionManager.sessionFor(sessionInstanceId)?.takeIf { it.isRunning }) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }
    var clientRef by remember { mutableStateOf(TerminalSessionManager.clientFor(sessionInstanceId)) }

    val rootfsManager = remember { RootfsManager(context) }

    // State for VS Code Splitter & Maximize
    var panelHeightFraction by remember { mutableFloatStateOf(0.40f) } // Exact VS Code 40% default!
    var isSplitterDragging by remember { mutableStateOf(false) }
    val minHeight = 77.dp // Exact VS Code 77px min height
    val density = LocalDensity.current
    val totalHeightPx = with(density) { totalContainerHeight.toPx() }

    val currentPanelHeight = if (isMaximized) {
        totalContainerHeight
    } else {
        (totalContainerHeight * panelHeightFraction).coerceIn(minHeight, totalContainerHeight)
    }

    fun postStatus(status: String) {
        mainHandler.post {
            statusText = status
        }
    }

    fun showKeyboard() {
        currentOnTerminalFocus(sessionInstanceId)
        terminalViewRef?.let { view ->
            KeyboardHelper.show(view)
        }
    }

    fun hideKeyboard() {
        keyboardController?.hide()
        terminalViewRef?.let { view ->
            KeyboardHelper.hide(view)
        } ?: run {
            (context as? android.app.Activity)?.currentFocus?.let { view ->
                KeyboardHelper.hide(view)
            }
        }
    }

    val handleClose = {
        hideKeyboard()
        onMaximizeChange(false)
        onClose()
    }

    BackHandler {
        if (!isTabPresentation && isMaximized) {
            onMaximizeChange(false)
        } else {
            handleClose()
        }
    }

    fun startTerminalService() {
        try {
            val serviceIntent = Intent(context, TerminalService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (_: Exception) {
            // Protect against background service start exception on UI launch
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            // The service (and its first notification post) may have started while
            // this dialog was up, when posting was still suppressed. Re-starting
            // it re-posts the notification now that permission is granted.
            startTerminalService()
        } else {
            // Denied: the terminal service still runs; its notification is simply
            // hidden from the shade (still visible via system task manager).
            Log.d("TerminalScreen", "POST_NOTIFICATIONS denied; service notification will be hidden")
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasRequestedNotificationPermission &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            hasRequestedNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        startTerminalService()
    }

    Column(
        modifier = if (isTabPresentation) {
            modifier
                .fillMaxSize()
                .background(colors.terminalBackground)
        } else {
            modifier
                .fillMaxWidth()
                .height(currentPanelHeight)
                .background(colors.terminalBackground)
        }
    ) {
        // =====================================================================
        // 1. VS Code Draggable Splitter Handle (Overlays top border)
        //    Panel mode only: a tab fills its pane, there is nothing to resize.
        // =====================================================================
        if (!isTabPresentation) Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .background(colors.background)
                .pointerInput(totalHeightPx) {
                    detectVerticalDragGestures(
                        onDragStart = { isSplitterDragging = true },
                        onDragCancel = { isSplitterDragging = false },
                        onDragEnd = {
                            isSplitterDragging = false
                            // VS Code Snapping Engine:
                            if (panelHeightFraction >= 0.80f) {
                                // Snap to Top: Maximize panel!
                                onMaximizeChange(true)
                            } else if (panelHeightFraction <= 0.20f) {
                                // Snap to Bottom: Close panel!
                                handleClose()
                            }
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            // Dragging UP (-dragAmount) expands the bottom panel
                            // Dragging DOWN (+dragAmount) shrinks the bottom panel
                            val deltaFraction = -dragAmount / totalHeightPx
                            if (isMaximized) {
                                onMaximizeChange(false)
                                panelHeightFraction = 0.79f
                            } else {
                                panelHeightFraction = (panelHeightFraction + deltaFraction).coerceIn(0.15f, 0.95f)
                            }
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            onMaximizeChange(!isMaximized)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            // 1px border line
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.rowDivider)
                    .align(Alignment.TopCenter)
            )
            // Subtle centered grab pill (brightens to the sash drag color while dragging)
            DividerGrabPill(
                color = if (isSplitterDragging) colors.sashHoverBorder
                else colors.editorGroupBorder
            )
        }

        // =====================================================================
        // 2. VS Code Panel Header Bar (30dp height)
        //    PANEL only (see showsInternalHeader): in TAB presentation there
        //    is no internal header — the editor tab bar is the tab's header
        //    and the body below fills the whole pane.
        // =====================================================================
        if (presentation.showsInternalHeader()) Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .background(colors.background)
                .border(width = 1.dp, color = colors.rowDivider)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // TERMINAL Active Tab
            Column(
                modifier = Modifier.fillMaxHeight(),
                verticalArrangement = Arrangement.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "TERMINAL",
                        color = colors.textActive,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                if (currentSession != null) colors.accentGreen
                                else colors.accentYellow
                            )
                    )
                }
                Box(
                    modifier = Modifier
                        .width(68.dp)
                        .height(2.dp)
                        .background(colors.accentPrimary)
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = if (currentSession != null) "1: bash" else statusText,
                fontSize = 11.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )

            Spacer(modifier = Modifier.weight(1f))

            // Action Buttons
            IconButton(
                onClick = {
                    currentSession = null
                    postStatus("Restarting Void Linux Session...")
                    // Restart this instance only.
                    TerminalSessionManager.restartSession(
                        instanceId = sessionInstanceId,
                        context = context,
                        initialPath = initialPath,
                        onStatusUpdate = { postStatus(it) },
                        onSessionReady = { session ->
                            mainHandler.post {
                                currentSession = session
                                clientRef = TerminalSessionManager.clientFor(sessionInstanceId)
                                terminalViewRef?.post {
                                    val client = TerminalSessionManager.clientFor(sessionInstanceId)
                                    if (client != null) {
                                        client.terminalView = terminalViewRef
                                        terminalViewRef?.setTerminalViewClient(client)
                                        terminalViewRef?.attachSession(session)
                                        terminalViewRef?.requestFocus()
                                        showKeyboard()
                                    }
                                }
                            }
                        }
                    )
                },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.Refresh,
                    contentDescription = "Restart Terminal",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }

            Spacer(modifier = Modifier.width(2.dp))

            IconButton(
                onClick = { currentSession?.write("clear\r") },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.ClearAll,
                    contentDescription = "Clear",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }

            Spacer(modifier = Modifier.width(2.dp))

            IconButton(
                onClick = { showKeyboard() },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.Keyboard,
                    contentDescription = "Show Keyboard",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }

            // Maximize is a panel-only affordance (this header only renders
            // in PANEL presentation — see showsInternalHeader).
            Spacer(modifier = Modifier.width(2.dp))

            IconButton(
                onClick = { onMaximizeChange(!isMaximized) },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = if (isMaximized) CrestIcons.ChevronDown else CrestIcons.ChevronUp,
                    contentDescription = if (isMaximized) "Restore Panel" else "Maximize Panel",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }

            Spacer(modifier = Modifier.width(2.dp))

            IconButton(
                onClick = handleClose,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.Close,
                    contentDescription = "Close Panel",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        // =====================================================================
        // 3. Terminal View Body
        // =====================================================================
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(colors.terminalBackground)
        ) {
            AndroidView(
                factory = { ctx ->
                    // If THIS instance's session already exists, reuse its current size
                    // (preserves pinch-zoom); otherwise start from the configured size.
                    val existingClientForSize = TerminalSessionManager.clientFor(sessionInstanceId)
                    val view = TerminalView(ctx, null).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setTextSize(existingClientForSize?.currentTextSize ?: terminalFontSizePx)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setOnTouchListener { v, event ->
                            if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                                currentOnTerminalFocus(sessionInstanceId)
                                if (!v.hasFocus()) v.requestFocus()
                            }
                            false
                        }
                    }
                    terminalViewRef = view

                    // If THIS instance's session already exists and is running, attach immediately.
                    val existingSession = TerminalSessionManager.sessionFor(sessionInstanceId)
                    val existingClient = TerminalSessionManager.clientFor(sessionInstanceId)
                    if (existingSession != null && existingSession.isRunning && existingClient != null) {
                        currentSession = existingSession
                        clientRef = existingClient
                        existingClient.terminalView = view
                        view.setTerminalViewClient(existingClient)
                        view.attachSession(existingSession)
                        view.requestFocus()
                    }

                    TerminalSessionManager.getOrCreateSession(
                        instanceId = sessionInstanceId,
                        context = ctx,
                        initialPath = initialPath,
                        terminalFontSizePx = terminalFontSizePx,
                        onStatusUpdate = { status ->
                            postStatus(status)
                        },
                        onSessionReady = { session ->
                            mainHandler.post {
                                currentSession = session
                                val client = TerminalSessionManager.clientFor(sessionInstanceId)
                                clientRef = client
                                if (client == null) {
                                    android.util.Log.e(
                                        "TerminalScreen",
                                        "Cannot attach terminal session: TerminalViewClient is null"
                                    )
                                    postStatus("Terminal Client Initialization Failed")
                                    return@post
                                }

                                client.terminalView = view
                                view.setTerminalViewClient(client)
                                view.attachSession(session)

                                view.requestFocus()
                                showKeyboard()
                            }
                        }
                    )

                    view
                },
                modifier = Modifier.fillMaxSize()
            )

            if (currentSession == null) {
                androidx.compose.material3.LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .align(Alignment.TopCenter),
                    color = colors.accentPrimary,
                    trackColor = colors.terminalBackground
                )
            }
        }
    }

    CrestSuDialog(clientRef)

    DisposableEffect(Unit) {
        onDispose {
            hideKeyboard()
        }
    }
}
