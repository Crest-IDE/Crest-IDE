package com.crestide.core.extensions.model

/**
 * Versioned manifest contract (`extension.json`) inspired by VS Code's
 * `package.json` contribution points and Zed's `SchemaVersion` + capabilities.
 */
data class ExtensionManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String,
    val name: String,
    val version: String,
    val publisher: String = "",
    val description: String = "",
    val icon: String? = null,
    val main: String? = null,
    val activationEvents: List<String> = emptyList(),
    val capabilities: Set<ExtensionCapability> = emptySet(),
    val contributes: ExtensionContributions = ExtensionContributions()
) {
    val hasScriptEntrypoint: Boolean get() = !main.isNullOrBlank()

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MANIFEST_FILE_NAME = "extension.json"
    }
}

/**
 * Declarative contribution points that can be applied without executing
 * extension JavaScript code.
 */
data class ExtensionContributions(
    val commands: List<CommandContribution> = emptyList(),
    val languages: List<LanguageContribution> = emptyList(),
    val themes: List<ThemeContribution> = emptyList()
)

data class CommandContribution(
    val command: String,
    val title: String,
    val category: String = "Extensions",
    val shortcut: String? = null
)

data class LanguageContribution(
    val id: String,
    val extensions: List<String> = emptyList(),
    val filenames: List<String> = emptyList(),
    val grammarPath: String? = null,
    val highlightsQueryPath: String? = null,
    val configurationPath: String? = null
)

data class ThemeContribution(
    val id: String,
    val label: String,
    val uiTheme: String = "dark",
    val path: String
)
