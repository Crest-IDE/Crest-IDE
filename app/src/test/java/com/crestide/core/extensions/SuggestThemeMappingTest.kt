package com.crestide.core.extensions

import com.crestide.core.extensions.contributions.RegisteredTheme
import com.crestide.core.extensions.contributions.ThemeContributionApplier
import com.crestide.core.extensions.contributions.ThemeRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the suggestion-widget theme mapping. The widget used
 * to ignore every theme because Crest never emitted `--mythic-suggest-*` vars.
 */
class SuggestThemeMappingTest {

    private fun parse(json: String): RegisteredTheme =
        ThemeContributionApplier.parseVsCodeThemeFile(
            id = "test",
            label = "Test",
            uiTheme = "dark",
            rawJson = json,
            extensionId = null
        )

    private fun RegisteredTheme.vars(): JSONObject = mythicCssVarsJson()

    @Test
    fun `explicit suggest tokens map straight through`() {
        val vars = parse(
            """
            {
              "colors": {
                "editorSuggestWidget.background": "#112233",
                "editorSuggestWidget.border": "#445566",
                "editorSuggestWidget.foreground": "#DDEEFF",
                "editorSuggestWidget.selectedBackground": "#224466",
                "editorSuggestWidget.selectedForeground": "#FFFFFF",
                "editorSuggestWidget.selectedIconForeground": "#EEFFFF",
                "editorSuggestWidget.highlightForeground": "#55AAFF",
                "editorSuggestWidget.focusHighlightForeground": "#66BBFF",
                "editorSuggestWidget.focusOutline": "#778899",
                "editorSuggestWidgetStatus.foreground": "rgba(221, 238, 255, 0.5)",
                "textLink.foreground": "#123456",
                "textCodeBlock.background": "#00000066",
                "widget.shadow": "rgba(0, 0, 0, 0.3)",
                "symbolIcon.methodForeground": "#AABBCC",
                "symbolIcon.variableForeground": "#BBCCDD",
                "symbolIcon.classForeground": "#CCDDEE"
              }
            }
            """.trimIndent()
        ).vars()

        assertEquals("#112233", vars.optString("--mythic-suggest-bg"))
        assertEquals("#445566", vars.optString("--mythic-suggest-border"))
        assertEquals("#DDEEFF", vars.optString("--mythic-suggest-fg"))
        assertEquals("#224466", vars.optString("--mythic-suggest-selected-bg"))
        assertEquals("#FFFFFF", vars.optString("--mythic-suggest-selected-fg"))
        assertEquals("#EEFFFF", vars.optString("--mythic-suggest-selected-icon-fg"))
        assertEquals("#55AAFF", vars.optString("--mythic-suggest-highlight-fg"))
        assertEquals("#66BBFF", vars.optString("--mythic-suggest-focus-highlight-fg"))
        assertEquals("#778899", vars.optString("--mythic-suggest-focus-outline"))
        assertEquals("rgba(221, 238, 255, 0.5)", vars.optString("--mythic-suggest-status-fg"))
        assertEquals("#123456", vars.optString("--mythic-suggest-link-fg"))
        assertEquals("#00000066", vars.optString("--mythic-suggest-code-bg"))
        assertEquals("0 2px 8px rgba(0, 0, 0, 0.3)", vars.optString("--mythic-suggest-shadow"))
        assertEquals("#AABBCC", vars.optString("--mythic-symbol-method-fg"))
        assertEquals("#BBCCDD", vars.optString("--mythic-symbol-variable-fg"))
        assertEquals("#CCDDEE", vars.optString("--mythic-symbol-class-fg"))
    }

