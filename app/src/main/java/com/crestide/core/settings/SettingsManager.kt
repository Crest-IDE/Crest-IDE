package com.crestide.core.settings

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Definition of a single configurable setting item in CrestEditor.
 */
data class SettingDefinition(
    val key: String,
    val title: String,
    val category: String,
    val description: String,
    val type: SettingType,
    val defaultValue: Any,
    val options: List<String> = emptyList(),
    val min: Int? = null,
    val max: Int? = null,
    val scope: SettingScope = SettingScope.APPLICATION
)

enum class SettingType {
    ENUM,
    BOOLEAN,
    INT,
    STRING,
    PATTERN_MAP
}

enum class SettingScope {
    APPLICATION,
    LANGUAGE
}

/**
 * VS Code-style Settings Manager for CrestEditor.
 * Stores settings in a persistent `settings.json` file inside the app storage.
 * Designed so that:
 * 1. UI can easily read/write settings.
 * 2. Future AI Agents and shell scripts can read/write the JSON file directly.
 * 3. Reactive updates via StateFlow and listeners notify Monaco & Terminal immediately.
 */
class SettingsManager internal constructor(
    private val settingsFile: File
) {

    constructor(context: Context) : this(File(context.filesDir, "settings.json"))

    private val TAG = "CrestSettingsManager"

    // Single lock guarding state mutation + persistence. Listener
    // notification always happens outside the lock (see notifyListeners).
    private val lock = Any()

    // Reactive state flow of all current settings. Only ever published with
    // already-persisted (or disk-loaded) maps, so lock-free readers such as
    // MythicBridge.getInitialSettings() can never observe unpersisted state.
    private val _settingsState = MutableStateFlow<Map<String, Any>>(emptyMap())
    val settingsState: StateFlow<Map<String, Any>> = _settingsState.asStateFlow()

    // Listeners for setting changes (guarded by lock; notified via snapshot).
    private val changeListeners = mutableListOf<(key: String, value: Any) -> Unit>()

    // True once Mythic's editor schema has replaced the baked-in editor
    // definitions (one-time seeded-default migration gate). Guarded by lock.
    private var editorSchemaReplaced = false

    companion object {
        // Categories
        const val CAT_COMMONLY_USED = "Commonly Used"
        const val CAT_FILES = "Files (Auto Save)"
        const val CAT_EDITOR = "Text Editor"
        const val CAT_SEARCH = "Search"
        const val CAT_TERMINAL = "Terminal"
        const val CAT_APPEARANCE = "Appearance"

        // Setting Keys
        const val KEY_FILES_AUTOSAVE = "files.autoSave"
        const val KEY_FILES_AUTOSAVE_DELAY = "files.autoSaveDelay"
        const val KEY_FILES_SHOW_HIDDEN = "files.showHiddenFiles"
        const val KEY_FILES_EXCLUDE = "files.exclude"

        const val KEY_SEARCH_EXCLUDE = "search.exclude"
        const val KEY_SEARCH_USE_IGNORE_FILES = "search.useIgnoreFiles"

        const val KEY_EDITOR_FONT_SIZE = "editor.fontSize"
        const val KEY_EDITOR_TAB_SIZE = "editor.tabSize"
        const val KEY_EDITOR_WORD_WRAP = "editor.wordWrap"
        const val KEY_EDITOR_CURSOR_BLINKING = "editor.cursorBlinking"
        const val KEY_EDITOR_THEME = "editor.theme"
        const val KEY_EDITOR_LINE_NUMBERS = "editor.lineNumbers"
        const val KEY_EDITOR_FOLDING = "editor.folding"
        const val KEY_EDITOR_FONT_FAMILY = "editor.fontFamily"

        const val KEY_TERMINAL_FONT_SIZE = "terminal.integrated.fontSize"
        const val KEY_TERMINAL_CURSOR_STYLE = "terminal.integrated.cursorStyle"
        const val KEY_TERMINAL_DEFAULT_SHELL = "terminal.integrated.shell"

        val DEFAULT_FILES_EXCLUDE: Map<String, Boolean> = mapOf(
            "**/.git" to true,
            "**/.svn" to true,
            "**/.hg" to true,
            "**/.DS_Store" to true,
            "**/Thumbs.db" to true
        )

        val DEFAULT_SEARCH_EXCLUDE: Map<String, Boolean> = mapOf(
            "**/node_modules" to true,
            "**/bower_components" to true,
            "**/build" to true,
            "**/.gradle" to true,
            "**/*.code-search" to true
        )

        @Volatile
        var SCHEMA: List<SettingDefinition> = listOf(
            SettingDefinition(
                key = KEY_FILES_AUTOSAVE,
                title = "Files: Auto Save",
                category = CAT_FILES,
                description = "Controls auto save of dirty editors.\n• off: never auto save\n• afterDelay: save after configured delay\n• onFocusChange: save when editor loses focus\n• onWindowChange: save when switching apps or minimizing",
                type = SettingType.ENUM,
                defaultValue = "afterDelay",
                options = listOf("off", "afterDelay", "onFocusChange", "onWindowChange")
            ),
            SettingDefinition(
                key = KEY_FILES_AUTOSAVE_DELAY,
                title = "Files: Auto Save Delay",
                category = CAT_FILES,
                description = "Controls the delay in milliseconds after which a dirty editor is saved automatically when autoSave is set to 'afterDelay'.",
                type = SettingType.INT,
                defaultValue = 1000,
                min = 100,
                max = 10000
            ),
            SettingDefinition(
                key = KEY_FILES_SHOW_HIDDEN,
                title = "Files: Show Hidden Files",
                category = CAT_FILES,
                description = "Controls whether files starting with a dot (.) are shown in the file explorer drawer.",
                type = SettingType.BOOLEAN,
                defaultValue = false
            ),
            SettingDefinition(
                key = KEY_FILES_EXCLUDE,
                title = "Files: Exclude",
                category = CAT_FILES,
                description = "Configure glob patterns for excluding files and folders from the File Explorer.",
                type = SettingType.PATTERN_MAP,
                defaultValue = DEFAULT_FILES_EXCLUDE
            ),
            SettingDefinition(
                key = KEY_SEARCH_EXCLUDE,
                title = "Search: Exclude",
                category = CAT_SEARCH,
                description = "Configure glob patterns for excluding files and folders from search results. Inherits all patterns from files.exclude.",
                type = SettingType.PATTERN_MAP,
                defaultValue = DEFAULT_SEARCH_EXCLUDE
            ),
            SettingDefinition(
                key = KEY_SEARCH_USE_IGNORE_FILES,
                title = "Search: Use Ignore Files",
                category = CAT_SEARCH,
                description = "Controls whether to use .gitignore and search.exclude settings when searching for files.",
                type = SettingType.BOOLEAN,
                defaultValue = true
            ),
            SettingDefinition(
                key = KEY_EDITOR_FONT_SIZE,
                title = "Editor: Font Size",
                category = CAT_EDITOR,
                description = "Controls the font size in pixels for Mythic Editor.",
                type = SettingType.INT,
                defaultValue = 14,
                min = 8,
                max = 32
            ),
            SettingDefinition(
                key = KEY_EDITOR_TAB_SIZE,
                title = "Editor: Tab Size",
                category = CAT_EDITOR,
                description = "The number of spaces a tab is equal to in the code editor.",
                type = SettingType.INT,
                defaultValue = 4,
                min = 2,
                max = 8
            ),
            SettingDefinition(
                key = KEY_EDITOR_WORD_WRAP,
                title = "Editor: Word Wrap",
                category = CAT_EDITOR,
                description = "Controls how lines should wrap in the editor. Set to 'on' to prevent horizontal scrolling of long code lines.",
                type = SettingType.ENUM,
                defaultValue = "on",
                options = listOf("off", "on", "wordWrapColumn", "bounded")
            ),
            SettingDefinition(
                key = KEY_EDITOR_CURSOR_BLINKING,
                title = "Editor: Cursor Blinking",
                category = CAT_EDITOR,
                description = "Controls the cursor animation style in the editor.",
                type = SettingType.ENUM,
                defaultValue = "smooth",
                options = listOf("smooth", "blink", "phase", "expand", "solid")
            ),
            SettingDefinition(
                key = KEY_EDITOR_LINE_NUMBERS,
                title = "Editor: Line Numbers",
                category = CAT_EDITOR,
                description = "Controls the display of line numbers on the left margin of the editor.",
                type = SettingType.ENUM,
                defaultValue = "on",
                options = listOf("on", "off", "relative", "interval")
            ),
            SettingDefinition(
                key = KEY_EDITOR_FOLDING,
                title = "Editor: Folding",
                category = CAT_EDITOR,
                description = "Controls whether the editor has code folding enabled.",
                type = SettingType.BOOLEAN,
                defaultValue = true
            ),
            SettingDefinition(
                key = KEY_EDITOR_THEME,
                title = "Workbench: Color Theme",
                category = CAT_APPEARANCE,
                description = "Specifies the color theme used in the editor and workbench UI.",
                type = SettingType.ENUM,
                defaultValue = "vs-dark",
                options = listOf("vs-dark", "vs", "hc-black")
            ),
            SettingDefinition(
                key = KEY_TERMINAL_FONT_SIZE,
                title = "Terminal: Font Size",
                category = CAT_TERMINAL,
                description = "Controls the font size in pixels of the integrated terminal screen.",
                type = SettingType.INT,
                defaultValue = 13,
                min = 8,
                max = 28
            ),
            SettingDefinition(
                key = KEY_TERMINAL_CURSOR_STYLE,
                title = "Terminal: Cursor Style",
                category = CAT_TERMINAL,
                description = "Controls the cursor style in the integrated terminal emulator.",
                type = SettingType.ENUM,
                defaultValue = "block",
                options = listOf("block", "line", "underline")
            ),
            SettingDefinition(
                key = KEY_TERMINAL_DEFAULT_SHELL,
                title = "Terminal: Integrated Shell",
                category = CAT_TERMINAL,
                description = "Specifies the default shell to use in the terminal (e.g. bash, zsh, fish, or an absolute path).",
                type = SettingType.STRING,
                defaultValue = "bash"
            )
        )
    }

    init {
        loadSettings()
    }

    /**
     * Reloads settings from disk into StateFlow.
     */
    fun reload() {
        loadSettings()
    }

    /**
     * Loads settings from settings.json or initializes defaults.
     * Invalid persisted entries fall back to their definition default
     * per key (never discarding unrelated valid values).
     */
    fun loadSettings() {
        synchronized(lock) {
            val map = mutableMapOf<String, Any>()

            // 1. Fill defaults first
            SCHEMA.forEach { def ->
                map[def.key] = def.defaultValue
            }

            // 2. Read from settings.json if exists (per-key validation)
            var needsSeedPersist = false
            if (settingsFile.exists()) {
                try {
                    val json = JSONObject(settingsFile.readText())
                    SCHEMA.forEach { def ->
                        if (json.has(def.key)) {
                            validatedFromJson(def, json.opt(def.key))?.let { map[def.key] = it }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error reading settings.json, recreating with defaults", e)
                    needsSeedPersist = true
                }
            } else {
                needsSeedPersist = true
            }

            if (needsSeedPersist) {
                // Session-only publish if the seed write fails (logged in
                // persistJsonLocked); the next successful mutation persists
                // the cumulative map.
                persistJsonLocked(map)
            }
            _settingsState.value = map
        }
    }

    /**
     * Write settings map to settings.json. MUST be called under [lock].
     * Returns false (already logged) on failure; callers must then keep the
     * last committed state and skip publishing/notifying.
     */
    private fun persistJsonLocked(map: Map<String, Any>): Boolean {
        try {
            val json = JSONObject()
            map.forEach { (k, v) ->
                if (v is Map<*, *>) {
                    val childObj = JSONObject()
                    v.forEach { (ck, cv) ->
                        childObj.put(ck.toString(), cv)
                    }
                    json.put(k, childObj)
                } else {
                    json.put(k, v)
                }
            }
            settingsFile.writeText(json.toString(2))
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist settings.json", e)
            return false
        }
    }

    /**
     * Validates a candidate value against a definition, returning the
     * normalized value or null when invalid. Never coerces strings into
     * numbers/booleans. [clampRange] clamps numeric ranges (used by set());
     * otherwise out-of-range values are invalid (used for disk data).
     * Empty strings are valid except for editor.fontFamily.
     */
    private fun validateValue(def: SettingDefinition, value: Any, clampRange: Boolean): Any? {
        return when (def.type) {
            SettingType.BOOLEAN -> value as? Boolean
            SettingType.INT -> {
                val number = value as? Number ?: return null
                val asDouble = number.toDouble()
                if (!asDouble.isFinite() || asDouble % 1.0 != 0.0) return null
                if (asDouble < Int.MIN_VALUE || asDouble > Int.MAX_VALUE) return null
                var intValue = asDouble.toInt()
                if (clampRange) {
                    def.min?.let { intValue = maxOf(intValue, it) }
                    def.max?.let { intValue = minOf(intValue, it) }
                } else {
                    if (def.min != null && intValue < def.min) return null
                    if (def.max != null && intValue > def.max) return null
                }
                intValue
            }
            SettingType.ENUM -> (value as? String)?.takeIf {
                // Theme IDs are owned by ThemeRegistry (built-ins +
                // extension-contributed themes), not the baked enum options;
                // accept any non-empty ID and let resolve() fall back safely.
                if (def.key == KEY_EDITOR_THEME) it.isNotEmpty() else it in def.options
            }
            SettingType.STRING -> (value as? String)?.takeIf {
                def.key != KEY_EDITOR_FONT_FAMILY || it.isNotEmpty()
            }
            SettingType.PATTERN_MAP -> {
                val map = value as? Map<*, *> ?: return null
                val result = mutableMapOf<String, Boolean>()
                for ((k, v) in map) {
                    if (k !is String || v !is Boolean) return null
                    result[k] = v
                }
                result
            }
        }
    }

    /** Validates a raw JSON value from disk; null means "keep the default". */
    private fun validatedFromJson(def: SettingDefinition, raw: Any?): Any? {
        if (raw == null) return null
        if (def.type == SettingType.PATTERN_MAP) {
            val obj = raw as? JSONObject ?: return null
            val patternMap = mutableMapOf<String, Boolean>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.opt(k)
                if (v is Boolean) patternMap[k] = v
            }
            return patternMap
        }
        return validateValue(def, raw, clampRange = false)
    }

    /** Notifies a snapshot of listeners outside [lock]. */
    private fun notifyListeners(pairs: List<Pair<String, Any>>) {
        if (pairs.isEmpty()) return
        val snapshot = synchronized(lock) { changeListeners.toList() }
        for ((key, value) in pairs) {
            for (listener in snapshot) {
                try {
                    listener(key, value)
                } catch (e: Exception) {
                    Log.e(TAG, "Listener error on key: $key", e)
                }
            }
        }
    }

    fun addChangeListener(listener: (key: String, value: Any) -> Unit) {
        synchronized(lock) { changeListeners.add(listener) }
    }

    fun removeChangeListener(listener: (key: String, value: Any) -> Unit) {
        synchronized(lock) { changeListeners.remove(listener) }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: String): T {
        val current = _settingsState.value[key]
        if (current != null) {
            return current as T
        }
        val defaultVal = SCHEMA.find { it.key == key }?.defaultValue
        return (defaultVal as? T) ?: error("Unknown setting key: $key")
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> getOrDefault(key: String, default: T): T {
        return (_settingsState.value[key] as? T) ?: default
    }

    fun set(key: String, value: Any) {
        val notification: Pair<String, Any>? = synchronized(lock) {
            val def = SCHEMA.find { it.key == key }
            if (def == null) {
                Log.w(TAG, "Ignoring unknown setting key: $key")
                return@synchronized null
            }
            val validated = validateValue(def, value, clampRange = true)
            if (validated == null) {
                Log.w(TAG, "Rejecting invalid value for $key: $value")
                return@synchronized null
            }
            val newMap = _settingsState.value.toMutableMap()
            newMap[key] = validated
            if (!persistJsonLocked(newMap)) {
                // Keep last committed state; failure already logged.
                return@synchronized null
            }
            _settingsState.value = newMap
            Pair(key, validated)
        }
        notification?.let { (k, v) -> notifyListeners(listOf(k to v)) }
    }

    fun reset(key: String) {
        val defaultVal = SCHEMA.find { it.key == key }?.defaultValue ?: return
        set(key, defaultVal)
    }

    fun resetAll() {
        val notifications: List<Pair<String, Any>>? = synchronized(lock) {
            val map = SCHEMA.associate { it.key to it.defaultValue }.toMutableMap()
            if (!persistJsonLocked(map)) {
                null
            } else {
                _settingsState.value = map
                SCHEMA.map { it.key to it.defaultValue }
            }
        }
        notifications?.let { notifyListeners(it) }
    }

    fun isModified(key: String): Boolean {
        val current = _settingsState.value[key] ?: return false
        val defaultVal = SCHEMA.find { it.key == key }?.defaultValue ?: return false
        return current.toString() != defaultVal.toString()
    }

    fun getSettingsFile(): File {
        synchronized(lock) {
            if (!settingsFile.exists()) {
                persistJsonLocked(_settingsState.value)
            }
        }
        return settingsFile
    }

    fun getRawJson(): String {
        return if (settingsFile.exists()) {
            settingsFile.readText()
        } else {
            val json = JSONObject()
            _settingsState.value.forEach { (k, v) -> json.put(k, v) }
            json.toString(2)
        }
    }

    fun setRawJson(rawJson: String, persistFormatted: Boolean = true): Result<Unit> {
        val parsed = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val notifications: List<Pair<String, Any>>? = synchronized(lock) {
            val oldMap = _settingsState.value
            val newMap = oldMap.toMutableMap()

            SCHEMA.forEach { def ->
                if (parsed.has(def.key)) {
                    // Per-key validation: invalid entries keep the committed value.
                    validatedFromJson(def, parsed.opt(def.key))?.let { newMap[def.key] = it }
                }
            }

            // persistFormatted=false means the caller already committed the file
            // externally (editor save flow in MainViewModel); publishing then
            // still reflects committed disk state.
            val persisted = if (persistFormatted) {
                persistJsonLocked(newMap)
            } else {
                true
            }
            if (!persisted) {
                Log.e(TAG, "Failed to persist settings.json in setRawJson; keeping last committed state")
                null
            } else {
                _settingsState.value = newMap
                newMap.entries
                    .filter { (k, v) -> oldMap[k]?.toString() != v.toString() }
                    .map { it.toPair() }
            }
        }
        if (notifications == null) {
            return Result.failure(IllegalStateException("Failed to persist settings.json"))
        }
        notifyListeners(notifications)
        return Result.success(Unit)
    }

    /**
     * Replaces the baked-in editor definitions with Mythic Editor's schema
     * (EDITOR_SETTING_DEFINITIONS as JSON). Persisted values are preserved
     * (R2 validation per key; R3 seeded-default adoption only on the
     * baked→Mythic transition). Crest-only sections (files/search/terminal
     * and editor.theme) are untouched. Idempotent and thread-safe: state
     * mutation + persistence are atomic under [lock]; listeners are
     * notified afterwards with changed keys only. Returns false (state
     * unchanged) on malformed schema or persistence failure.
     */
    fun replaceEditorDefinitions(schemaJson: String): Boolean {
        val incoming = parseMythicSchema(schemaJson) ?: return false
        if (incoming.isEmpty()) return false

        val notifications: List<Pair<String, Any>>? = synchronized(lock) {
            val currentEditorDefs = SCHEMA.filter {
                it.key.startsWith("editor.") && it.key != KEY_EDITOR_THEME
            }
            if (editorSchemaReplaced && currentEditorDefs == incoming) {
                return@synchronized emptyList()
            }

            val oldDefaultsByKey = SCHEMA.associate { it.key to it.defaultValue }
            val merged = mutableListOf<SettingDefinition>()
            var insertedIncoming = false
            for (def in SCHEMA) {
                if (def.key.startsWith("editor.") && def.key != KEY_EDITOR_THEME) {
                    if (!insertedIncoming) {
                        merged.addAll(incoming)
                        insertedIncoming = true
                    }
                    // old editor definition replaced by Mythic's
                } else {
                    merged.add(def)
                }
            }
            if (!insertedIncoming) merged.addAll(incoming)

            val oldState = _settingsState.value
            val transition = !editorSchemaReplaced
            val newMap = mutableMapOf<String, Any>()
            for (def in merged) {
                val current = oldState[def.key]
                val validated = current?.let { validateValue(def, it, clampRange = false) }
                newMap[def.key] = when {
                    validated == null -> def.defaultValue
                    transition &&
                        def.key.startsWith("editor.") &&
                        def.key != KEY_EDITOR_THEME &&
                        current.toString() == oldDefaultsByKey[def.key]?.toString() ->
                        // R3: value equals the old baked default (seeded, not
                        // distinguishable from explicit) → adopt Mythic default.
                        def.defaultValue
                    else -> validated
                }
            }

            if (!persistJsonLocked(newMap)) {
                Log.e(TAG, "Failed to persist settings.json in replaceEditorDefinitions; keeping last committed state")
                return@synchronized null
            }
            SCHEMA = merged
            _settingsState.value = newMap
            editorSchemaReplaced = true
            newMap.entries
                .filter { (k, v) -> oldState[k]?.toString() != v.toString() }
                .map { it.toPair() }
        }
        if (notifications == null) return false
        notifyListeners(notifications)
        return true
    }

    private fun parseMythicSchema(schemaJson: String): List<SettingDefinition>? {
        val array = try {
            JSONArray(schemaJson)
        } catch (e: Exception) {
            Log.e(TAG, "Invalid settings schema JSON", e)
            return null
        }
        val result = mutableListOf<SettingDefinition>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").takeIf { it.isNotEmpty() } ?: continue
            val type = when (obj.optString("type")) {
                "boolean" -> SettingType.BOOLEAN
                "int", "number" -> SettingType.INT
                "string" -> SettingType.STRING
                "enum" -> SettingType.ENUM
                else -> {
                    Log.w(TAG, "Skipping setting $id with unknown type ${obj.optString("type")}")
                    continue
                }
            }
            val options = mutableListOf<String>()
            obj.optJSONArray("options")?.let { arr ->
                for (j in 0 until arr.length()) options.add(arr.optString(j))
            }
            if (type == SettingType.ENUM && options.isEmpty()) {
                Log.w(TAG, "Skipping enum setting $id without options")
                continue
            }
            val min = if (obj.has("min") && !obj.isNull("min")) obj.optInt("min") else null
            val max = if (obj.has("max") && !obj.isNull("max")) obj.optInt("max") else null
            val scope = if (obj.optString("scope") == "language") {
                SettingScope.LANGUAGE
            } else {
                SettingScope.APPLICATION
            }
            val def = SettingDefinition(
                key = id,
                title = titleFromId(id),
                category = obj.optString("category", "Text Editor"),
                description = obj.optString("description"),
                type = type,
                defaultValue = Unit,
                options = options,
                min = min,
                max = max,
                scope = scope
            )
            val rawDefault: Any? = when (type) {
                SettingType.BOOLEAN -> if (obj.has("default")) obj.optBoolean("default") else null
                SettingType.INT -> obj.opt("default")
                SettingType.ENUM, SettingType.STRING -> if (obj.has("default")) obj.optString("default") else null
                SettingType.PATTERN_MAP -> null
            }
            val validatedDefault = rawDefault?.let { validateValue(def, it, clampRange = false) }
            if (validatedDefault == null) {
                Log.w(TAG, "Skipping setting $id with invalid default")
                continue
            }
            result.add(def.copy(defaultValue = validatedDefault))
        }
        return result
    }

    private fun titleFromId(id: String): String {
        val remainder = id.removePrefix("editor.")
        val segments = remainder.split('.').map { segment ->
            segment.split(Regex("(?<=[a-z0-9])(?=[A-Z])"))
                .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        }
        return "Editor: " + segments.joinToString(": ")
    }

    // Export JSON object for Monaco / Web bridge
    fun getSettingsJsonObject(): JSONObject {
        val json = JSONObject()
        _settingsState.value.forEach { (k, v) ->
            json.put(k, v)
        }
        return json
    }

    /**
     * Resolves the primary background color matching the configured editor theme
     * for instant pre-painting on native WebView canvas and splash layers.
     */
    fun getThemeBackgroundColor(): Int {
        val theme = getOrDefault<String>(KEY_EDITOR_THEME, "vs-dark")
        return when (theme) {
            "vs", "vs-light", "light-plus" -> android.graphics.Color.WHITE
            "hc-black" -> android.graphics.Color.BLACK
            else -> 0xFF1E1E1E.toInt()
        }
    }

    // Backward compatibility properties for any legacy components
    var showHiddenFiles: Boolean
        get() = getOrDefault(KEY_FILES_SHOW_HIDDEN, false)
        set(value) = set(KEY_FILES_SHOW_HIDDEN, value)

    @Suppress("UNCHECKED_CAST")
    fun getFilesExclude(): Map<String, Boolean> {
        return getOrDefault(KEY_FILES_EXCLUDE, DEFAULT_FILES_EXCLUDE)
    }

    @Suppress("UNCHECKED_CAST")
    fun getSearchExclude(): Map<String, Boolean> {
        return getOrDefault(KEY_SEARCH_EXCLUDE, DEFAULT_SEARCH_EXCLUDE)
    }

    fun isSearchUseIgnoreFiles(): Boolean {
        return getOrDefault(KEY_SEARCH_USE_IGNORE_FILES, true)
    }

    /**
     * Resolves the combined effective exclude patterns for search,
     * mirroring VS Code's search.ts getExcludes() architecture.
     */
    fun getEffectiveSearchExcludes(): Map<String, Boolean> {
        val result = mutableMapOf<String, Boolean>()
        result.putAll(getFilesExclude())
        result.putAll(getSearchExclude())
        return result
    }

    @Suppress("UNCHECKED_CAST")
    fun setPatternEnabled(settingKey: String, pattern: String, enabled: Boolean) {
        val current = (getOrDefault(settingKey, emptyMap<String, Boolean>())).toMutableMap()
        current[pattern] = enabled
        set(settingKey, current)
    }

    @Suppress("UNCHECKED_CAST")
    fun addPattern(settingKey: String, pattern: String) {
        val current = (getOrDefault(settingKey, emptyMap<String, Boolean>())).toMutableMap()
        current[pattern] = true
        set(settingKey, current)
    }

    @Suppress("UNCHECKED_CAST")
    fun removePattern(settingKey: String, pattern: String) {
        val current = (getOrDefault(settingKey, emptyMap<String, Boolean>())).toMutableMap()
        current.remove(pattern)
        set(settingKey, current)
    }

    var folderAnimationEnabled: Boolean = true
    var densityScale: Float = 1.0f
    var naturalSort: Boolean = true
    var bottomBarScale: Float = 1.0f
    var showThumbnails: Boolean = true
    var fileNameMaxLines: Int = 2
    var activePaneHighlightEnabled: Boolean = true
    var isRootEnabled: Boolean = false
    var folderAnimationStyle: String = "slide"
}
