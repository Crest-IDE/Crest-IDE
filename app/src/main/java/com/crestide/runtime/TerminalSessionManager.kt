package com.crestide.runtime

import android.content.Context
import android.util.Log
import com.crestide.ui.TerminalPalette
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Owns every live terminal session, keyed by instance id.
 *
 * Instances are independent: the split-panel terminal ([PANEL_INSTANCE_ID],
 * the long-standing panel behaviour) and each editor-pane terminal tab
 * (unique `terminal-tab-N` ids minted by the ViewModel) each own their own
 * [TerminalSession] + [NativeTerminalClient] here. Creating, restarting,
 * finishing or terminating one instance never touches another — unlike the
 * previous single-session singleton, where the panel and a tab shared (and
 * stole) one session/view/client.
 *
 * The one thing still serialized globally is *creation*: first-time rootfs
 * bootstrap can only run once, so at most one session is created at a time
 * ([SessionCreationGate]). Requests for other instances made mid-creation
 * are deferred and then created for real — they never attach to the
 * in-flight instance's session.
 */
object TerminalSessionManager {
    private const val TAG = "TerminalSessionManager"

    /** Instance id of the split-panel terminal (existing behaviour). */
    const val PANEL_INSTANCE_ID = "panel"

    private class Entry(val id: String) {
        @Volatile
        var session: TerminalSession? = null

        @Volatile
        var client: NativeTerminalClient? = null

        @Volatile
        var initializing: Boolean = false

        /** Set when this instance is terminated while its creation is in flight. */
        @Volatile
        var cancelled: Boolean = false

        /** Ready callbacks from views that appeared while this instance was creating. */
        val pending = PendingReadyCallbacks<TerminalSession>()

        // Creation request deferred while another instance holds the gate.
        @Volatile
        var deferredContext: Context? = null

        @Volatile
        var deferredPath: String? = null

        @Volatile
        var deferredStatus: ((String) -> Unit)? = null

        /**
         * Configured terminal font size (px) captured when this instance's
         * first session was created. Restarts reuse it so a restarted tab
         * keeps its original size. 36 is a safety fallback only.
         */
        @Volatile
        var fontSizePx: Int = 36

        /** Workspace directory this instance's session was created in (retained for reporting). */
        @Volatile
        var workspacePath: String? = null
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val creationGate = SessionCreationGate()

    /**
     * Live OSC titles (0/1/2) by instance id, as set by each shell.
     * Instances without an entry have no title yet (or a blank one) and
     * their tabs fall back to the fixed "Terminal" label. Updated from
     * the emulator's input thread via [recordSessionTitle]; readers are
     * the pane tab strips.
     */
    private val _sessionTitles = MutableStateFlow<Map<String, String>>(emptyMap())
    val sessionTitles: StateFlow<Map<String, String>> = _sessionTitles.asStateFlow()

    /** One running terminal session, as reported to the persistent notification. */
    data class RunningSessionInfo(
        val instanceId: String,
        val title: String?,
        val workspacePath: String?
    )

    /** Aggregate of every running session plus whether any creation is still in flight. */
    data class RunningSessionsSnapshot(
        val sessions: List<RunningSessionInfo> = emptyList(),
        val hasPending: Boolean = false
    )

    private val _runningSessions = MutableStateFlow(RunningSessionsSnapshot())
    val runningSessions: StateFlow<RunningSessionsSnapshot> = _runningSessions.asStateFlow()

    /**
     * Set by `TerminalService` so any session lifecycle change (ready, finished,
     * terminated, title change) can refresh the persistent notification.
     * Invoked from arbitrary threads; implementations must be thread-safe.
     */
    var onRunningSessionsChanged: ((RunningSessionsSnapshot) -> Unit)? = null

    /** Recomputes [runningSessions] from the live entries and notifies the listener. */
    internal fun refreshRunningSessions() {
        val sessions = entries.values.mapNotNull { entry ->
            val session = entry.session?.takeIf { it.isRunning } ?: return@mapNotNull null
            RunningSessionInfo(entry.id, _sessionTitles.value[entry.id], entry.workspacePath)
        }.sortedBy { it.instanceId }
        val hasPending = entries.values.any { it.initializing || it.deferredContext != null }
        val snapshot = RunningSessionsSnapshot(sessions, hasPending)
        _runningSessions.value = snapshot
        onRunningSessionsChanged?.invoke(snapshot)
    }