    @Test
    fun `partial theme derives suggest colors from editor and list tokens`() {
        val vars = parse(
            """
            {
              "type": "dark",
              "colors": {
                "editor.background": "#101010",
                "editor.foreground": "#EEEEEE",
                "editorWidget.background": "#202020",
                "editorWidget.border": "#303030",
                "list.activeSelectionBackground": "#404040",
                "list.hoverBackground": "#505050",
                "list.highlightForeground": "#606060"
              }
            }
            """.trimIndent()
        ).vars()

        assertEquals("#202020", vars.optString("--mythic-suggest-bg"))
        assertEquals("#303030", vars.optString("--mythic-suggest-border"))
        assertEquals("#EEEEEE", vars.optString("--mythic-suggest-fg"))
        assertEquals("#404040", vars.optString("--mythic-suggest-selected-bg"))
        assertEquals("#505050", vars.optString("--mythic-suggest-hover-bg"))
        assertEquals("#606060", vars.optString("--mythic-suggest-highlight-fg"))
        assertEquals("#FFFFFF", vars.optString("--mythic-suggest-focus-highlight-fg"))
        assertEquals("rgba(238, 238, 238, 0.50)", vars.optString("--mythic-suggest-status-fg"))
        assertEquals("#FFFFFF", vars.optString("--mythic-suggest-selected-fg"))
        assertEquals("#FFFFFF", vars.optString("--mythic-suggest-selected-icon-fg"))
        assertEquals("#007ACC", vars.optString("--mythic-suggest-focus-outline"))
        assertEquals("#B180D7", vars.optString("--mythic-symbol-method-fg"))
    }

    @Test
    fun `light theme with only editor tokens still gets a light suggest palette`() {
        val vars = parse(
            """
            {
              "type": "light",
              "colors": {
                "editor.background": "#FFFFFF",
                "editor.foreground": "#1F1F1F"
              }
            }
            """.trimIndent()
        ).vars()

        assertEquals("#FFFFFF", vars.optString("--mythic-suggest-bg"))
        assertEquals("#1F1F1F", vars.optString("--mythic-suggest-fg"))
        assertEquals("#0060C0", vars.optString("--mythic-suggest-selected-bg"))
        assertEquals("#FFFFFF", vars.optString("--mythic-suggest-selected-fg"))
        assertEquals("rgba(31, 31, 31, 0.20)", vars.optString("--mythic-suggest-border"))
        assertEquals("rgba(31, 31, 31, 0.08)", vars.optString("--mythic-suggest-hover-bg"))
        assertEquals("rgba(31, 31, 31, 0.08)", vars.optString("--mythic-suggest-code-bg"))
        assertEquals("rgba(31, 31, 31, 0.50)", vars.optString("--mythic-suggest-status-fg"))
    }

    @Test
    fun `themes without suggestion or editor tokens get type-aware fallback palettes`() {
        val light = parse("{ \"type\": \"light\", \"colors\": {} }").vars()
        assertEquals("#FFFFFF", light.optString("--mythic-suggest-bg"))
        assertEquals("#1F1F1F", light.optString("--mythic-suggest-fg"))
        assertEquals("#0060C0", light.optString("--mythic-suggest-selected-bg"))
        assertEquals("#FFFFFF", light.optString("--mythic-suggest-selected-fg"))
        assertEquals("rgba(31, 31, 31, 0.08)", light.optString("--mythic-suggest-hover-bg"))

        val dark = parse("{ \"type\": \"dark\", \"colors\": {} }").vars()
        assertEquals("#252526", dark.optString("--mythic-suggest-bg"))
        assertEquals("#CCCCCC", dark.optString("--mythic-suggest-fg"))
        assertEquals("#04395E", dark.optString("--mythic-suggest-selected-bg"))

        val highContrast = parse("{ \"type\": \"hc-black\", \"colors\": {} }").vars()
        assertEquals("#000000", highContrast.optString("--mythic-suggest-bg"))
        assertEquals("#FFFFFF", highContrast.optString("--mythic-suggest-fg"))
        assertEquals("#FFFFFF", highContrast.optString("--mythic-suggest-selected-bg"))
        assertEquals("#000000", highContrast.optString("--mythic-suggest-selected-fg"))
        assertEquals("#FFFFFF", highContrast.optString("--mythic-suggest-border"))
        assertEquals("#000000", highContrast.optString("--mythic-suggest-focus-outline"))
        assertEquals("none", highContrast.optString("--mythic-suggest-shadow"))
    }

