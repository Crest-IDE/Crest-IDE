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
                "editorSuggestWidget.highlightForeground": "#55AAFF",
                "editorSuggestWidget.focusHighlightForeground": "#66BBFF",
                "editorSuggestWidget.focusOutline": "#778899",
                "editorSuggestWidgetStatus.foreground": "rgba(221, 238, 255, 0.5)",
                "textLink.foreground": "#123456",
                "textCodeBlock.background": "#00000066",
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
        assertEquals("#55AAFF", vars.optString("--mythic-suggest-highlight-fg"))
        assertEquals("#66BBFF", vars.optString("--mythic-suggest-focus-highlight-fg"))
        assertEquals("#778899", vars.optString("--mythic-suggest-focus-outline"))
        assertEquals("rgba(221, 238, 255, 0.5)", vars.optString("--mythic-suggest-status-fg"))
        assertEquals("#123456", vars.optString("--mythic-suggest-link-fg"))
        assertEquals("#00000066", vars.optString("--mythic-suggest-code-bg"))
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
        assertEquals("#606060", vars.optString("--mythic-suggest-focus-highlight-fg"))
        assertEquals("rgba(238, 238, 238, 0.50)", vars.optString("--mythic-suggest-status-fg"))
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
        assertEquals("rgba(31, 31, 31, 0.20)", vars.optString("--mythic-suggest-border"))
        assertEquals("rgba(31, 31, 31, 0.08)", vars.optString("--mythic-suggest-hover-bg"))
        assertEquals("rgba(31, 31, 31, 0.08)", vars.optString("--mythic-suggest-code-bg"))
        assertEquals("rgba(31, 31, 31, 0.50)", vars.optString("--mythic-suggest-status-fg"))
    }

    @Test
    fun `theme without palette emits no suggest tokens`() {
        val vars = parse("""{ "colors": {} }""").vars()

        val suggestKeys = vars.keys().asSequence().filter { it.startsWith("--mythic-suggest-") }.toList()
        assertTrue(suggestKeys.toString(), suggestKeys.isEmpty())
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
                    "--mythic-suggest-hover-bg",
                    "--mythic-suggest-highlight-fg",
                    "--mythic-suggest-focus-highlight-fg",
                    "--mythic-suggest-status-fg",
                    "--mythic-suggest-focus-outline",
                    "--mythic-suggest-link-fg",
                    "--mythic-suggest-code-bg"
                )
            )
        )
    }

    @Test
    fun `switching themes replaces every applied suggest variable`() {
        val registry = ThemeRegistry()

        fun apply(themeId: String, target: MutableMap<String, String>) {
            target.clear()
            registry.resolve(themeId).mythicCssVars
                .filterKeys { it.startsWith("--mythic-suggest-") }
                .forEach { (key, value) -> target[key] = value }
        }

        val target = linkedMapOf<String, String>()
        apply("vs-dark", target)
        val darkKeys = target.keys.toSet()
        assertEquals("#252526", target["--mythic-suggest-bg"])

        apply("vs", target)
        assertEquals(darkKeys, target.keys.toSet())
        assertEquals("#F3F3F3", target["--mythic-suggest-bg"])
        assertEquals("#3B3B3B", target["--mythic-suggest-fg"])

        apply("hc-black", target)
        assertEquals(darkKeys, target.keys.toSet())
        assertEquals("#0C141F", target["--mythic-suggest-bg"])
        assertEquals("#FFFFFF", target["--mythic-suggest-selected-bg"])
        assertFalse(target.containsValue("#252526"))
    }
}
