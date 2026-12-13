package com.crestide.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.crestide.ui.theme.CrestColors
import com.crestide.ui.theme.DarkCrestColors
import com.crestide.ui.theme.LightCrestColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for theme-driven terminal colors.
 *
 * Both terminal presentations (split PANEL and editor TAB) must resolve
 * through the single [TerminalThemeColors] mapping of the active
 * [CrestColors] — no hardcoded dark colors, no separate terminal theme.
 * These tests pin: dark and light palettes, ANSI normal/bright ordering
 * into emulator indices 0..15, the special fg/bg/cursor slots (256/257/258),
 * alpha forcing (the emulator treats non-0xFF top bytes as indexed), and
 * extraction of VS Code `terminal.*` keys by the theme system.
 */
class TerminalThemeColorsTest {

    @Test
    fun `dark theme maps background foreground cursor and all 16 ANSI colors`() {
        val palette = TerminalThemeColors.fromCrestColors(DarkCrestColors)

        assertEquals(0xFF1E1E1E.toInt(), palette.background)
        assertEquals(DarkCrestColors.terminalForeground.toArgb(), palette.foreground)
        assertEquals(DarkCrestColors.terminalCursor.toArgb(), palette.cursor)
        assertEquals(16, palette.ansi.size)
        assertEquals(DarkCrestColors.ansiBlack.toArgb(), palette.ansi[0])
        assertEquals(DarkCrestColors.ansiRed.toArgb(), palette.ansi[1])
        assertEquals(DarkCrestColors.ansiGreen.toArgb(), palette.ansi[2])
        assertEquals(DarkCrestColors.ansiYellow.toArgb(), palette.ansi[3])
        assertEquals(DarkCrestColors.ansiBlue.toArgb(), palette.ansi[4])
        assertEquals(DarkCrestColors.ansiMagenta.toArgb(), palette.ansi[5])
        assertEquals(DarkCrestColors.ansiCyan.toArgb(), palette.ansi[6])
        assertEquals(DarkCrestColors.ansiWhite.toArgb(), palette.ansi[7])
        // Bright range occupies indices 8..15 in the same hue order.
        assertEquals(DarkCrestColors.ansiBrightBlack.toArgb(), palette.ansi[8])
        assertEquals(DarkCrestColors.ansiBrightRed.toArgb(), palette.ansi[9])
        assertEquals(DarkCrestColors.ansiBrightGreen.toArgb(), palette.ansi[10])
        assertEquals(DarkCrestColors.ansiBrightYellow.toArgb(), palette.ansi[11])
        assertEquals(DarkCrestColors.ansiBrightBlue.toArgb(), palette.ansi[12])
        assertEquals(DarkCrestColors.ansiBrightMagenta.toArgb(), palette.ansi[13])
        assertEquals(DarkCrestColors.ansiBrightCyan.toArgb(), palette.ansi[14])
        assertEquals(DarkCrestColors.ansiBrightWhite.toArgb(), palette.ansi[15])
    }

    @Test
    fun `light theme yields a light palette readable on white`() {
        val palette = TerminalThemeColors.fromCrestColors(LightCrestColors)

        assertEquals(0xFFFFFFFF.toInt(), palette.background)
        assertEquals(LightCrestColors.terminalForeground.toArgb(), palette.foreground)
        // On a light background, "white" ANSI text must be a dark grey,
        // and black must stay black (not the dark theme's values).
        assertEquals(0xFF555555.toInt(), palette.ansi[7])
        assertEquals(0xFF000000.toInt(), palette.ansi[0])
        assertEquals(LightCrestColors.ansiBrightWhite.toArgb(), palette.ansi[15])
        assertTrue(palette.background != TerminalThemeColors.fromCrestColors(DarkCrestColors).background)
    }

    @Test
    fun `emulator entries cover ANSI 0-15 plus foreground background cursor slots`() {
        val palette = TerminalThemeColors.fromCrestColors(DarkCrestColors)
        val entries = palette.emulatorEntries()

        assertEquals((0..15).toList() + listOf(256, 257, 258), entries.map { it.first })
        assertEquals(palette.foreground, entries.first { it.first == 256 }.second)
        assertEquals(palette.background, entries.first { it.first == 257 }.second)
        assertEquals(palette.cursor, entries.first { it.first == 258 }.second)
        assertEquals(palette.ansi[1], entries.first { it.first == 1 }.second)
    }

