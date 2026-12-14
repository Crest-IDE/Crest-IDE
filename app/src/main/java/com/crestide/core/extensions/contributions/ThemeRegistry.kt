package com.crestide.core.extensions.contributions

import com.crestide.ui.theme.CrestColors
import com.crestide.ui.theme.DarkCrestColors
import com.crestide.ui.theme.LightCrestColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * Resolved IDE + Mythic Editor theme definition.
 */
data class RegisteredTheme(
    val id: String,
    val label: String,
    val uiTheme: String,
    val colors: CrestColors,
    val mythicCssVars: Map<String, String> = emptyMap(),
    val extensionId: String? = null
) {
    fun mythicCssVarsJson(): JSONObject = JSONObject().apply {
        mythicCssVars.forEach { (k, v) -> put(k, v) }
    }
}

/**
 * Reactive registry of built-in and extension-contributed VS Code-compatible themes.
 */
class ThemeRegistry {

    private val builtInThemes = listOf(
        RegisteredTheme(
            id = "vs-dark",
            label = "Dark+ (default dark)",
            uiTheme = "dark",
            colors = DarkCrestColors,
            // Aligns the Mythic surface with the Android WebView canvas colour
            // (DarkCrestColors.background) so resize repaints are invisible.
            // Without this the surface falls back to the CSS default #282c34.
            // The gutter var must follow: Mythic's .mythic-gutter paints
            // --mythic-gutter-bg (stylesheet default #282c34), so overriding
            // only the editor bg leaves a visible band behind line numbers.
            mythicCssVars = mapOf(
                "--mythic-editor-bg" to "#1E1E1E",
                "--mythic-gutter-bg" to "#1E1E1E",
                "--mythic-suggest-bg" to "#252526",
                "--mythic-suggest-border" to "rgba(204, 204, 204, 0.2)",
                "--mythic-suggest-fg" to "#CCCCCC",
                "--mythic-suggest-selected-bg" to "#04395E",
                "--mythic-suggest-selected-fg" to "#FFFFFF",
                "--mythic-suggest-selected-icon-fg" to "#FFFFFF",
                "--mythic-suggest-hover-bg" to "#2A2D2E",
                "--mythic-suggest-highlight-fg" to "#2AAAFF",
                "--mythic-suggest-focus-highlight-fg" to "#2AAAFF",
                "--mythic-suggest-status-fg" to "rgba(204, 204, 204, 0.5)",
                "--mythic-suggest-focus-outline" to "#007ACC",
                "--mythic-suggest-link-fg" to "#3794FF",
                "--mythic-suggest-code-bg" to "#0A0A0A66",
                "--mythic-suggest-shadow" to "0 2px 8px rgba(0, 0, 0, 0.36)",
                "--mythic-symbol-method-fg" to "#B180D7",
                "--mythic-symbol-variable-fg" to "#75BEFF",
                "--mythic-symbol-class-fg" to "#EE9D28"
            )
        ),
        RegisteredTheme(
            id = "vs",
            label = "Light+ (default light)",
            uiTheme = "light",
            colors = LightCrestColors,
            mythicCssVars = mapOf(
                "--mythic-editor-bg" to "#FFFFFF",
                "--mythic-editor-fg" to "#1F1F1F",
                "--mythic-selection-bg" to "#ADD6FF",
                "--mythic-line-highlight-bg" to "#F3F3F3",
                "--mythic-cursor-color" to "#000000",
                "--mythic-gutter-bg" to "#FFFFFF",
                "--mythic-gutter-fg" to "#6E7681",
                "--mythic-gutter-active-fg" to "#1F1F1F",
                "--mythic-token-keyword" to "#AF00DB",
                "--mythic-token-string" to "#A31515",
                "--mythic-token-comment" to "#008000",
                "--mythic-token-number" to "#098658",
                "--mythic-token-function" to "#795E26",
                "--mythic-token-type" to "#267F99",
                "--mythic-token-variable" to "#001080",
                "--mythic-suggest-bg" to "#F3F3F3",
                "--mythic-suggest-border" to "rgba(59, 59, 59, 0.2)",
                "--mythic-suggest-fg" to "#3B3B3B",
                "--mythic-suggest-selected-bg" to "#0060C0",
                "--mythic-suggest-selected-fg" to "#FFFFFF",
                "--mythic-suggest-hover-bg" to "#E8E8E8",
                "--mythic-suggest-highlight-fg" to "#0066BF",
                "--mythic-suggest-focus-highlight-fg" to "#FFFFFF",
                "--mythic-suggest-status-fg" to "rgba(59, 59, 59, 0.5)",
                "--mythic-suggest-focus-outline" to "#0090F1",
                "--mythic-suggest-link-fg" to "#006AB1",
                "--mythic-suggest-code-bg" to "#DCDCDC66",
                "--mythic-suggest-shadow" to "0 2px 8px rgba(0, 0, 0, 0.16)",
                "--mythic-suggest-selected-icon-fg" to "#FFFFFF",
                "--mythic-symbol-method-fg" to "#652D90",
                "--mythic-symbol-variable-fg" to "#007ACC",
                "--mythic-symbol-class-fg" to "#D67E00"
            )
        ),
        RegisteredTheme(
            id = "hc-black",
            label = "Default High Contrast",
            uiTheme = "hc-black",
            colors = DarkCrestColors.copy(
                background = androidx.compose.ui.graphics.Color.Black,
                surface = androidx.compose.ui.graphics.Color.Black,
                activityBarBg = androidx.compose.ui.graphics.Color.Black,
                terminalBackground = androidx.compose.ui.graphics.Color.Black
            ),
            mythicCssVars = mapOf(
                "--mythic-editor-bg" to "#000000",
                "--mythic-editor-fg" to "#FFFFFF",
                "--mythic-gutter-bg" to "#000000",
                "--mythic-suggest-bg" to "#0C141F",
                "--mythic-suggest-border" to "#FFFFFF",
                "--mythic-suggest-fg" to "#FFFFFF",
                "--mythic-suggest-selected-bg" to "#FFFFFF",
                "--mythic-suggest-selected-fg" to "#0C141F",
                "--mythic-suggest-hover-bg" to "rgba(255, 255, 255, 0.1)",
                "--mythic-suggest-highlight-fg" to "#FFFFFF",
                "--mythic-suggest-focus-highlight-fg" to "#0C141F",
                "--mythic-suggest-status-fg" to "#FFFFFF",
                "--mythic-suggest-focus-outline" to "#0C141F",
                "--mythic-suggest-link-fg" to "#21A6FF",
                "--mythic-suggest-code-bg" to "#000000",
                "--mythic-suggest-shadow" to "none",
                "--mythic-suggest-selected-icon-fg" to "#0C141F",
                "--mythic-symbol-method-fg" to "#B180D7",
                "--mythic-symbol-variable-fg" to "#75BEFF",
                "--mythic-symbol-class-fg" to "#EE9D28"
            )
        )
    )

    private val _themes = MutableStateFlow(builtInThemes)
    val themes: StateFlow<List<RegisteredTheme>> = _themes.asStateFlow()

    @Synchronized
    fun register(theme: RegisteredTheme) {
        _themes.update { current ->
            current.filterNot { it.id == theme.id } + theme
        }
    }

    @Synchronized
    fun unregisterByExtension(extensionId: String) {
        _themes.update { current ->
            current.filterNot { it.extensionId == extensionId }
        }
    }

    fun resolve(themeId: String): RegisteredTheme {
        return _themes.value.firstOrNull { it.id == themeId } ?: builtInThemes.first()
    }
}
