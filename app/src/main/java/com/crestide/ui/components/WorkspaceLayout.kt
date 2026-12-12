package com.crestide.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints

/**
 * Lays out editor, terminal and bottom bar (extra keys + status bar) in one pass.
 * Insets are read only in the measure phase, so keyboard animation never recomposes.
 *
 * During active keyboard sliding, the WebView measurement is frozen at resting height
 * so the browser engine never reflows intermediate frames, allowing the Extra Keys Bar
 * and Terminal to glide at a locked 60/120 FPS.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkspaceLayout(
    showTerminal: Boolean,
    terminalFocused: Boolean,
    splitActive: Boolean = false,
    splitPaneFocused: Boolean = false,
    modifier: Modifier = Modifier,
    editor: @Composable () -> Unit,
    terminal: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit
) {
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    val imeTarget = WindowInsets.imeAnimationTarget
    val imeSource = WindowInsets.imeAnimationSource
    Layout(
        modifier = modifier,
        content = {
            Box(Modifier.layoutId("editor")) { editor() }
            if (showTerminal) Box(Modifier.layoutId("terminal")) { terminal() }
            Box(Modifier.layoutId("bar")) { bottomBar() }
        }
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val loose = Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = h)

        val imePx = ime.getBottom(this)
        val navPx = nav.getBottom(this)
        val targetPx = imeTarget.getBottom(this)
        val sourcePx = imeSource.getBottom(this)
        val isAnimating = targetPx != sourcePx
        val keyboardOpen = imePx > navPx

        val bar = measurables.first { it.layoutId == "bar" }.measure(loose)

        // Live animated positions (60/120 FPS smooth hardware tracking)
        val barY = h - (if (keyboardOpen) imePx else navPx) - bar.height
        val normalTop = h - navPx - bar.height

        // Settled target geometry to avoid re-measuring WebView during continuous animation frames
        val targetKeyboardOpen = targetPx > navPx
        val targetBarY = h - (if (targetKeyboardOpen) targetPx else navPx) - bar.height

        val maxTermH = (if (terminalFocused && targetKeyboardOpen) targetBarY else normalTop).coerceAtLeast(0)
        val termConstraints = Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = maxTermH)
        val term = measurables.firstOrNull { it.layoutId == "terminal" }?.measure(termConstraints)

        val termY = term?.let {
            val y = if (terminalFocused && keyboardOpen) barY - it.height else normalTop - it.height
            y.coerceAtLeast(0)
        }

        val targetTermY = term?.let {
            val y = if (terminalFocused && targetKeyboardOpen) targetBarY - it.height else normalTop - it.height
            y.coerceAtLeast(0)
        }
        val settledEditorH = (if (targetTermY == null) targetBarY else minOf(targetBarY, targetTermY)).coerceAtLeast(0)

        // Every focus case: the editor area (single pane, or both split panes, which fill it
        // by weight) must stop at the bottom bar whenever the keyboard is (or is becoming)
        // open. settledEditorH already encodes that via targetTermY/targetBarY, except when
        // the terminal is *not* focused: then targetTermY = normalTop - term.height prices in
        // a terminal that stays at its resting spot above the bar, so the editor bottom lands
        // at normalTop - behind the keyboard. Cap by targetBarY too, so the editor is squeezed
        // into the visible space above the keyboard and the terminal keeps its resting spot.
        // Keyboard closed: targetBarY == normalTop, cap is a no-op. Terminal focused: unchanged.
        val settledEditorHKbSafe = minOf(settledEditorH, targetBarY)

        // During keyboard opening, freeze editor height so WebView does not DOM-reflow every frame.
        // Freeze at the *settled target* height, not normalTop: freezing at the keyboard-closed
        // height left the lower split pane behind the keyboard, because the settled height never
        // grew back once the animation ended. The target height is constant for the whole
        // animation, so the WebView still does not reflow per frame. Terminal height is subtracted
        // only when it is not focused (a focused terminal already sits below the editor).
        val editorH = if (splitActive && splitPaneFocused) {
            // The lower (secondary) pane is focused: like the focused terminal (whose height
            // comes from targetBarY, line 69), the editor settles at the keyboard-safe height
            // anchored at the top - its bottom lands exactly at the bottom bar's settled top.
            // No placement shift: full height would clamp editorY to 0 (never rises above the
            // keyboard), and shrink+shift double-counted the inset (editor under the bars).
            settledEditorHKbSafe
        } else if (splitActive) {
            // The primary (upper) pane is focused (or the split is side-by-side, where
            // neither pane is "lower"): split keeps its keyboard-closed geometry, exactly
            // like the unfocused terminal above. The lower pane stays at its original
            // position and the keyboard (window is adjustNothing) simply overlays it.
            // Closing the keyboard reveals it again - no restore step needed because the
            // layout never changed.
            (normalTop - (if (!terminalFocused && term != null) term.height else 0)).coerceAtLeast(0)
        } else if (isAnimating && targetPx > sourcePx) {
            (minOf(normalTop, settledEditorHKbSafe) - (if (!terminalFocused && term != null) term.height else 0)).coerceAtLeast(0)
        } else {
            settledEditorHKbSafe
        }

        val ed = measurables.first { it.layoutId == "editor" }
            .measure(Constraints.fixed(w, editorH))

        // The editor stays anchored at the top in every case: the focused-split case above
        // already settled its height to end at the bottom bar's settled top, so no live-IME
        // placement shift is needed (or safe - see the branch comment).
        val editorY = 0

        // TEMP DIAGNOSTIC (Layer 5): window-gated geometry-change logging. No behavior change.
        TermFlashDiag.logMeasure(
            editorH = editorH,
            termY = termY,
            termH = term?.height ?: -1,
            imePx = imePx,
            targetPx = targetPx,
            sourcePx = sourcePx,
            animating = isAnimating,
            terminalFocused = terminalFocused
        )

        layout(w, h) {
            ed.place(0, editorY)
            if (term != null && termY != null) term.place(0, termY)
            bar.place(0, barY)
        }
    }
}
