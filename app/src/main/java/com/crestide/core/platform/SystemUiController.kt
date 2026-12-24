package com.crestide.core.platform

import android.app.Activity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Centralized Android *system* bar visibility controller for Crest.
 *
 * Scope is deliberately narrow: it hides and shows the platform **status bar**
 * only. The navigation bar is never touched — [com.crestide.ui.components.WorkspaceLayout]
 * derives its "keyboard closed" baseline from `WindowInsets.navigationBars`, and
 * hiding it would move the bottom bar under the gesture area while the keyboard
 * is down. Crest's own workbench status bar
 * ([com.crestide.ui.components.CrestStatusBar]) and the Termux extra keys toolbar
 * are Compose content and are not affected here.
 *
 * The window stays edge-to-edge (`enableEdgeToEdge()` in MainActivity) in both
 * states, so content keeps drawing under the bars and Compose keeps reporting real
 * insets: hiding the status bar makes `WindowInsets.statusBars` collapse to its
 * cutout-derived value, which is exactly what `statusBarsPadding()` needs.
 */
object SystemUiController {

    /**
     * Applies the status bar preference to [activity]'s window.
     *
     * Safe to call repeatedly and from composition effects: every call is
     * idempotent, allocates nothing beyond the controller lookup, and never
     * touches view focus or the keyboard.
     *
     * @param hideStatusBar `true` hides the status bar, `false` shows it.
     * @param darkTheme the currently applied editor/workbench theme darkness; used
     *   to keep the status bar icons readable (light icons on dark backgrounds).
     */
    fun apply(
        activity: Activity,
        hideStatusBar: Boolean,
        darkTheme: Boolean
    ) {
        val window = activity.window
        val decorView = window.decorView
        val controller = WindowCompat.getInsetsController(window, decorView)

        // Icon contrast (`setSystemBarsAppearance`) is recomputed on every call so a
        // theme switch after the bar was hidden still leaves readable icons once the
        // bar is shown again. Only the status bar is touched: the navigation bar is
        // deliberately left on the system's own appearance decision.
        controller.isAppearanceLightStatusBars = !darkTheme

        // Non-sticky hide: a swipe from the top reveals the bar temporarily instead
        // of leaving the app unable to show it at all.
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        if (hideStatusBar) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }

        // Visibility changes do not necessarily re-dispatch insets on their own; a
        // fresh pass is what lets statusBarsPadding() collapse/restore immediately
        // instead of on the next unrelated layout change.
        ViewCompat.requestApplyInsets(decorView)
    }
}
