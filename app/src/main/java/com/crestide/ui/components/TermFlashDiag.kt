package com.crestide.ui.components

import android.os.SystemClock
import android.util.Log

/**
 * TEMPORARY diagnostic instrumentation for the terminal/editor black-flash
 * investigation (Layer 5). Logs state/geometry transitions with
 * [SystemClock.elapsedRealtimeNanos] timestamps, gated to a short window
 * (2.5s) after each trigger event so steady-state rendering stays silent.
 * Behavior-neutral: no layout, focus, lifecycle, or rendering changes.
 * Remove this file and its call sites after analysis.
 */
object TermFlashDiag {

    private const val TAG = "TermFlashDiag"
    private const val WINDOW_NANOS = 2_500_000_000L

    @Volatile
    private var windowUntilNanos = 0L

    @Volatile
    private var triggerCounter = 0L

    // First-draw dedupe per surface, reset by triggerCounter (UI thread only).
    private val firstDrawSeenAtTrigger = mutableMapOf<String, Long>()

    // Measure dedupe state (UI thread only).
    private var lastEditorH = -1
    private var lastTermY = Int.MIN_VALUE
    private var lastTermH = -1
    private var lastImeTarget = -1

    /** Opens (or extends) the diagnostic window and always logs. Call on state flips. */
    fun trigger(reason: String) {
        val now = SystemClock.elapsedRealtimeNanos()
        windowUntilNanos = now + WINDOW_NANOS
        triggerCounter++
        Log.i(TAG, "t=$now TRIGGER $reason")
    }

    /** Window-gated log for events inside a diagnostic window. */
    fun log(reason: String) {
        val now = SystemClock.elapsedRealtimeNanos()
        if (now <= windowUntilNanos) {
            Log.i(TAG, "t=$now $reason")
        }
    }

    /** Ungated log for rare events (session attach) that can precede the trigger effect. */
    fun logAlways(reason: String) {
        Log.i(TAG, "t=${SystemClock.elapsedRealtimeNanos()} $reason")
    }

    /**
     * Called from WorkspaceLayout's measure pass. Logs only when a geometry
     * value actually changed; an IME target change opens a fresh window.
     */
    fun logMeasure(
        editorH: Int,
        termY: Int?,
        termH: Int,
        imePx: Int,
        targetPx: Int,
        sourcePx: Int,
        animating: Boolean,
        terminalFocused: Boolean
    ) {
        val termYValue = termY ?: Int.MIN_VALUE
        val imeTargetChanged = targetPx != lastImeTarget
        val geometryChanged = editorH != lastEditorH || termYValue != lastTermY || termH != lastTermH
        if (!imeTargetChanged && !geometryChanged) return

        lastEditorH = editorH
        lastTermY = termYValue
        lastTermH = termH
        if (imeTargetChanged) {
            lastImeTarget = targetPx
            trigger("imeTarget=$targetPx")
        }
        log(
            "measure editorH=$editorH termY=$termY termH=$termH ime=$imePx " +
                "target=$targetPx source=$sourcePx anim=$animating focused=$terminalFocused"
        )
    }

    /** Logs only the first draw per surface after a trigger, then stays silent for that surface. */
    fun onFirstDraw(surface: String) {
        val now = SystemClock.elapsedRealtimeNanos()
        if (now > windowUntilNanos) return
        if (firstDrawSeenAtTrigger[surface] == triggerCounter) return
        firstDrawSeenAtTrigger[surface] = triggerCounter
        Log.i(TAG, "t=$now FIRST_DRAW $surface")
    }

    fun onWebViewSize(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        log("webview size ${oldWidth}x$oldHeight -> ${width}x$height")
    }

    fun onTerminalSize(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        log("terminalView size ${oldWidth}x$oldHeight -> ${width}x$height")
    }
}
