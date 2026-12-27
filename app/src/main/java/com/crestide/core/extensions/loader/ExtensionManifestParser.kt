package com.crestide.core.extensions.loader

import com.crestide.core.extensions.model.CommandContribution
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionContributions
import com.crestide.core.extensions.model.ExtensionManifest
import com.crestide.core.extensions.model.LanguageContribution
import com.crestide.core.extensions.model.ThemeContribution
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses and validates `extension.json` manifests into [ExtensionManifest].
 * Rejects unsupported schema versions, missing required fields, and unsafe paths.
 */
object ExtensionManifestParser {

    fun parse(rawJson: String): Result<ExtensionManifest> = runCatching {
        val root = JSONObject(rawJson)
        val schemaVersion = root.optInt("schemaVersion", ExtensionManifest.CURRENT_SCHEMA_VERSION)
        require(schemaVersion in 1..ExtensionManifest.CURRENT_SCHEMA_VERSION) {
            "Unsupported extension schemaVersion: $schemaVersion"
        }

        val id = root.optString("id").trim()
        require(id.isNotEmpty() && VALID_ID_REGEX.matches(id)) {
            "Invalid extension id: '$id'"
        }

        val name = root.optString("name").trim()
        require(name.isNotEmpty()) { "Extension 'name' is required" }

        val version = root.optString("version").trim()
        require(version.isNotEmpty()) { "Extension 'version' is required" }
        require(SEMVER_REGEX.matches(version)) {
            "Invalid extension version (expected SemVer): '$version'"
        }

        val icon = root.optString("icon").trim().takeIf { it.isNotEmpty() }
        if (icon != null) validateRelativePath(icon, "icon")

        val main = root.optString("main").trim().takeIf { it.isNotEmpty() }
        if (main != null) validateRelativePath(main, "main")

        val capabilities = parseCapabilities(root.optJSONArray("capabilities"))
        val activationEvents = parseStringList(root.optJSONArray("activationEvents"))
        val contributes = parseContributions(root.optJSONObject("contributes"))

        ExtensionManifest(
            schemaVersion = schemaVersion,
            id = id,
            name = name,
            version = version,
            publisher = root.optString("publisher").trim(),
            description = root.optString("description").trim(),
            icon = icon,
            main = main,
            activationEvents = activationEvents,
            capabilities = capabilities,
            contributes = contributes
        )
    }

    private fun parseCapabilities(array: JSONArray?): Set<ExtensionCapability> {
        if (array == null) return emptySet()
        val result = linkedSetOf<ExtensionCapability>()
        for (i in 0 until array.length()) {
            val raw = array.optString(i).trim()
            val cap = ExtensionCapability.fromId(raw)
                ?: throw IllegalArgumentException("Unknown capability: '$raw'")
            result.add(cap)
        }
        return result
    }

    private fun parseContributions(obj: JSONObject?): ExtensionContributions {
        if (obj == null) return ExtensionContributions()
        return ExtensionContributions(
            commands = parseCommands(obj.optJSONArray("commands")),
            languages = parseLanguages(obj.optJSONArray("languages")),
            themes = parseThemes(obj.optJSONArray("themes"))
        )
    }

    private fun parseCommands(array: JSONArray?): List<CommandContribution> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val command = item.optString("command").trim()
                val title = item.optString("title").trim()
                require(command.isNotEmpty() && title.isNotEmpty()) {
                    "Command contribution at index $i requires 'command' and 'title'"
                }
                add(
                    CommandContribution(
                        command = command,
                        title = title,
                        category = item.optString("category", "Extensions").trim(),
                        shortcut = item.optString("shortcut").trim().takeIf { it.isNotEmpty() }
                    )
                )
            }
        }
    }

    private fun parseLanguages(array: JSONArray?): List<LanguageContribution> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                require(id.isNotEmpty()) { "Language contribution at index $i requires 'id'" }
                val grammar = item.optString("grammar").trim().takeIf { it.isNotEmpty() }
                    ?.also { validateRelativePath(it, "grammar") }
                val highlights = item.optString("highlights").trim().takeIf { it.isNotEmpty() }
                    ?.also { validateRelativePath(it, "highlights") }
                val config = item.optString("configuration").trim().takeIf { it.isNotEmpty() }
                    ?.also { validateRelativePath(it, "configuration") }
                add(
                    LanguageContribution(
                        id = id,
                        extensions = parseStringList(item.optJSONArray("extensions")),
                        filenames = parseStringList(item.optJSONArray("filenames")),
                        grammarPath = grammar,
                        highlightsQueryPath = highlights,
                        configurationPath = config
                    )
                )
            }
        }
    }

    private fun parseThemes(array: JSONArray?): List<ThemeContribution> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                val label = item.optString("label").trim()
                val path = item.optString("path").trim()
                require(id.isNotEmpty() && label.isNotEmpty() && path.isNotEmpty()) {
                    "Theme contribution at index $i requires 'id', 'label', and 'path'"
                }
                validateRelativePath(path, "theme.path")
                add(
                    ThemeContribution(
                        id = id,
                        label = label,
                        uiTheme = item.optString("uiTheme", "dark").trim(),
                        path = path
                    )
                )
            }
        }
    }

    private fun parseStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val value = array.optString(i).trim()
                if (value.isNotEmpty()) add(value)
            }
        }
    }

    private fun validateRelativePath(path: String, fieldName: String) {
        val normalized = path.replace('\\', '/')
        val hasTraversalSegment = normalized.split('/').any { it == ".." }
        val isAbsoluteOrDrive = normalized.startsWith("/") || WINDOWS_DRIVE_PREFIX.containsMatchIn(normalized)
        require(!isAbsoluteOrDrive && !hasTraversalSegment) {
            "Unsafe relative path in '$fieldName': $path"
        }
    }

    private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    private val WINDOWS_DRIVE_PREFIX = Regex("^[a-zA-Z]:")
    private val SEMVER_REGEX = Regex(
        """^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)""" +
            """(?:-((?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\.(?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?""" +
            """(?:\+([0-9a-zA-Z-]+(?:\.[0-9a-zA-Z-]+)*))?$"""
    )
}
