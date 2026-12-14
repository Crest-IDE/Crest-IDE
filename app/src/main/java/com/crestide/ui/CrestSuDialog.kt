package com.crestide.ui

import android.widget.Toast
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.crestide.runtime.CrestSuRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.crestide.runtime.NativeTerminalClient
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView

private enum class SuState { Idle, Confirm, Open }

@Composable
internal fun CrestSuDialog(guest: NativeTerminalClient?) {
    if (guest == null) return
    var state by remember(guest) { mutableStateOf(SuState.Idle) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(guest) { mutableStateOf<CrestSuRequest?>(null) }
    DisposableEffect(guest) {
        // Any program can print the OSC sequence. Only a user action may start su.
        guest.requestHostShell = { message ->
            if (state == SuState.Idle) {
                pending = CrestSuRequest.parse(context.filesDir, message)
                if (message == "csu" || pending != null) state = SuState.Confirm
            }
        }
        onDispose { guest.requestHostShell = null }
    }
    val close = { state = SuState.Idle }
    val request = pending
    fun answer(approved: Boolean) {
        if (state != SuState.Confirm) return
        pending = null
        state = if (approved && request == null) SuState.Open else SuState.Idle
        if (request != null) scope.launch(Dispatchers.IO) {
            try {
                request.respond(approved)
            } catch (e: java.io.IOException) {
                android.util.Log.w("CrestSu", "Cannot deliver command result", e)
            }
        }
    }
    when (state) {
        SuState.Idle -> Unit
        SuState.Confirm -> AlertDialog(
            onDismissRequest = { answer(false) },
            title = { Text(if (request == null) "Open Android root shell?" else "Run as Android root?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Only continue if you requested this. Commands can change your Android device.")
                    if (request == null) Text("Type exit to return to Void.")
                    else Text(request.command, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                }
            },
            confirmButton = { TextButton(onClick = { answer(true) }) {
                Text(if (request == null) "Open root shell" else "Run once")
            } },
            dismissButton = { TextButton(onClick = { answer(false) }) { Text("Cancel") } }
        )
        SuState.Open -> key(guest) { HostTerminal(close) }
    }
}

@Composable
private fun HostTerminal(close: () -> Unit) {
    val context = LocalContext.current
    val client = remember {
        object : NativeTerminalClient(context) {
            override fun onSessionFinished(finishedSession: TerminalSession) {
                if (terminalView == null) return
                if (finishedSession.exitStatus != 0) {
                    Toast.makeText(context, "Android su exited with status ${finishedSession.exitStatus}. Check root access.", Toast.LENGTH_LONG).show()
                }
                close()
            }
        }
    }
    val session = remember {
        // Host PTY with a fixed command and no guest environment, input or working directory.
        val shell = "/system/bin/sh"
        TerminalSession(
            shell, context.filesDir.absolutePath, arrayOf(shell, "-c", "exec su"),
            arrayOf("PATH=/system/bin:/system/xbin:/sbin:/vendor/bin", "TERM=xterm-256color",
                "HOME=${context.filesDir.absolutePath}", "ANDROID_ROOT=/system", "ANDROID_DATA=/data"),
            10000, client
        )
    }
    DisposableEffect(session) {
        onDispose {
            client.terminalView = null
            if (session.pid > 0) session.finishIfRunning()
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Crest SU · Android host", Modifier.weight(1f).padding(start = 12.dp))
                    TextButton(onClick = close) { Text("Close") }
                }
                AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { ctx ->
                    TerminalView(ctx, null).apply {
                        setTextSize(36)
                        isFocusableInTouchMode = true
                        client.terminalView = this
                        setTerminalViewClient(client)
                        attachSession(session)
                        requestFocus()
                    }
                })
            }
        }
    }
}