    /** Stores [title] for [instanceId]; a null/blank title clears the entry (fallback applies). */
    internal fun recordSessionTitle(instanceId: String, title: String?) {
        if (title.isNullOrBlank()) {
            clearSessionTitle(instanceId)
        } else if (_sessionTitles.value[instanceId] != title) {
            _sessionTitles.update { current -> current + (instanceId to title) }
            refreshRunningSessions()
        }
    }

    /** Drops any stored title for [instanceId]. Idempotent. */
    internal fun clearSessionTitle(instanceId: String) {
        if (instanceId in _sessionTitles.value) {
            _sessionTitles.update { current -> current - instanceId }
            refreshRunningSessions()
        }
    }

    var onModifiersChanged: ((ctrl: Boolean, alt: Boolean) -> Unit)? = null
        set(value) {
            field = value
            // Modifier state is shared UI state: fan out to every live client.
            entries.values.toList().forEach { it.client?.onModifiersChanged = value }
        }

    /**
     * Applies the active Crest theme's terminal palette to the Termux
     * global color scheme and to every live emulator. No session or view
     * is recreated and no PTY is touched: defaults are rewritten, each
     * emulator's current colors are reset from them (dropping any OSC
     * overrides a program set), and each bound view redraws. Sessions
     * created later pick the same defaults up from the scheme, so PANEL
     * and TAB terminals always match. Call on the main thread.
     */
    fun applyThemeColors(palette: TerminalPalette) {
        val defaults = TerminalColors.COLOR_SCHEME.mDefaultColors
        palette.emulatorEntries().forEach { (index, argb) ->
            if (index in defaults.indices) defaults[index] = argb
        }
        entries.values.toList().forEach { entry ->
            entry.session?.emulator?.mColors?.reset()
            val view = entry.client?.terminalView
            view?.post { view.onScreenUpdated(false) }
        }
    }

    fun sessionFor(instanceId: String): TerminalSession? = entries[instanceId]?.session

    fun clientFor(instanceId: String): NativeTerminalClient? = entries[instanceId]?.client

    /** Every live instance's client (for shared modifier one-shot state). */
    fun allClients(): List<NativeTerminalClient> =
        entries.values.toList().mapNotNull { it.client }

    private fun entryFor(instanceId: String): Entry =
        synchronized(entries) { entries.getOrPut(instanceId) { Entry(instanceId) } }

    fun getOrCreateSession(
        instanceId: String,
        context: Context,
        initialPath: String?,
        terminalFontSizePx: Int,
        onStatusUpdate: (String) -> Unit,
        onSessionReady: (TerminalSession) -> Unit
    ) {
        val entry = entryFor(instanceId)
        val existingSession = entry.session
        if (existingSession != null && existingSession.isRunning) {
            Log.d(TAG, "Reattaching to existing TerminalSession for $instanceId")
            onStatusUpdate("Void Linux Active")
            onSessionReady(existingSession)
            return
        }

        if (entry.initializing) {
            // This instance is already creating: queue for ITS session.
            Log.d(TAG, "Session initialization already in progress for $instanceId, queueing ready callback")
            entry.pending.add(onSessionReady)
            return
        }

        // Fresh creation for this instance: capture the configured size now.
        entry.fontSizePx = terminalFontSizePx

        if (!creationGate.tryBegin(instanceId)) {
            // Another instance is creating (e.g. first-time bootstrap):
            // defer this instance's own creation, never attach to theirs.
            Log.d(TAG, "Creation gate held, deferring session creation for $instanceId")
            defer(entry, context, initialPath, onStatusUpdate, onSessionReady)
            return
        }
        startCreation(entry, context, initialPath, onStatusUpdate, onSessionReady)
    }

    private fun defer(
        entry: Entry,
        context: Context,
        initialPath: String?,
        onStatusUpdate: (String) -> Unit,
        onSessionReady: (TerminalSession) -> Unit
    ) {
        entry.deferredContext = context
        entry.deferredPath = initialPath
        entry.deferredStatus = onStatusUpdate
        entry.pending.add(onSessionReady)
        creationGate.defer(entry.id)
        onStatusUpdate("Starting Terminal...")
        refreshRunningSessions()
    }

