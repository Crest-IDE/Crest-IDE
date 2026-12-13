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
                "--mythic-gutter-bg" to "#1E1E1E"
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
                "--mythic-token-variable" to "#001080"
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
                "--mythic-gutter-bg" to "#000000"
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
