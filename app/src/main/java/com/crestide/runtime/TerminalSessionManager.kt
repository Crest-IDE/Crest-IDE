package com.crestide.runtime

import android.content.Context
import android.util.Log
import com.termux.terminal.TerminalSession
import java.io.File
import kotlin.concurrent.thread

object TerminalSessionManager {
    private const val TAG = "TerminalSessionManager"

    var activeSession: TerminalSession? = null
        private set
    var activeClient: NativeTerminalClient? = null
        private set

    var onModifiersChanged: ((ctrl: Boolean, alt: Boolean) -> Unit)? = null
        set(value) {
            field = value
            activeClient?.onModifiersChanged = value
        }

    private var isInitializing = false

    /**
     * Ready callbacks registered while a session creation is already in
     * flight. Dropping them (the previous behaviour) meant a `TerminalView`
     * created during initialization — e.g. the terminal moved from the split
     * panel into an editor tab mid-startup — never attached to the session
     * when it became ready and stayed blank.
     */
    private val pendingReadyCallbacks = PendingReadyCallbacks<TerminalSession>()

    fun getOrCreateSession(
        context: Context,
        initialPath: String?,
        onStatusUpdate: (String) -> Unit,
        onSessionReady: (TerminalSession) -> Unit
    ) {
        val existingSession = activeSession
        if (existingSession != null && existingSession.isRunning) {
            Log.d(TAG, "Reattaching to existing active TerminalSession")
            onStatusUpdate("Void Linux Active")
            onSessionReady(existingSession)
            return
        }

        if (isInitializing) {
            // Queue instead of dropping: this caller (a freshly created
            // TerminalView for another host) must attach when ready.
            Log.d(TAG, "Session initialization already in progress, queueing ready callback")
            pendingReadyCallbacks.add(onSessionReady)
            return
        }

        isInitializing = true
        val rootfsManager = RootfsManager(context)

        val client = NativeTerminalClient(context, onSessionFinishedCallback = {
            activeSession = null
            activeClient = null
            onStatusUpdate("Void Linux Process Terminated")
        }).apply {
            onModifiersChanged = this@TerminalSessionManager.onModifiersChanged
        }

        if (rootfsManager.isInstalled) {
            onStatusUpdate("Starting Terminal...")
            thread {
                try {
                    val session = rootfsManager.createTerminalSession(client, initialPath)
                    activeClient = client
                    activeSession = session
                    isInitializing = false
                    onStatusUpdate("Void Linux Active")
                    onSessionReady(session)
                    // Flush hosts that appeared while creation was in flight
                    // (registered after the primary callback above, so the
                    // final attach wins for the currently visible view).
                    pendingReadyCallbacks.drain().forEach { it(session) }
                } catch (e: Exception) {
                    isInitializing = false
                    pendingReadyCallbacks.clear()
                    Log.e(TAG, "Error initializing terminal session", e)
                    onStatusUpdate("Error: ${e.localizedMessage}")
                }
            }
        } else {
            // First time setup - launch bootstrap terminal session immediately
            onStatusUpdate("Setting up Void Linux...")
            try {
                val bootstrapSession = rootfsManager.createBootstrapTerminalSession(client, initialPath)
                activeClient = client
                activeSession = bootstrapSession
                onSessionReady(bootstrapSession)

                thread {
                    try {
                        Thread.sleep(250) // Brief breather for TerminalView attachment
                        bootstrapSession.writeToTerminal("\r\n\u001B[1;36m┌──────────────────────────────────────────────┐\u001B[0m\r\n")
                        bootstrapSession.writeToTerminal("\u001B[1;36m│   Crest-IDE • Void Linux Environment Setup   │\u001B[0m\r\n")
                        bootstrapSession.writeToTerminal("\u001B[1;36m└──────────────────────────────────────────────┘\u001B[0m\r\n\r\n")

                        val ready = rootfsManager.setupRootfsEnvironment { status ->
                            onStatusUpdate(status)
                            if (status.startsWith("Downloading Void RootFS:")) {
                                bootstrapSession.writeToTerminal("\r\u001B[K\u001B[1;34m>>>\u001B[0m $status")
                            } else {
                                bootstrapSession.writeToTerminal("\r\n\u001B[1;32m✔\u001B[0m $status\r\n")
                            }
                        }

                        if (ready) {
                            bootstrapSession.writeToTerminal("\r\n\u001B[1;32m✔ Environment initialized! Launching Void Linux...\u001B[0m\r\n\r\n")
                            isInitializing = false
                            onStatusUpdate("Void Linux Active")
                            File(context.filesDir, ".rootfs_ready").createNewFile()
                            // Flush any hosts queued while setup was running.
                            pendingReadyCallbacks.drain().forEach { it(bootstrapSession) }
                        } else {
                            isInitializing = false
                            pendingReadyCallbacks.clear()
                            onStatusUpdate("Void Linux Setup Failed")
                            bootstrapSession.writeToTerminal("\r\n\u001B[1;31m✖ Void Linux Setup Failed\u001B[0m\r\n")
                        }
                    } catch (e: Exception) {
                        isInitializing = false
                        pendingReadyCallbacks.clear()
                        Log.e(TAG, "Error during rootfs setup", e)
                        onStatusUpdate("Error: ${e.localizedMessage}")
                        bootstrapSession.writeToTerminal("\r\n\u001B[1;31m✖ Setup error: ${e.localizedMessage}\u001B[0m\r\n")
                    }
                }
            } catch (e: Exception) {
                isInitializing = false
                pendingReadyCallbacks.clear()
                Log.e(TAG, "Failed launching bootstrap terminal session", e)
                onStatusUpdate("Error: ${e.localizedMessage}")
            }
        }
    }

    fun restartSession(
        context: Context,
        initialPath: String?,
        onStatusUpdate: (String) -> Unit,
        onSessionReady: (TerminalSession) -> Unit
    ) {
        activeSession?.finishIfRunning()
        activeSession = null
        activeClient = null
        if (isInitializing) {
            // A creation is already in flight: queue the restart caller so
            // its view attaches to that session instead of never firing.
            Log.d(TAG, "Initialization already in progress, queueing restart callback")
            pendingReadyCallbacks.add(onSessionReady)
            return
        }
        getOrCreateSession(context, initialPath, onStatusUpdate, onSessionReady)
    }

    fun terminateSession() {
        activeSession?.finishIfRunning()
        activeSession = null
        activeClient = null
        isInitializing = false
        pendingReadyCallbacks.clear()
    }
}

/**
 * Thread-safe FIFO of callbacks waiting for an in-flight session creation.
 * The creation thread drains it on completion (invoking in registration
 * order, after the primary callback); failure/termination clears it so no
 * callback fires for a session that never became ready.
 */
internal class PendingReadyCallbacks<T> {
    private val callbacks = mutableListOf<(T) -> Unit>()

    fun add(callback: (T) -> Unit) {
        synchronized(callbacks) { callbacks.add(callback) }
    }

    /** Returns and removes every queued callback, in registration order. */
    fun drain(): List<(T) -> Unit> = synchronized(callbacks) {
        callbacks.toList().also { callbacks.clear() }
    }

    fun clear() {
        synchronized(callbacks) { callbacks.clear() }
    }
}
