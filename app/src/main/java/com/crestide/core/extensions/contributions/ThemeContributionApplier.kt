package com.crestide.core.extensions.contributions

import com.crestide.core.extensions.model.Disposable
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.core.logger.AppLogger
import com.crestide.ui.theme.CrestColors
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
                        if (v.isNotEmpty()) put(k, v)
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
            val themeType = uiTheme.lowercase(Locale.ROOT)
            val isLightTheme = themeType == "light" || themeType == "vs" || themeType == "hc-light"
            val isHighContrastTheme = themeType == "hc-black" || themeType == "hc-light" || themeType == "highcontrast"

            fun colorOf(vararg keys: String): String? =
                keys.asList().firstNotNullOfOrNull { key -> colors[key]?.takeIf { it.isNotBlank() } }

            fun mapColor(vsCodeKey: String, cssVar: String) {
                colorOf(vsCodeKey)?.let { vars[cssVar] = it }
            }

            /** Maps [cssVar] from the first present VS Code key in [vsCodeKeys]. */
            fun mapFirst(cssVar: String, vararg vsCodeKeys: String) {
                colorOf(*vsCodeKeys)?.let { vars[cssVar] = it }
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
            mapColor("scrollbarSlider.activeBackground", "--mythic-scrollbar-slider-active-bg")

            // Suggest widget. The candidate lists mirror VS Code's own defaults so
            // themes written before these tokens existed still resolve.
            mapFirst(
                "--mythic-suggest-bg",
                "editorSuggestWidget.background",
                "editorWidget.background",
                "editor.background"
            )
            mapFirst(
                "--mythic-suggest-border",
                "editorSuggestWidget.border",
                "editorWidget.border"
            )
            mapFirst(
                "--mythic-suggest-fg",
                "editorSuggestWidget.foreground",
                "editorWidget.foreground",
                "editor.foreground"
            )
            mapFirst(
                "--mythic-suggest-selected-bg",
                "editorSuggestWidget.selectedBackground",
                "quickInputList.focusBackground",
                "list.activeSelectionBackground"
            )
            mapFirst(
                "--mythic-suggest-selected-fg",
                "editorSuggestWidget.selectedForeground",
                "quickInputList.focusForeground",
                "list.activeSelectionForeground"
            )
            mapFirst(
                "--mythic-suggest-selected-icon-fg",
                "editorSuggestWidget.selectedIconForeground",
                "quickInputList.focusIconForeground",
                "list.activeSelectionIconForeground"
            )
            mapFirst(
                "--mythic-suggest-hover-bg",
                "editorSuggestWidget.hoverBackground",
                "list.hoverBackground"
            )
            mapFirst(
                "--mythic-suggest-highlight-fg",
                "editorSuggestWidget.highlightForeground",
                "list.highlightForeground"
            )
            mapFirst(
                "--mythic-suggest-focus-highlight-fg",
                "editorSuggestWidget.focusHighlightForeground",
                "list.focusHighlightForeground",
                "list.highlightForeground"
            )
            mapFirst("--mythic-suggest-status-fg", "editorSuggestWidgetStatus.foreground")
            mapFirst(
                "--mythic-suggest-focus-outline",
                "editorSuggestWidget.focusOutline",
                "focusBorder"
            )
            mapFirst(
                "--mythic-suggest-link-fg",
                "textLink.foreground",
                "list.highlightForeground"
            )
            mapFirst("--mythic-suggest-code-bg", "textCodeBlock.background")
            mapFirst("--mythic-suggest-shadow", "widget.shadow")

            // Symbol kinds that keep a semantic colour inside the suggest list.
            mapFirst(
                "--mythic-symbol-method-fg",
                "symbolIcon.methodForeground",
                "symbolIcon.functionForeground",
                "symbolIcon.constructorForeground"
            )
            mapFirst(
                "--mythic-symbol-variable-fg",
                "symbolIcon.variableForeground",
                "symbolIcon.fieldForeground",
                "symbolIcon.interfaceForeground",
                "symbolIcon.enumeratorMemberForeground"
            )
            mapFirst(
                "--mythic-symbol-class-fg",
                "symbolIcon.classForeground",
                "symbolIcon.enumeratorForeground",
                "symbolIcon.eventForeground"
            )

            fun hasLightBackground(value: String, fallback: Boolean): Boolean {
                val hex = value.trim().removePrefix("#")
                val rgb = when (hex.length) {
                    3 -> hex.map { "$it$it" }.joinToString("")
                    6 -> hex
                    8 -> hex.take(6)
                    else -> return fallback
                }.toLongOrNull(16) ?: return fallback

                fun linear(channel: Long): Double {
                    val srgb = channel / 255.0
                    return if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
                }

                return 0.2126 * linear((rgb shr 16) and 0xFF) +
                    0.7152 * linear((rgb shr 8) and 0xFF) +
                    0.0722 * linear(rgb and 0xFF) > 0.179
            }

            val suggestBackground = vars["--mythic-suggest-bg"]
                ?: if (isHighContrastTheme) {
                    if (isLightTheme) "#FFFFFF" else "#000000"
                } else if (isLightTheme) "#FFFFFF" else "#252526"
            val suggestForeground = vars["--mythic-suggest-fg"]
                ?: if (isHighContrastTheme) {
                    if (isLightTheme) "#000000" else "#FFFFFF"
                } else if (isLightTheme) "#1F1F1F" else "#CCCCCC"
            val lightSurface = hasLightBackground(suggestBackground, isLightTheme)

            vars.putIfAbsent("--mythic-suggest-bg", suggestBackground)
            vars.putIfAbsent("--mythic-suggest-fg", suggestForeground)
            vars.putIfAbsent(
                "--mythic-suggest-border",
                colors["editorWidget.border"] ?: colors["panel.border"] ?: colors["contrastBorder"]
                    ?: if (isHighContrastTheme) suggestForeground else if (lightSurface) "#C8C8C8" else "#454545"
            )
            val selectedBackground = vars["--mythic-suggest-selected-bg"]
                ?: if (isHighContrastTheme) suggestForeground else if (lightSurface) "#0060C0" else "#04395E"
            vars.putIfAbsent("--mythic-suggest-selected-bg", selectedBackground)
            vars.putIfAbsent(
                "--mythic-suggest-selected-fg",
                if (isHighContrastTheme) suggestBackground
                else if (hasLightBackground(selectedBackground, false)) "#000000" else "#FFFFFF"
            )
            vars.putIfAbsent("--mythic-suggest-selected-icon-fg", vars.getValue("--mythic-suggest-selected-fg"))
            vars.putIfAbsent(
                "--mythic-suggest-hover-bg",
                if (lightSurface) "rgba(0, 0, 0, 0.08)" else "rgba(255, 255, 255, 0.08)"
            )
            vars.putIfAbsent(
                "--mythic-suggest-highlight-fg",
                if (isHighContrastTheme) suggestForeground else if (lightSurface) "#0066BF" else "#2AAAFF"
            )
            vars.putIfAbsent(
                "--mythic-suggest-focus-highlight-fg",
                if (isHighContrastTheme) vars.getValue("--mythic-suggest-selected-fg")
                else vars.getValue("--mythic-suggest-highlight-fg")
            )
            vars.putIfAbsent(
                "--mythic-suggest-focus-outline",
                colors["focusBorder"] ?: if (isHighContrastTheme) vars.getValue("--mythic-suggest-selected-fg")
                else if (lightSurface) "#0090F1" else "#007ACC"
            )
            vars.putIfAbsent(
                "--mythic-suggest-link-fg",
                colors["textLink.foreground"] ?: if (isHighContrastTheme) suggestForeground
                else if (lightSurface) "#006AB1" else "#3794FF"
            )
            vars.putIfAbsent(
                "--mythic-suggest-code-bg",
                if (isHighContrastTheme) "rgba(255, 255, 255, 0.14)"
                else if (lightSurface) "rgba(0, 0, 0, 0.08)" else "rgba(255, 255, 255, 0.08)"
            )
            vars.putIfAbsent(
                "--mythic-suggest-shadow",
                if (isHighContrastTheme) "none"
                else if (lightSurface) "0 2px 8px rgba(0, 0, 0, 0.16)"
                else "0 2px 8px rgba(0, 0, 0, 0.36)"
            )
            vars.putIfAbsent(
                "--mythic-symbol-method-fg",
                if (isHighContrastTheme) suggestForeground else if (lightSurface) "#652D90" else "#B180D7"
            )
            vars.putIfAbsent(
                "--mythic-symbol-variable-fg",
                if (isHighContrastTheme) suggestForeground else if (lightSurface) "#007ACC" else "#75BEFF"
            )
            vars.putIfAbsent(
                "--mythic-symbol-class-fg",
                if (isHighContrastTheme) suggestForeground else if (lightSurface) "#D67E00" else "#EE9D28"
            )
            val suggestForegroundAlpha = if (lightSurface) 0.4 else 0.4
            vars.putIfAbsent(
                "--mythic-scrollbar-slider-bg",
                rgbaFromHex(suggestForeground, suggestForegroundAlpha) ?: if (lightSurface) "rgba(0, 0, 0, 0.35)" else "rgba(121, 121, 121, 0.4)"
            )
            vars.putIfAbsent(
                "--mythic-scrollbar-slider-hover-bg",
                rgbaFromHex(suggestForeground, 0.65) ?: if (lightSurface) "rgba(0, 0, 0, 0.55)" else "rgba(121, 121, 121, 0.65)"
            )
            vars.putIfAbsent(
                "--mythic-scrollbar-slider-active-bg",
                rgbaFromHex(suggestForeground, 0.4) ?: if (lightSurface) "rgba(0, 0, 0, 0.4)" else "rgba(191, 191, 191, 0.4)"
            )

            // Fallback gutter bg to editor bg if omitted
            if ("--mythic-gutter-bg" !in vars && "--mythic-editor-bg" in vars) {
                vars["--mythic-gutter-bg"] = vars.getValue("--mythic-editor-bg")
            }

            // Older themes only carry the broad editor tokens; derive the
            // suggestion palette from them instead of stranding dark defaults.
            if ("--mythic-suggest-bg" !in vars) {
                vars["--mythic-editor-bg"]?.let { vars["--mythic-suggest-bg"] = it }
            }
            if ("--mythic-suggest-fg" !in vars) {
                vars["--mythic-editor-fg"]?.let { vars["--mythic-suggest-fg"] = it }
            }
            if ("--mythic-suggest-border" !in vars) {
                vars["--mythic-suggest-fg"]?.let { fg ->
                    rgbaFromHex(fg, 0.2)?.let { vars["--mythic-suggest-border"] = it }
                }
            }
            if ("--mythic-suggest-hover-bg" !in vars) {
                vars["--mythic-suggest-fg"]?.let { fg ->
                    rgbaFromHex(fg, 0.08)?.let { vars["--mythic-suggest-hover-bg"] = it }
                }
            }
            if ("--mythic-suggest-focus-highlight-fg" !in vars) {
                vars["--mythic-suggest-highlight-fg"]?.let {
                    vars["--mythic-suggest-focus-highlight-fg"] = it
                }
            }
            if ("--mythic-suggest-code-bg" !in vars) {
                vars["--mythic-suggest-hover-bg"]?.let { vars["--mythic-suggest-code-bg"] = it }
            }
            if ("--mythic-suggest-status-fg" !in vars) {
                vars["--mythic-suggest-fg"]?.let { fg ->
                    rgbaFromHex(fg, 0.5)?.let { vars["--mythic-suggest-status-fg"] = it }
                }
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