    /**
     * Starts creating [entry]'s own session. Caller must hold the creation
     * gate for [entry] (via [SessionCreationGate.tryBegin] or a pump grant).
     */
    private fun startCreation(
        entry: Entry,
        context: Context,
        initialPath: String?,
        onStatusUpdate: (String) -> Unit,
        onSessionReady: (TerminalSession) -> Unit
    ) {
        entry.cancelled = false
        entry.initializing = true
        entry.workspacePath = entry.deferredPath ?: initialPath
        entry.deferredContext = null
        entry.deferredPath = null
        entry.deferredStatus = null
        refreshRunningSessions()

        val rootfsManager = RootfsManager(context)
        lateinit var client: NativeTerminalClient
        client = NativeTerminalClient(context, initialTextSize = entry.fontSizePx, onSessionFinishedCallback = {
            // Only the finishing instance's slot is cleared.
            if (entry.client === client) {
                entry.session = null
                entry.client = null
                // A finished shell's title is stale; drop it so a restart
                // of this instance starts from the fallback label.
                clearSessionTitle(entry.id)
            }
            refreshRunningSessions()
            onStatusUpdate("Void Linux Process Terminated")
        }).apply {
            onModifiersChanged = this@TerminalSessionManager.onModifiersChanged
            // Route this instance's OSC title changes to the title store
            // under its own id; other instances and the panel are separate.
            onTitleChangedCallback = { changedSession ->
                recordSessionTitle(entry.id, changedSession.title)
            }
        }
        entry.client = client

        if (rootfsManager.isInstalled) {
            onStatusUpdate("Starting Terminal...")
            thread {
                try {
                    val session = rootfsManager.createTerminalSession(client, initialPath)
                    finishCreated(entry, session, onStatusUpdate, onSessionReady)
                } catch (e: Exception) {
                    failCreation(entry, onStatusUpdate, "Error initializing terminal session", e)
                }
            }
        } else {
            // First time setup - launch bootstrap terminal session immediately.
            // The gate stays held for the whole setup, so a second instance
            // opening meanwhile defers instead of racing the bootstrap.
            onStatusUpdate("Setting up Void Linux...")
            try {
                val bootstrapSession = rootfsManager.createBootstrapTerminalSession(client, initialPath)
                entry.session = bootstrapSession
                refreshRunningSessions()
                if (entry.cancelled) {
                    entry.initializing = false
                    entry.session = null
                    entry.client = null
                    entry.pending.clear()
                    bootstrapSession.finishIfRunning()
                    refreshRunningSessions()
                    pumpNext(entry.id)
                    return
                }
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

                        entry.initializing = false
                        refreshRunningSessions()
                        if (entry.cancelled) {
                            entry.session = null
                            entry.client = null
                            entry.pending.clear()
                            bootstrapSession.finishIfRunning()
                        } else if (ready) {
                            bootstrapSession.writeToTerminal("\r\n\u001B[1;32m✔ Environment initialized! Launching Void Linux...\u001B[0m\r\n\r\n")
                            onStatusUpdate("Void Linux Active")
                            File(context.filesDir, ".rootfs_ready").createNewFile()
                            // Flush same-instance hosts queued while setup ran.
                            entry.pending.drain().forEach { it(bootstrapSession) }
                        } else {
                            entry.pending.clear()
                            onStatusUpdate("Void Linux Setup Failed")
                            bootstrapSession.writeToTerminal("\r\n\u001B[1;31m✖ Void Linux Setup Failed\u001B[0m\r\n")
                        }
                        pumpNext(entry.id)
                    } catch (e: Exception) {
                        entry.initializing = false
                        refreshRunningSessions()
                        entry.pending.clear()
                        Log.e(TAG, "Error during rootfs setup", e)
                        onStatusUpdate("Error: ${e.localizedMessage}")
                        bootstrapSession.writeToTerminal("\r\n\u001B[1;31m✖ Setup error: ${e.localizedMessage}\u001B[0m\r\n")
                        pumpNext(entry.id)
                    }
                }
            } catch (e: Exception) {
                failCreation(entry, onStatusUpdate, "Failed launching bootstrap terminal session", e)
            }
        }
    }

    /** Installed-path creation finished: publish [session] to this entry only. */
    private fun finishCreated(
        entry: Entry,
        session: TerminalSession,
        onStatusUpdate: (String) -> Unit,
        onSessionReady: (TerminalSession) -> Unit
    ) {
        entry.initializing = false
        if (entry.cancelled) {
            entry.session = null
            entry.client = null
            entry.pending.clear()
            session.finishIfRunning()
            refreshRunningSessions()
            pumpNext(entry.id)
            return
        }
        entry.session = session
        refreshRunningSessions()
        onStatusUpdate("Void Linux Active")
        onSessionReady(session)
        // Flush same-instance hosts that appeared while creation was in flight.
        entry.pending.drain().forEach { it(session) }
        pumpNext(entry.id)
    }

    private fun failCreation(
        entry: Entry,
        onStatusUpdate: (String) -> Unit,
        logMessage: String,
        e: Exception
    ) {
        entry.initializing = false
        refreshRunningSessions()
        entry.pending.clear()
        Log.e(TAG, logMessage, e)
        onStatusUpdate("Error: ${e.localizedMessage}")
        pumpNext(entry.id)
    }

    /**
     * Releases the gate held by [finishedId] and starts creation for the
     * next deferred instance, if any. Deferred instances get their OWN
     * creation (and session); they never receive [finishedId]'s session.
     */
    private fun pumpNext(finishedId: String) {
        var nextId = creationGate.end(finishedId) ?: return
        while (true) {
            val entry = entries[nextId]
            if (entry == null) {
                // Terminated while waiting: skip to the following instance.
                nextId = creationGate.end(nextId) ?: return
                continue
            }
            val running = entry.session?.takeIf { it.isRunning }
            if (running != null) {
                entry.pending.drain().forEach { it(running) }
                nextId = creationGate.end(nextId) ?: return
                continue
            }
            val context = entry.deferredContext
            if (context == null) {
                entry.pending.clear()
                nextId = creationGate.end(nextId) ?: return
                continue
            }
            // Gate is already held for this entry (granted by end()).
            startCreation(entry, context, entry.deferredPath, entry.deferredStatus ?: {}, {})
            return
        }
    }

    fun restartSession(
        instanceId: String,
        context: Context,
        initialPath: String?,
        onStatusUpdate: (String) -> Unit,
        onSessionReady: (TerminalSession) -> Unit
    ) {
        val entry = entryFor(instanceId)
        // Only this instance is finished and recreated.
        entry.session?.finishIfRunning()
        entry.session = null
        entry.client = null
        refreshRunningSessions()
        if (entry.initializing) {
            // A creation for this instance is already in flight: queue the
            // restart caller so its view attaches to that new session.
            Log.d(TAG, "Initialization already in progress for $instanceId, queueing restart callback")
            entry.pending.add(onSessionReady)
            return
        }
        if (!creationGate.tryBegin(instanceId)) {
            defer(entry, context, initialPath, onStatusUpdate, onSessionReady)
            return
        }
        startCreation(entry, context, initialPath, onStatusUpdate, onSessionReady)
    }

    /** Terminates only [instanceId]'s session (if any). Other instances are untouched. */
    fun terminateSession(instanceId: String) {
        // Title cleanup first so it happens even when no live entry exists.
        clearSessionTitle(instanceId)
        val entry = entries.remove(instanceId) ?: return
        entry.cancelled = true
        entry.pending.clear()
        creationGate.cancelWaiting(instanceId)
        val session = entry.session
        entry.session = null
        entry.client = null
        session?.finishIfRunning()
        refreshRunningSessions()
        // If this instance holds the creation gate, its creation thread
        // observes `cancelled`, finishes nothing, and pumps the next one.
    }

    /** Terminates every live session instance. Used by the notification Exit action. */
    fun terminateAllSessions() {
        entries.keys.toList().forEach { terminateSession(it) }
    }
}

