package com.crestide.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.activity.compose.BackHandler
import com.crestide.core.platform.KeyboardHelper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.crestide.ui.components.TermFlashDiag
import com.crestide.ui.theme.LocalCrestColors

/**
 * Exact VS Code Integrated Terminal Panel (Bottom Docked Overlay).
 * Features:
 * - Default 40% height matching VS Code (preferredHeight = 0.4)
 * - Draggable top splitter handle to resize panel smoothly
 * - Double-tap splitter or click Maximize (^) for full-screen view
 * - Clean VS Code Panel Header with active tab bar & action buttons
 * - Persistent Void Linux shell session in background
 */
@Composable
fun TerminalScreen(
    onClose: () -> Unit,
    initialPath: String? = null,
    totalContainerHeight: Dp = 600.dp,
    isMaximized: Boolean = false,
    onMaximizeChange: (Boolean) -> Unit = {},
    onTerminalFocus: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    val currentOnTerminalFocus by androidx.compose.runtime.rememberUpdatedState(onTerminalFocus)
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var statusText by remember { mutableStateOf("Initializing...") }
    var currentSession by remember { mutableStateOf(TerminalSessionManager.activeSession?.takeIf { it.isRunning }) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }
    var clientRef by remember { mutableStateOf(TerminalSessionManager.activeClient) }

    val rootfsManager = remember { RootfsManager(context) }

    // State for VS Code Splitter & Maximize
    var panelHeightFraction by remember { mutableFloatStateOf(0.40f) } // Exact VS Code 40% default!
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
        currentOnTerminalFocus()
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
        if (isMaximized) {
            onMaximizeChange(false)
        } else {
            handleClose()
        }
    }

    LaunchedEffect(Unit) {
        try {
            val serviceIntent = Intent(context, TerminalService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                androidx.core.content.ContextCompat.startForegroundService(context, serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (_: Exception) {
            // Protect against background service start exception on UI launch
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(currentPanelHeight)
            .background(Color(0xFF0F172A))
    ) {
        // =====================================================================
        // 1. VS Code Draggable Splitter Handle (Overlays top border)
        // =====================================================================
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .background(colors.background)
                .pointerInput(totalHeightPx) {
                    detectVerticalDragGestures(
                        onDragEnd = {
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
            // Subtle centered grab pill
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(3.dp)
                    .background(colors.textSecondary.copy(alpha = 0.65f), RoundedCornerShape(1.5.dp))
            )
        }

        // =====================================================================
        // 2. VS Code Panel Header Bar (30dp height)
        // =====================================================================
        Row(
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
                                if (currentSession != null) Color(0xFF22C55E)
                                else Color(0xFFEAB308)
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
                    TerminalSessionManager.restartSession(
                        context = context,
                        initialPath = initialPath,
                        onStatusUpdate = { postStatus(it) },
                        onSessionReady = { session ->
                            mainHandler.post {
                                currentSession = session
                                clientRef = TerminalSessionManager.activeClient
                                terminalViewRef?.post {
                                    val client = TerminalSessionManager.activeClient
                                    if (client != null) {
                                        client.terminalView = terminalViewRef
                                        terminalViewRef?.setTerminalViewClient(client)
                                        terminalViewRef?.attachSession(session)
                                        // TEMP DIAGNOSTIC (Layer 5)
                                        TermFlashDiag.logAlways("terminal attachSession (restart)")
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
                .background(Color(0xFF0F172A))
        ) {
            AndroidView(
                factory = { ctx ->
                    val view = TerminalView(ctx, null).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setTextSize(36)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setOnTouchListener { v, event ->
                            if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                                currentOnTerminalFocus()
                                if (!v.hasFocus()) v.requestFocus()
                            }
                            false
                        }
                    }
                    terminalViewRef = view

                    // If active session already exists and is running, attach immediately
                    val existingSession = TerminalSessionManager.activeSession
                    val existingClient = TerminalSessionManager.activeClient
                    if (existingSession != null && existingSession.isRunning && existingClient != null) {
                        currentSession = existingSession
                        clientRef = existingClient
                        existingClient.terminalView = view
                        view.setTerminalViewClient(existingClient)
                        view.attachSession(existingSession)
                        // TEMP DIAGNOSTIC (Layer 5)
                        TermFlashDiag.logAlways("terminal attachSession (existing)")
                        view.requestFocus()
                    }

                    TerminalSessionManager.getOrCreateSession(
                        context = ctx,
                        initialPath = initialPath,
                        onStatusUpdate = { status ->
                            postStatus(status)
                        },
                        onSessionReady = { session ->
                            mainHandler.post {
                                currentSession = session
                                val client = TerminalSessionManager.activeClient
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
                                // TEMP DIAGNOSTIC (Layer 5)
                                TermFlashDiag.logAlways("terminal attachSession (callback)")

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
                    trackColor = colors.background
                )
            }
        }
    }

    // TEMP DIAGNOSTIC (Layer 5): passive size/first-draw logging only; removed after analysis.
    DisposableEffect(terminalViewRef) {
        val view = terminalViewRef
        val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            TermFlashDiag.onTerminalSize(r - l, b - t, orr - ol, ob - ot)
        }
        val drawListener = ViewTreeObserver.OnDrawListener {
            TermFlashDiag.onFirstDraw("terminalView")
        }
        view?.addOnLayoutChangeListener(layoutListener)
        view?.viewTreeObserver?.addOnDrawListener(drawListener)
        onDispose {
            view?.removeOnLayoutChangeListener(layoutListener)
            runCatching { view?.viewTreeObserver?.removeOnDrawListener(drawListener) }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            hideKeyboard()
        }
    }
}