    @Test
    fun `custom theme colors flow through exactly and alpha is forced opaque`() {
        val custom = DarkCrestColors.copy(
            terminalBackground = Color(0x80112233),
            terminalForeground = Color(0xFF445566),
            ansiRed = Color(0x80778899)
        )

        val palette = TerminalThemeColors.fromCrestColors(custom)

        assertEquals(0xFF112233.toInt(), palette.background)
        assertEquals(0xFF445566.toInt(), palette.foreground)
        assertEquals(0xFF778899.toInt(), palette.ansi[1])
        // Every entry is opaque: the emulator reads a non-0xFF top byte as
        // "indexed color", so alpha < 1 would corrupt rendering.
        assertTrue(palette.emulatorEntries().all { (it.second ushr 24) == 0xFF })
    }

    @Test
    fun `VS Code terminal keys are extracted into CrestColors`() {
        val colors = CrestColors.fromVsCodeTheme(
            colors = mapOf(
                "terminal.background" to "#010203",
                "terminal.foreground" to "#A0A0A0",
                "terminalCursor.foreground" to "#FF00FF",
                "terminal.ansiRed" to "#123456",
                "terminal.ansiBrightBlue" to "#654321",
                "terminal.ansiGreen" to "#00FF00",
                "terminal.ansiYellow" to "#FFFF00"
            ),
            uiTheme = "dark"
        )

        assertEquals(Color(0xFF010203), colors.terminalBackground)
        assertEquals(Color(0xFFA0A0A0), colors.terminalForeground)
        assertEquals(Color(0xFFFF00FF), colors.terminalCursor)
        assertEquals(Color(0xFF123456), colors.ansiRed)
        assertEquals(Color(0xFF654321), colors.ansiBrightBlue)
        // ansiGreen/ansiYellow stay in sync with the accent tokens that
        // existing UI already used for the same theme keys.
        assertEquals(Color(0xFF00FF00), colors.ansiGreen)
        assertEquals(colors.ansiGreen, colors.accentGreen)
        assertEquals(colors.ansiYellow, colors.accentYellow)
        // Unspecified keys fall back to the dark base palette.
        assertEquals(DarkCrestColors.ansiBlue, colors.ansiBlue)
        assertEquals(DarkCrestColors.ansiBrightWhite, colors.ansiBrightWhite)
    }

    @Test
    fun `VS Code theme extraction falls back to the light palette for light themes`() {
        val colors = CrestColors.fromVsCodeTheme(colors = emptyMap(), uiTheme = "light")

        assertEquals(LightCrestColors.terminalBackground, colors.terminalBackground)
        assertEquals(LightCrestColors.ansiWhite, colors.ansiWhite)
        assertEquals(LightCrestColors.ansiBrightGreen, colors.ansiBrightGreen)
        assertFalseDarkBackground(colors)
    }

    private fun assertFalseDarkBackground(colors: CrestColors) {
        assertEquals(0xFFFFFFFF.toInt(), colors.terminalBackground.toArgb())
    }

    @Test
    fun `both presentations resolve through the same single palette mapping`() {
        // There is no per-presentation color API: PANEL and TAB both call
        // fromCrestColors(activeTheme.colors). Pin that the mapping is
        // presentation-independent and deterministic for a given theme.
        val colors = LightCrestColors
        val expected = TerminalThemeColors.fromCrestColors(colors)

        TerminalPresentation.entries.forEach { presentation ->
            val palette = when (presentation) {
                TerminalPresentation.PANEL,
                TerminalPresentation.TAB -> TerminalThemeColors.fromCrestColors(colors)
            }
            assertEquals(expected, palette)
            assertEquals(expected.emulatorEntries(), palette.emulatorEntries())
        }
    }

    @Test
    fun `switching themes changes the palette without needing a new mapping`() {
        val dark = TerminalThemeColors.fromCrestColors(DarkCrestColors)
        val light = TerminalThemeColors.fromCrestColors(LightCrestColors)

        assertTrue(dark != light)
        assertTrue(dark.background != light.background)
        assertTrue(dark.foreground != light.foreground)
        assertTrue(dark.ansi != light.ansi)
    }
}
