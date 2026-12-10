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

        // During keyboard opening, freeze editor height so WebView does not DOM-reflow every frame.
        // Freeze at the *settled target* height, not normalTop: freezing at the keyboard-closed
        // height left the lower split pane behind the keyboard, because the settled height never
        // grew back once the animation ended. The target height is constant for the whole
        // animation, so the WebView still does not reflow per frame.
        val editorH = if (isAnimating && targetPx > sourcePx) {
            (minOf(normalTop, settledEditorH) - (if (!terminalFocused && term != null) term.height else 0)).coerceAtLeast(0)
        } else {
            settledEditorH
        }

        val ed = measurables.first { it.layoutId == "editor" }
            .measure(Constraints.fixed(w, editorH))

        layout(w, h) {
            ed.place(0, 0)
            if (term != null && termY != null) term.place(0, termY)
            bar.place(0, barY)
        }
    }
}
