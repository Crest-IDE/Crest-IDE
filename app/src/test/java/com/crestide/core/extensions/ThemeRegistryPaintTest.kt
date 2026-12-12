package com.crestide.core.extensions

import androidx.compose.ui.graphics.toArgb
import com.crestide.core.extensions.contributions.ThemeRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Paint-alignment guard: the Mythic editor surface colour
 * (`--mythic-editor-bg` CSS var) must equal the Android WebView canvas
 * colour (CrestColors.background) for every built-in theme, otherwise
 * WebView resize repaints show a mismatched strip.
 */
class ThemeRegistryPaintTest {

    @Test
    fun `vs-dark editor css var matches compose canvas background`() {
        val theme = ThemeRegistry().resolve("vs-dark")
        assertEquals("#1E1E1E", theme.mythicCssVarsJson().optString("--mythic-editor-bg"))
        assertEquals(0xFF1E1E1E.toInt(), theme.colors.background.toArgb())
    }

    @Test
    fun `vs-dark gutter var follows editor background`() {
        // Mythic's .mythic-gutter paints --mythic-gutter-bg (stylesheet default
        // #282c34); without an override it bands against the #1E1E1E editor.
        val theme = ThemeRegistry().resolve("vs-dark")
        assertEquals("#1E1E1E", theme.mythicCssVarsJson().optString("--mythic-gutter-bg"))
    }

    @Test
    fun `light and hc-black editor vars match their canvas backgrounds`() {
        val light = ThemeRegistry().resolve("vs")
        assertEquals("#FFFFFF", light.mythicCssVarsJson().optString("--mythic-editor-bg"))
        assertEquals("#FFFFFF", light.mythicCssVarsJson().optString("--mythic-gutter-bg"))
        assertEquals(0xFFFFFFFF.toInt(), light.colors.background.toArgb())

        val hc = ThemeRegistry().resolve("hc-black")
        assertEquals("#000000", hc.mythicCssVarsJson().optString("--mythic-editor-bg"))
        assertEquals("#000000", hc.mythicCssVarsJson().optString("--mythic-gutter-bg"))
        assertEquals(0xFF000000.toInt(), hc.colors.background.toArgb())
    }
}
