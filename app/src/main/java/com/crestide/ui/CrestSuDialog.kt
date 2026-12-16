package com.crestide.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.crestide.runtime.CrestSuRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.crestide.runtime.NativeTerminalClient
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView

private enum class SuState { Idle, Confirm }

// Live interactive root shell swapped into the guest TerminalView. Kept in a
// plain holder (not snapshot state): view/session swaps are imperative and
// callbacks/disposal must observe the current values without recomposition.
private class RootShellHolder {
    var session: TerminalSession? = null
    var client: NativeTerminalClient? = null
    var guestSession: TerminalSession? = null
    var view: TerminalView? = null
}

@Composable
internal fun CrestSuDialog(guest: NativeTerminalClient?) {
    if (guest == null) return
    var state by remember(guest) { mutableStateOf(SuState.Idle) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(guest) { mutableStateOf<CrestSuRequest?>(null) }
    val root = remember(guest) { RootShellHolder() }

    // Detach the root session (if showing) and reattach the preserved guest
    // session. Idempotent: a late onSessionFinished after disposal is a no-op.
    fun restoreRootShell(finished: TerminalSession? = null) {
        val session = root.session ?: return
        if (finished != null && finished !== session) return
        val view = root.view
        val guestSession = root.guestSession
        root.session = null
        root.guestSession = null
        root.client?.terminalView = null
        root.client = null
        root.view = null
        if (view != null && view.currentSession === session) {
            if (guestSession != null) {
                view.setTerminalViewClient(guest)
                view.attachSession(guestSession)
                if (finished != null && finished.exitStatus != 0) {
                    guestSession.writeToTerminal(
                        "\r\n[Crest SU root shell exited (code ${finished.exitStatus})]\r\n"
                    )
                }
            }
            view.requestFocus()
        }
        if (session.pid > 0) session.finishIfRunning()
    }

    // Swap a new host root PTY into the existing guest TerminalView. The guest
    // session keeps running detached underneath; it is reattached on root exit.
    // The view client stays the guest client (extra-keys/modifiers); only the
    // root session's own client is dedicated, so its exit cannot fire the guest
    // manager's onSessionFinishedCallback and clear the guest entry.
    fun startRootShell() {
        val view = guest.terminalView ?: return
        val guestSession = view.currentSession ?: return
        if (root.session != null) return
        val rootClient = object : NativeTerminalClient(context) {
            override fun onSessionFinished(finishedSession: TerminalSession) {
                if (terminalView == null) return
                view.post { restoreRootShell(finishedSession) }
            }
        }
        rootClient.terminalView = view
        // Host PTY with a fixed command and no guest environment, input or working directory.
        val path = System.getenv("PATH") ?: "/system/bin:/system/xbin"
        val session = try {
            TerminalSession(
                "su", context.filesDir.absolutePath, arrayOf("su", "-c", "exec /system/bin/sh -i"),
                arrayOf("PATH=$path", "SHELL=/system/bin/sh", "TERM=xterm-256color",
                    "HOME=${context.filesDir.absolutePath}", "ANDROID_ROOT=/system", "ANDROID_DATA=/data"),
                10000, rootClient
            )
        } catch (e: Exception) {
            android.util.Log.w("CrestSu", "Cannot create root shell session", e)
            rootClient.terminalView = null
            return
        }
        root.session = session
        root.client = rootClient
        root.guestSession = guestSession
        root.view = view
        view.post {
            // The swap may have been cancelled (disposed) before this runs.
            if (root.session !== session) return@post
            try {
                view.attachSession(session)
                view.requestFocus()
            } catch (e: Exception) {
                android.util.Log.w("CrestSu", "Cannot attach root shell session", e)
                guestSession.writeToTerminal("\r\n[Crest SU] Cannot attach root shell: ${e.message}\r\n")
                restoreRootShell(session)
            }
        }
    }

    DisposableEffect(guest) {
        // Interactive `csu` behaves like Termux `su`: open the root shell in
        // this terminal immediately, no confirmation. `csu -c` still confirms.
        // (NativeTerminalClient only forwards while this guest view is the
        // shown, focused, current session, and startRootShell() itself guards
        // against duplicate starts.)
        guest.requestHostShell = { message ->
            if (state == SuState.Idle) {
                if (message == "csu") {
                    startRootShell()
                } else {
                    pending = CrestSuRequest.parse(context.filesDir, message)
                    if (pending != null) state = SuState.Confirm
                }
            }
        }
        onDispose {
            guest.requestHostShell = null
            restoreRootShell()
        }
    }
    val request = pending
    fun answer(approved: Boolean) {
        if (state != SuState.Confirm) return
        pending = null
        state = SuState.Idle
        if (request != null) scope.launch(Dispatchers.IO) {
            try {
                runInterruptible { request.respond(approved) }
            } catch (e: java.io.IOException) {
                android.util.Log.w("CrestSu", "Cannot deliver command result", e)
            }
        }
    }
    when (state) {
        SuState.Idle -> Unit
        SuState.Confirm -> AlertDialog(
            onDismissRequest = { answer(false) },
            title = { Text("Run as Android root?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Only continue if you requested this. Commands can change your Android device.")
                    request?.let {
                        Text(it.command, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { answer(true) }) {
                Text("Run once")
            } },
            dismissButton = { TextButton(onClick = { answer(false) }) { Text("Cancel") } }
        )
    }
}
