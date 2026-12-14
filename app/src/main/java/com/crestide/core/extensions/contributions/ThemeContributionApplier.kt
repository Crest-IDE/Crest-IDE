package com.crestide.core.extensions.contributions

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.crestide.core.extensions.model.Disposable
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.core.logger.AppLogger
import com.crestide.ui.theme.CrestColors
import com.crestide.ui.theme.parseVsCodeHexColor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Loads VS Code-compatible theme JSON files (`colors` + `tokenColors`) declared
 * in `contributes.themes` into [ThemeRegistry], returning a [Disposable] for cleanup.
 */
class ThemeContributionApplier(
    private val themeRegistry: ThemeRegistry
) : ContributionApplier {

    override fun apply(extension: InstalledExtension): Disposable {
        val themes = extension.manifest.contributes.themes
        if (themes.isEmpty()) return Disposable {}

        val canonicalRoot = extension.rootDir.canonicalFile
        var registeredCount = 0

        themes.forEach { contrib ->
            runCatching {
                val themeFile = File(extension.rootDir, contrib.path).canonicalFile
                require(themeFile.toPath().startsWith(canonicalRoot.toPath())) {
                    "Theme path escapes extension root: ${contrib.path}"
                }
                require(themeFile.exists() && themeFile.isFile) {
                    "Theme file not found: ${contrib.path}"
                }

                val parsed = parseVsCodeThemeFile(
                    id = contrib.id,
                    label = contrib.label,
                    uiTheme = contrib.uiTheme,
                    rawJson = themeFile.readText(),
                    extensionId = extension.id
                )
                themeRegistry.register(parsed)
                registeredCount++
            }.onFailure { err ->
                AppLogger.w(TAG, "Failed to load theme '${contrib.id}' from '${extension.id}': ${err.message}")
            }
        }

        if (registeredCount > 0) {
            AppLogger.i(TAG, "Registered $registeredCount theme(s) from '${extension.id}'")
        }

        return Disposable {
            themeRegistry.unregisterByExtension(extension.id)
        }
    }

    companion object {
        private const val TAG = "ThemeApplier"

        internal fun parseVsCodeThemeFile(
            id: String,
            label: String,
            uiTheme: String,
            rawJson: String,
            extensionId: String?
        ): RegisteredTheme {
            val root = JSONObject(rawJson)
            val colorsObj = root.optJSONObject("colors")
            val colorsMap = buildMap {
                if (colorsObj != null) {
                    val keys = colorsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = colorsObj.optString(k).trim()
                        if (!colorsObj.isNull(k) && v.isNotEmpty()) put(k, v)
                    }
                }
            }

            val effectiveUiTheme = root.optString("type").trim().ifEmpty { uiTheme }
            val crestColors = CrestColors.fromVsCodeTheme(colorsMap, effectiveUiTheme)
            val mythicVars = buildMythicCssVars(colorsMap, root.optJSONArray("tokenColors"), effectiveUiTheme)

            return RegisteredTheme(
                id = id,
                label = label,
                uiTheme = effectiveUiTheme,
                colors = crestColors,
                mythicCssVars = mythicVars,
                extensionId = extensionId
            )
        }

        private fun buildMythicCssVars(
            colors: Map<String, String>,
            tokenColors: JSONArray?,
            uiTheme: String
        ): Map<String, String> {
            val vars = linkedMapOf<String, String>()

            fun mapColor(vsCodeKey: String, cssVar: String) {
                val value = colors[vsCodeKey]
                if (!value.isNullOrBlank()) vars[cssVar] = value
            }

            mapColor("editor.background", "--mythic-editor-bg")
            mapColor("editor.foreground", "--mythic-editor-fg")
            mapColor("editor.selectionBackground", "--mythic-selection-bg")
            mapColor("editor.lineHighlightBackground", "--mythic-line-highlight-bg")
            mapColor("editor.lineHighlightBorder", "--mythic-line-highlight-border")
            mapColor("editorCursor.foreground", "--mythic-cursor-color")
            mapColor("editorGutter.background", "--mythic-gutter-bg")
            mapColor("editorLineNumber.foreground", "--mythic-gutter-fg")
            mapColor("editorLineNumber.activeForeground", "--mythic-gutter-active-fg")
            mapColor("editorIndentGuide.background1", "--mythic-indent-guide-color")
            mapColor("editorIndentGuide.activeBackground1", "--mythic-indent-guide-active-color")
            mapColor("editorBracketMatch.border", "--mythic-bracket-match-border")
            mapColor("editorBracketMatch.background", "--mythic-bracket-match-bg")
            mapColor("scrollbarSlider.background", "--mythic-scrollbar-slider-bg")
            mapColor("scrollbarSlider.hoverBackground", "--mythic-scrollbar-slider-hover-bg")
            vars.putAll(suggestionCssVars(uiTheme, colors))

            // Fallback gutter bg to editor bg if omitted
            if ("--mythic-gutter-bg" !in vars && "--mythic-editor-bg" in vars) {
                vars["--mythic-gutter-bg"] = vars.getValue("--mythic-editor-bg")
            }

            if (tokenColors != null) {
                for (i in 0 until tokenColors.length()) {
                    val rule = tokenColors.optJSONObject(i) ?: continue
                    val fg = rule.optJSONObject("settings")?.optString("foreground")?.trim()
                    if (fg.isNullOrEmpty()) continue

                    val scopes = extractScopes(rule.opt("scope"))
                    for (scope in scopes) {
                        SCOPE_TO_MYTHIC_VAR.forEach { (prefix, cssVar) ->
                            if (scope == prefix || scope.startsWith("$prefix.")) {
                                vars.putIfAbsent(cssVar, fg)
                            }
                        }
                    }
                }
            }

            return vars
        }

        private fun suggestionCssVars(uiTheme: String, colors: Map<String, String>): Map<String, String> = buildMap {
            fun pick(vararg keys: String) = keys.firstNotNullOfOrNull { colors[it] }

            val kind = uiTheme.lowercase(Locale.ROOT)
            val light = kind in setOf("light", "vs", "hc-light")
            val highContrast = kind in setOf("hc-black", "hc-light", "highcontrast", "high-contrast")
            val background = pick("editorSuggestWidget.background", "editorWidget.background", "editor.background")
                ?: if (light) "#FFFFFF" else if (highContrast) "#000000" else "#252526"
            val surface = parseVsCodeHexColor(background) ?: if (light) Color.White else Color.Black
            val lightSurface = surface.luminance() > 0.179f
            val foreground = pick("editorSuggestWidget.foreground", "editor.foreground", "editorWidget.foreground", "foreground")
                ?: if (lightSurface) {
                    if (highContrast) "#000000" else "#1F1F1F"
                } else if (highContrast) "#FFFFFF" else "#CCCCCC"
            val selection = pick("editorSuggestWidget.selectedBackground", "quickInputList.focusBackground", "list.activeSelectionBackground")
            val selectedBg = selection ?: if (highContrast) foreground else if (lightSurface) "#0060C0" else "#04395E"
            val selectedSurface = parseVsCodeHexColor(selectedBg)?.compositeOver(surface)
            val selectedFg = pick("editorSuggestWidget.selectedForeground", "quickInputList.focusForeground", "list.activeSelectionForeground")
                ?: when {
                    highContrast && selection == null -> background
                    selectedSurface != null && selectedSurface.luminance() > 0.179f -> "#000000"
                    else -> "#FFFFFF"
                }
            val highlight = pick("editorSuggestWidget.highlightForeground", "list.highlightForeground")
                ?: if (highContrast) foreground else if (lightSurface) "#0066BF" else "#2AAAFF"
            val tint = rgbaFromHex(foreground, 0.08) ?: if (lightSurface) "#00000014" else "#FFFFFF14"

            put("--mythic-suggest-bg", background)
            put("--mythic-suggest-fg", foreground)
            put("--mythic-suggest-border", pick("editorSuggestWidget.border", "editorWidget.border", "contrastBorder", "panel.border")
                ?: if (highContrast) foreground else rgbaFromHex(foreground, 0.2) ?: foreground)
            put("--mythic-suggest-selected-bg", selectedBg)
            put("--mythic-suggest-selected-fg", selectedFg)
            put("--mythic-suggest-selected-icon-fg", pick("editorSuggestWidget.selectedIconForeground",
                "quickInputList.focusIconForeground", "list.activeSelectionIconForeground") ?: selectedFg)
            put("--mythic-suggest-hover-bg", pick("editorSuggestWidget.hoverBackground", "list.hoverBackground") ?: tint)
            put("--mythic-suggest-highlight-fg", highlight)
            put("--mythic-suggest-focus-highlight-fg", pick("editorSuggestWidget.focusHighlightForeground",
                "quickInputList.focusHighlightForeground", "list.focusHighlightForeground")
                ?: if (highContrast || lightSurface || selection != null) selectedFg else highlight)
            put("--mythic-suggest-focus-outline", pick("editorSuggestWidget.focusOutline", "contrastActiveBorder", "focusBorder")
                ?: if (highContrast) selectedFg else if (lightSurface) "#0090F1" else "#007ACC")
            put("--mythic-suggest-status-fg", colors["editorSuggestWidgetStatus.foreground"]
                ?: if (highContrast) foreground else rgbaFromHex(foreground, 0.5) ?: foreground)
            put("--mythic-suggest-link-fg", colors["textLink.foreground"] ?: highlight)
            put("--mythic-suggest-code-bg", colors["textCodeBlock.background"] ?: tint)
            put("--mythic-suggest-shadow", colors["widget.shadow"]?.let { "0 2px 8px $it" } ?: when {
                highContrast -> "none"
                lightSurface -> "0 2px 8px rgba(0, 0, 0, 0.16)"
                else -> "0 2px 8px rgba(0, 0, 0, 0.36)"
            })
            put("--mythic-symbol-method-fg", pick("symbolIcon.methodForeground", "symbolIcon.functionForeground",
                "symbolIcon.constructorForeground") ?: if (highContrast) foreground else if (lightSurface) "#652D90" else "#B180D7")
            put("--mythic-symbol-variable-fg", pick("symbolIcon.variableForeground", "symbolIcon.fieldForeground",
                "symbolIcon.interfaceForeground", "symbolIcon.enumeratorMemberForeground")
                ?: if (highContrast) foreground else if (lightSurface) "#007ACC" else "#75BEFF")
            put("--mythic-symbol-class-fg", pick("symbolIcon.classForeground", "symbolIcon.enumeratorForeground",
                "symbolIcon.eventForeground") ?: if (highContrast) foreground else if (lightSurface) "#D67E00" else "#EE9D28")
        }

        private fun extractScopes(rawScope: Any?): List<String> = when (rawScope) {
            is String -> rawScope.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            is JSONArray -> buildList {
                for (i in 0 until rawScope.length()) {
                    val s = rawScope.optString(i).trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
            else -> emptyList()
        }

        /**
         * Converts `#RGB`/`#RRGGBB` into `rgba(r, g, b, alpha)`. Returns null for
         * values that already carry alpha or are not plain hex colours, leaving
         * theme-provided `rgba()` strings untouched.
         */
        internal fun rgbaFromHex(raw: String, alpha: Double): String? {
            val hex = raw.trim().removePrefix("#")
            val rgb = when (hex.length) {
                3 -> hex.map { "$it$it" }.joinToString("")
                6 -> hex
                else -> return null
            }
            val value = rgb.toIntOrNull(16) ?: return null
            val r = (value shr 16) and 0xFF
            val g = (value shr 8) and 0xFF
            val b = value and 0xFF
            return "rgba($r, $g, $b, ${String.format(Locale.US, "%.2f", alpha)})"
        }

        private val SCOPE_TO_MYTHIC_VAR = listOf(
            "keyword" to "--mythic-token-keyword",
            "storage.type" to "--mythic-token-keyword",
            "string" to "--mythic-token-string",
            "comment" to "--mythic-token-comment",
            "constant.numeric" to "--mythic-token-number",
            "entity.name.function" to "--mythic-token-function",
            "support.function" to "--mythic-token-function-builtin",
            "variable.parameter" to "--mythic-token-variable-parameter",
            "variable.language" to "--mythic-token-variable-builtin",
            "variable" to "--mythic-token-variable",
            "entity.name.type" to "--mythic-token-type",
            "support.type" to "--mythic-token-type-builtin",
            "entity.name.tag" to "--mythic-token-tag",
            "entity.other.attribute-name" to "--mythic-token-attribute",
            "keyword.operator" to "--mythic-token-operator",
            "constant.language" to "--mythic-token-constant-builtin",
            "constant" to "--mythic-token-constant",
            "punctuation" to "--mythic-token-punctuation"
        )
    }
}