/**
 * Thread-safe FIFO of callbacks waiting for one instance's session creation.
 * Drained (in registration order) when that instance becomes ready; cleared
 * on failure/termination so no callback fires for a session that never
 * became ready.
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

/**
 * Serializes session *creation* across instances: at most one holds the
 * gate at a time. This exists because first-time rootfs bootstrap (download
 * + setup) must run exactly once — other instances defer and create their
 * own sessions afterwards instead of racing the bootstrap or, worse,
 * sharing its session.
 */
internal class SessionCreationGate {
    private var activeId: String? = null
    private val waiting = LinkedHashSet<String>()

    /** Begins creation for [id] if the gate is free. */
    @Synchronized
    fun tryBegin(id: String): Boolean {
        if (activeId != null) return false
        activeId = id
        waiting.remove(id)
        return true
    }

    /** Queues [id] to create after the active creation finishes. */
    @Synchronized
    fun defer(id: String) {
        if (activeId != id) waiting.add(id)
    }

    /**
     * Ends creation for [id] (no-op release if [id] is not active) and
     * grants the gate to the longest-waiting instance, returning its id —
     * or null when nobody is waiting.
     */
    @Synchronized
    fun end(id: String): String? {
        if (activeId == id) activeId = null
        if (activeId != null) return null
        val next = waiting.firstOrNull() ?: return null
        waiting.remove(next)
        activeId = next
        return next
    }

    /** Removes [id] from the waiting queue (it may still hold the gate if creating). */
    @Synchronized
    fun cancelWaiting(id: String) {
        waiting.remove(id)
    }
}
