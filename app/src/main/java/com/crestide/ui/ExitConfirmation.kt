package com.crestide.ui

import android.os.SystemClock

/**
 * "Double back to exit" bookkeeping for the root of the app.
 *
 * The root [androidx.activity.compose.BackHandler] only ever sees Back presses that
 * no nested handler consumed (drawer, settings, extensions, quick pick, terminal,
 * dialogs), so this class never needs to know about them: it just remembers when the
 * previous unhandled press happened.
 *
 * A press is confirmed — and the caller should finish the activity — only when another
 * press arrives within [timeoutMs] of the first one. A press after the window lapses
 * starts a new confirmation instead of exiting, so a stray tap long after the warning
 * can never quit the IDE.
 *
 * Pure apart from a clock, so the timing rules are unit-testable without Android.
 */
class ExitConfirmation(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime
) {
    private var firstPressAtMs: Long? = null

    /**
     * Records an unhandled Back press.
     *
     * @return true when this press completes a confirmation (the caller should exit);
     *         false when it merely showed/refreshed the warning.
     */
    fun onBackPress(): Boolean {
        val now = elapsedRealtime()
        val first = firstPressAtMs
        // <= : a press exactly at the deadline still counts as "within 2 seconds".
        if (first != null && now - first <= timeoutMs) {
            firstPressAtMs = null
            return true
        }
        // First press, or the previous one lapsed: (re)start the confirmation window.
        firstPressAtMs = now
        return false
    }

    companion object {
        /** Confirmation window: a second Back press this soon exits the app. */
        const val DEFAULT_TIMEOUT_MS = 2_000L

        /** Shown on the first unhandled Back press. */
        const val MESSAGE = "Press back again to exit Crest IDE"
    }
}
