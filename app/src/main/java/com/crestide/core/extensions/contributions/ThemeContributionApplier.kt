package com.crestide.core.extensions.contributions

import com.crestide.core.extensions.model.Disposable
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.core.logger.AppLogger
import com.crestide.ui.theme.CrestColors
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
            val mythicVars = buildMythicCssVars(colorsMap, root.optJSONArray("tokenColors"))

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
            tokenColors: JSONArray?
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