    @Test
    fun `rgba helper converts hex and preserves existing alpha values`() {
        assertEquals("rgba(255, 0, 16, 0.20)", ThemeContributionApplier.rgbaFromHex("#FF0010", 0.2))
        assertEquals("rgba(255, 255, 255, 0.50)", ThemeContributionApplier.rgbaFromHex("#fff", 0.5))
        assertNull(ThemeContributionApplier.rgbaFromHex("rgba(1, 2, 3, 0.5)", 0.2))
        assertNull(ThemeContributionApplier.rgbaFromHex("red", 0.2))
    }

    @Test
    fun `built-in themes share the same complete suggest palette`() {
        val registry = ThemeRegistry()
        val themes = listOf("vs-dark", "vs", "hc-black").map { registry.resolve(it) }

        val keySets = themes.map { theme ->
            theme.mythicCssVars.keys.filter { it.startsWith("--mythic-suggest-") }.toSet()
        }
        assertEquals(keySets[0], keySets[1])
        assertEquals(keySets[0], keySets[2])
        assertTrue(
            keySets[0].containsAll(
                setOf(
                    "--mythic-suggest-bg",
                    "--mythic-suggest-border",
                    "--mythic-suggest-fg",
                    "--mythic-suggest-selected-bg",
                    "--mythic-suggest-selected-fg",
                    "--mythic-suggest-selected-icon-fg",
                    "--mythic-suggest-hover-bg",
                    "--mythic-suggest-highlight-fg",
                    "--mythic-suggest-focus-highlight-fg",
                    "--mythic-suggest-status-fg",
                    "--mythic-suggest-focus-outline",
                    "--mythic-suggest-link-fg",
                    "--mythic-suggest-code-bg",
                    "--mythic-suggest-shadow"
                )
            )
        )
    }

    @Test
    fun `built-in selection colors remain readable across themes`() {
        val registry = ThemeRegistry()
        val dark = registry.resolve("vs-dark").mythicCssVars
        val light = registry.resolve("vs").mythicCssVars
        val contrast = registry.resolve("hc-black").mythicCssVars
        assertEquals("#252526", dark["--mythic-suggest-bg"])
        assertEquals("#F3F3F3", light["--mythic-suggest-bg"])
        assertEquals("#3B3B3B", light["--mythic-suggest-fg"])
        assertEquals("#FFFFFF", contrast["--mythic-suggest-selected-bg"])
        assertEquals(contrast["--mythic-suggest-bg"], contrast["--mythic-suggest-selected-fg"])
        for (theme in listOf(dark, light, contrast)) {
            assertFalse(theme["--mythic-suggest-focus-highlight-fg"] == theme["--mythic-suggest-selected-bg"])
        }
    }

    @Test
    fun `explicit overrides win and translucent selections inherit surface contrast`() {
        val vars = parse("""{
            "type": "light",
            "colors": {
                "editorSuggestWidget.background": "#FFFFFF",
                "editorWidget.background": "#EEEEEE",
                "editorSuggestWidget.foreground": null,
                "editor.foreground": "#111111",
                "quickInputList.focusBackground": "#00000015",
                "list.activeSelectionBackground": "#222222",
                "scrollbarSlider.background": "#44444477"
            }
        }""").vars()
        assertEquals("#FFFFFF", vars.getString("--mythic-suggest-bg"))
        assertEquals("#111111", vars.getString("--mythic-suggest-fg"))
        assertEquals("#00000015", vars.getString("--mythic-suggest-selected-bg"))
        assertEquals("#000000", vars.getString("--mythic-suggest-selected-fg"))
        assertEquals("#000000", vars.getString("--mythic-suggest-focus-highlight-fg"))
        assertEquals("#44444477", vars.getString("--mythic-scrollbar-slider-bg"))
    }
}
