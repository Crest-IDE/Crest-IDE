package com.crestide.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.crestide.MainActivity

class TerminalService : Service() {

    companion object {
        private const val TAG = "TerminalService"
        const val CHANNEL_ID = "crestide_terminal_service"
        const val NOTIFICATION_ID = 1001
        const val ACTION_EXIT = "com.crestide.ACTION_EXIT_TERMINAL"
        const val ACTION_WAKELOCK_TOGGLE = "com.crestide.ACTION_WAKELOCK_TOGGLE"

        /** Grace period before an idle service stops itself, so a session still being created is not cut off. */
        private const val IDLE_STOP_DELAY_MS = 1500L

        /** Second Exit tap must land within this window to confirm termination. */
        private const val EXIT_CONFIRM_WINDOW_MS = 5000L
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var isWakeLockAcquired = false
    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var pendingExitConfirmation = false
    private var pendingExitAtMs = 0L

    /** Re-checks idleness after the grace delay (a session may have started meanwhile). */
    private val stopIfIdleRunnable = Runnable {
        synchronized(this) {
            val snapshot = TerminalSessionManager.runningSessions.value
            if (snapshot.sessions.isEmpty() && !snapshot.hasPending && !isWakeLockAcquired) {
                pendingExitConfirmation = false
                stopForeground(true)
                stopSelf()
            }
        }
    }

    private val snapshotListener: (TerminalSessionManager.RunningSessionsSnapshot) -> Unit = { snapshot ->
        mainHandler.post { applySnapshot(snapshot) }
    }

    inner class LocalBinder : Binder() {
        fun getService(): TerminalService = this@TerminalService
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Wakelock is acquired only via the explicit notification toggle (see
        // ACTION_WAKELOCK_TOGGLE) — never unconditionally, to avoid battery drain.
        TerminalSessionManager.onRunningSessionsChanged = snapshotListener
        TerminalBridgeServer.start(this, filesDir, java.io.File(filesDir, "rootfs"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_EXIT -> {
                // Two-tap confirmation guards against accidental termination.
                // Dismissing the notification (shade swipe) never reaches here
                // and never terminates a session.
                val now = SystemClock.elapsedRealtime()
                if (!pendingExitConfirmation || now - pendingExitAtMs > EXIT_CONFIRM_WINDOW_MS) {
                    pendingExitConfirmation = true
                    pendingExitAtMs = now
                    notifyCurrent()
                    return START_STICKY
                }
                pendingExitConfirmation = false
                TerminalSessionManager.terminateAllSessions()
                stopForeground(true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_WAKELOCK_TOGGLE -> {
                if (isWakeLockAcquired) {
                    releaseWakeLock()
                } else {
                    acquireWakeLock()
                }
                applySnapshot(TerminalSessionManager.runningSessions.value)
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        } catch (e: Throwable) {
            // Protect against Android 12+ (API 31+) ForegroundServiceStartNotAllowedException
            Log.w(TAG, "startForeground failed; falling back to notify()", e)
        }
        // Re-evaluate idleness for the just-posted notification (also covers a
        // sticky restart into a fresh process where no session survived).
        applySnapshot(TerminalSessionManager.runningSessions.value)

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "Crest-IDE::TerminalWakeLock"
            )
        }
        wakeLock?.let {
            if (!it.isHeld) {
                it.acquire()
                isWakeLockAcquired = true
            }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                isWakeLockAcquired = false
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Crest-IDE Terminal Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Void Linux Terminal session active"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun notifyCurrent() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, buildNotification())
    }

    /**
     * Termux-style notification refresh: when no tracked session is running (or
     * pending creation) and no explicit wakelock is held, schedule stopping the
     * service after a grace delay; otherwise rebuild the single persistent
     * notification in place under [NOTIFICATION_ID] (never duplicates).
     */
    @Synchronized
    private fun applySnapshot(snapshot: TerminalSessionManager.RunningSessionsSnapshot) {
        pendingExitConfirmation = false
        mainHandler.removeCallbacks(stopIfIdleRunnable)
        val idle = snapshot.sessions.isEmpty() && !snapshot.hasPending && !isWakeLockAcquired
        if (idle) {
            mainHandler.postDelayed(stopIfIdleRunnable, IDLE_STOP_DELAY_MS)
        } else {
            notifyCurrent()
        }
    }

    private fun buildNotification(
        snapshot: TerminalSessionManager.RunningSessionsSnapshot = TerminalSessionManager.runningSessions.value
    ): android.app.Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val exitIntent = Intent(this, TerminalService::class.java).apply {
            action = ACTION_EXIT
        }
        val exitPendingIntent = PendingIntent.getService(
            this, 1, exitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val wakelockIntent = Intent(this, TerminalService::class.java).apply {
            action = ACTION_WAKELOCK_TOGGLE
        }
        val wakelockPendingIntent = PendingIntent.getService(
            this, 2, wakelockIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val wakelockActionText = if (isWakeLockAcquired) "Release wakelock" else "Acquire wakelock"
        val exitActionText = if (pendingExitConfirmation) "Tap again to exit" else "Exit"

        val sessions = snapshot.sessions
        val first = sessions.firstOrNull()
        val processTitle = first?.title?.takeIf { it.isNotBlank() }
        val workspaceName = first?.workspacePath?.let { path ->
            java.io.File(path).name.takeIf { it.isNotBlank() } ?: path
        }
        val contentText = when {
            sessions.size == 1 -> processTitle ?: "Terminal process running"
            sessions.size > 1 -> "${sessions.size} sessions"
            snapshot.hasPending -> "Starting terminal…"
            isWakeLockAcquired -> "Terminal service running (wake lock held)"
            else -> "Terminal service running"
        }
        val bigText = buildString {
            if (sessions.isNotEmpty()) {
                append("Terminal process running")
                processTitle?.let { append("\n").append(it) }
                workspaceName?.let { append("\nWorkspace: ").append(it) }
                if (sessions.size > 1) append("\n${sessions.size} sessions running")
            } else if (snapshot.hasPending) {
                append("Starting terminal…")
            } else {
                append("No terminal sessions running")
            }
            if (isWakeLockAcquired) append("\n(wake lock held)")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Crest-IDE")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(0, exitActionText, exitPendingIntent)
            .addAction(0, wakelockActionText, wakelockPendingIntent)
            .build()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(stopIfIdleRunnable)
        if (TerminalSessionManager.onRunningSessionsChanged === snapshotListener) {
            TerminalSessionManager.onRunningSessionsChanged = null
        }
        releaseWakeLock()
        TerminalBridgeServer.stop()
        super.onDestroy()
    }
}
