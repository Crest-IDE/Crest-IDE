package com.crestide.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.crestide.ui.theme.CrestColors

/**
 * The terminal emulator palette derived from the active Crest theme.
 *
 * This is the ONLY terminal color mapping in the app: PANEL and TAB
 * presentations resolve their colors through the same active
 * [CrestColors] tokens (`terminal.*` / `ansi*`, populated from the VS Code
 * theme by `CrestColors.fromVsCodeTheme`), so both presentations always
 * use identical colors and there is no separate terminal theme system.
 *
 * Values are opaque ARGB ints in Termux emulator order:
 * [ansi] indices 0..15 are the normal + bright ANSI colors, and
 * [emulatorEntries] also covers the special foreground/background/cursor
 * slots (256/257/258, the Termux `TextStyle.COLOR_INDEX_*` values).
 * Text selection has no dedicated slot in the emulator — the renderer
 * draws selected text inverted, so theming foreground/background themes
 * selection as well.
 */
data class TerminalPalette(
    val background: Int,
    val foreground: Int,
    val cursor: Int,
    /** 16 ANSI colors (normal then bright), emulator indices 0..15. */
    val ansi: List<Int>
) {
    /** (emulator palette index, ARGB) pairs to write into the Termux color scheme. */
    fun emulatorEntries(): List<Pair<Int, Int>> =
        ansi.mapIndexed { index, argb -> index to argb } + listOf(
            FOREGROUND_INDEX to foreground,
            BACKGROUND_INDEX to background,
            CURSOR_INDEX to cursor
        )

    companion object {
        // Must match com.termux.terminal.TextStyle.COLOR_INDEX_*.
        const val FOREGROUND_INDEX = 256
        const val BACKGROUND_INDEX = 257
        const val CURSOR_INDEX = 258
    }
}

object TerminalThemeColors {

    fun fromCrestColors(colors: CrestColors): TerminalPalette = TerminalPalette(
        background = colors.terminalBackground.opaqueArgb(),
        foreground = colors.terminalForeground.opaqueArgb(),
        cursor = colors.terminalCursor.opaqueArgb(),
        ansi = listOf(
            colors.ansiBlack,
            colors.ansiRed,
            colors.ansiGreen,
            colors.ansiYellow,
            colors.ansiBlue,
            colors.ansiMagenta,
            colors.ansiCyan,
            colors.ansiWhite,
            colors.ansiBrightBlack,
            colors.ansiBrightRed,
            colors.ansiBrightGreen,
            colors.ansiBrightYellow,
            colors.ansiBrightBlue,
            colors.ansiBrightMagenta,
            colors.ansiBrightCyan,
            colors.ansiBrightWhite
        ).map { it.opaqueArgb() }
    )

    /**
     * The emulator treats a palette value whose top byte is `0xFF` as a
     * direct truecolor, so theme colors must be forced opaque (VS Code
     * themes may carry alpha in 8-digit hex).
     */
    private fun Color.opaqueArgb(): Int = copy(alpha = 1f).toArgb()
}
