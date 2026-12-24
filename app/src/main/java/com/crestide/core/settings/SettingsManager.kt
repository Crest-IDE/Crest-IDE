package com.crestide.core.settings

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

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

    // Persisted user layer: values exactly as stored in settings.json.
    // Unknown keys are retained verbatim (type-normalized only); defaults
    // are NEVER written here. Guarded by lock; the only map ever persisted.
    private var userModel: MutableMap<String, Any> = mutableMapOf()

    // Reactive EffectiveModel: valid user value ?? current default, per
    // registered key, plus unknown user keys passed through. Only ever
    // published with already-persisted (or disk-loaded) user state, so
    // lock-free readers such as MythicBridge.getInitialSettings() can
    // never observe unpersisted state.
    private val _settingsState = MutableStateFlow<Map<String, Any>>(emptyMap())
    val settingsState: StateFlow<Map<String, Any>> = _settingsState.asStateFlow()

    // Listeners for setting changes (guarded by lock; notified via snapshot).
    private val changeListeners = mutableListOf<(key: String, value: Any) -> Unit>()

    // True once Mythic's editor schema has replaced the baked-in editor
    // definitions (one-time seeded-default migration gate). Guarded by lock.
    private var editorSchemaReplaced = false

    // Persisted counterpart of the migration gate, read from the internal
    // meta file at load: true once the baked→Mythic seeded-default migration
    // has completed in ANY process, so R3 never re-runs on later restarts.
    // Guarded by lock.
    private var persistedSchemaMigrated = false

    // Layer 4: monotonic UserModel revision + hash of its canonical
    // serialization. Updated together with userModel inside lock at every
    // commit where the serialized form actually changed. Guarded by lock.
    private var userModelRevision: Long = 0L
    private var userModelSerializedHash: String = ""

    // UserModel-change listeners (revision, serializedHash); notified via
    // snapshot outside lock, after effective listeners. Guarded by lock.
    private val userModelListeners = mutableListOf<(revision: Long, hash: String) -> Unit>()

    /** Atomic snapshot: deep-copied model + revision + hash + serialized form from ONE lock acquisition. */
    class UserModelSnapshot(
        val model: Map<String, Any>,
        val revision: Long,
        val serializedHash: String,
        val serialized: String
    )

    private sealed interface AtomicWriteOutcome {
        data class Success(val hash: String) : AtomicWriteOutcome
        data object DiskChanged : AtomicWriteOutcome
        data object IoFailure : AtomicWriteOutcome
    }

    enum class PersistStage { BeforeDiskHashCheck, AfterDiskHashCheck, AfterRename }

    /** Test-only deterministic race seam; always null in production. */
    internal var persistCheckpointHook: ((PersistStage) -> Unit)? = null

    sealed interface BufferMergeOutcome {
        data class Success(
            val mergedModel: Map<String, Any>,
            val nextBase: Map<String, Any>,
            val serializedHash: String,
            val conflicts: List<String>,
            val invalidKeys: List<String>
        ) : BufferMergeOutcome

        data class ParseFailure(val error: Exception) : BufferMergeOutcome
        data object DiskInvalid : BufferMergeOutcome
        data object UntrustedBase : BufferMergeOutcome
        data class PersistFailed(val diskChangedExhausted: Boolean) : BufferMergeOutcome
    }

    companion object {
        private const val ABSENT_DISK_HASH = "<absent>"

        // Categories
        const val CAT_COMMONLY_USED = "Commonly Used"
        const val CAT_FILES = "Files (Auto Save)"
        const val CAT_EDITOR = "Text Editor"
        const val CAT_SEARCH = "Search"
        const val CAT_TERMINAL = "Terminal"
        const val CAT_APPEARANCE = "Appearance"
        const val CAT_WINDOW = "Window"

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

        /**
         * Whether the idle secondary editor surface is pre-warmed so opening Split
         * does not boot the editor engine from scratch. Off means Split creates the
         * secondary pane lazily (a slightly slower first split, but one fewer idle
         * WebView/Chromium renderer resident while single-paned).
         *
         * Deliberately in the `workbench.` namespace, not `editor.`: after the Mythic
         * handshake [replaceEditorDefinitions] replaces every non-theme `editor.*`
         * definition with Mythic's schema, which would drop this (Crest-owned) one and
         * silently disable the toggle.
         */
        const val KEY_EDITOR_PREWARM_SECONDARY = "workbench.prewarmSecondaryPane"

        const val KEY_TERMINAL_FONT_SIZE = "terminal.integrated.fontSize"
        const val KEY_TERMINAL_CURSOR_STYLE = "terminal.integrated.cursorStyle"
        const val KEY_TERMINAL_DEFAULT_SHELL = "terminal.integrated.shell"

        /**
         * Hides the Android *system* status bar (the platform bar at the top of the
         * screen). Not to be confused with [com.crestide.ui.components.CrestStatusBar],
         * the VS Code-style workbench status bar, which is never affected by this.
         *
         * Deliberately in the `window.` namespace: after the Mythic handshake
         * [replaceEditorDefinitions] replaces every non-theme `editor.*` definition
         * with Mythic's schema, which would drop this (Crest-owned) one and silently
         * ignore the preference.
         */
        const val KEY_WINDOW_HIDE_STATUS_BAR = "window.hideStatusBar"

        /**
         * Hides the Termux-style extra keys toolbar (ESC/CTRL/ALT/arrows slab) that
         * sits above the workbench status bar. The workbench status bar itself stays
         * visible; only the typing aid is removed.
         */
        const val KEY_WINDOW_HIDE_EXTRA_KEYS = "window.hideExtraKeys"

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
                key = KEY_EDITOR_PREWARM_SECONDARY,
                title = "Editor: Pre-warm Secondary Pane",
                category = CAT_EDITOR,
                description = "Keeps an idle secondary editor surface loaded so opening a split pane is instant. Disabling it saves one resident editor engine while you stay in a single pane; the first split then boots it on demand.",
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
            ),
            SettingDefinition(
                key = KEY_WINDOW_HIDE_STATUS_BAR,
                title = "Window: Hide System Status Bar",
                category = CAT_WINDOW,
                description = "Hides the Android system status bar (clock, battery, notifications). The workbench status bar inside the editor is not affected. Applies immediately.",
                type = SettingType.BOOLEAN,
                defaultValue = false
            ),
            SettingDefinition(
                key = KEY_WINDOW_HIDE_EXTRA_KEYS,
                title = "Window: Hide Extra Keys Toolbar",
                category = CAT_WINDOW,
                description = "Hides the Termux-style extra keys toolbar (ESC, CTRL, ALT, arrows) above the workbench status bar, giving the editor and terminal more height. Applies immediately.",
                type = SettingType.BOOLEAN,
                defaultValue = false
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
     * Normalizes a parsed settings JSON object into a UserModel map:
     * registered keys validated (editor keys retain raw when invalid under
     * the baked def — deferred validation), unknown keys retained verbatim.
     * Idempotent: normalizing an already-normalized map yields the same map.
     */
    private fun normalizeLoadedUserLocked(json: JSONObject): MutableMap<String, Any> {
        val loadedUser = mutableMapOf<String, Any>()
        val definedKeys = SCHEMA.map { it.key }.toSet()
        SCHEMA.forEach { def ->
            if (json.has(def.key)) {
                val raw = json.opt(def.key)
                val validated = validatedFromJson(def, raw)
                when {
                    validated != null -> loadedUser[def.key] = validated
                    def.key.startsWith("editor.") && def.key != KEY_EDITOR_THEME ->
                        normalizeRawValue(raw)?.let { loadedUser[def.key] = it }
                    else -> Unit // invalid: omit, effective falls back to default
                }
            }
        }
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in definedKeys) {
                normalizeRawValue(json.opt(key))?.let { loadedUser[key] = it }
            }
        }
        return loadedUser
    }

    /** Parses raw settings JSON into a normalized UserModel map, or null on syntax error. */
    fun parseUserModelJson(rawJson: String): Map<String, Any>? {
        val json = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return null
        }
        return synchronized(lock) { normalizeLoadedUserLocked(json) }
    }

    /**
     * Loads settings from settings.json or initializes defaults.
     * Invalid persisted entries fall back to their definition default
     * per key (never discarding unrelated valid values).
     */
    fun loadSettings() {
        var userNotification: Pair<Long, String>? = null
        synchronized(lock) {
            persistedSchemaMigrated = readInternalMetaLocked()
            val loadedUser = mutableMapOf<String, Any>()

            // UserModel = settings.json contents only. Defaults are NOT
            // filled in here (they live in the runtime DefaultModel and are
            // overlaid by computeEffectiveLocked); a missing file simply
            // means an empty UserModel — nothing is seeded or written.
            if (settingsFile.exists()) {
                try {
                    val json = JSONObject(settingsFile.readText())
                    loadedUser.putAll(normalizeLoadedUserLocked(json))
                } catch (e: Exception) {
                    // Preserve corrupt file byte-for-byte, recover with an
                    // empty UserModel (effective defaults in memory only).
                    // Reseeding here would destroy the user's file before
                    // they can inspect/fix it; the .bak copy is the recovery
                    // path. The next successful persist (set(), schema
                    // handshake, ...) overwrites settings.json.
                    Log.e(TAG, "Error reading settings.json, preserving file and falling back to defaults", e)
                    backupCorruptSettingsFileLocked()
                }
            }

            userModel = loadedUser
            _settingsState.value = computeEffectiveLocked()
            userNotification = updateUserModelMetaLocked()
        }
        userNotification?.let { (rev, hash) -> notifyUserModelListeners(rev, hash) }
    }

    /**
     * EffectiveModel = for each registered key, the user value when valid
     * under the CURRENT definition, otherwise the definition default;
     * unknown user keys pass through raw. MUST be called under [lock].
     * Never persisted — only [userModel] is.
     */
    private fun computeEffectiveLocked(): Map<String, Any> {
        val effective = mutableMapOf<String, Any>()
        for (def in SCHEMA) {
            val userValue = userModel[def.key]
            effective[def.key] = when {
                userValue == null -> def.defaultValue
                // Live Mythic schema not registered yet this process: defer
                // only editor RANGE validation (baked int ranges may be
                // narrower than Mythic's). Type/enum validation still runs
                // against the baked def, so wrong-typed values fall back
                // to the default instead of reaching typed getters.
                !editorSchemaReplaced &&
                    def.key.startsWith("editor.") && def.key != KEY_EDITOR_THEME &&
                    def.type == SettingType.INT && userValue is Number &&
                    userValue.toDouble().let { it.isFinite() && it % 1.0 == 0.0 } ->
                    normalizeRawValue(userValue) ?: def.defaultValue
                else -> validateValue(def, userValue, clampRange = false) ?: def.defaultValue
            }
        }
        for ((key, value) in userModel) {
            if (key !in effective) {
                effective[key] = value
            }
        }
        return effective
    }

    /** Type-normalize a raw JSON/Kotlin value for retention in [userModel]. */
    private fun normalizeRawValue(raw: Any?): Any? {
        if (raw == null) return null
        if (raw is Double && raw.isFinite() && raw % 1.0 == 0.0 &&
            raw >= Int.MIN_VALUE && raw <= Int.MAX_VALUE
        ) {
            return raw.toInt()
        }
        return raw
    }

    /** Canonical UserModel serialization — the single form hash/persist agree on. */
    private fun serializeUserModelLocked(model: Map<String, Any>): String =
        toJsonObject(model).toString(2)

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * Recomputes revision/hash after a [userModel] swap. MUST be called under
     * [lock] immediately after assigning userModel. Returns (revision, hash)
     * to notify outside the lock, or null when serialization is unchanged.
     */
    private fun updateUserModelMetaLocked(): Pair<Long, String>? {
        val newHash = sha256Hex(serializeUserModelLocked(userModel).toByteArray(Charsets.UTF_8))
        if (newHash == userModelSerializedHash) return null
        userModelSerializedHash = newHash
        userModelRevision++
        return Pair(userModelRevision, newHash)
    }

    fun addUserModelChangeListener(listener: (revision: Long, hash: String) -> Unit) {
        synchronized(lock) { userModelListeners.add(listener) }
    }

    fun removeUserModelChangeListener(listener: (revision: Long, hash: String) -> Unit) {
        synchronized(lock) { userModelListeners.remove(listener) }
    }

    /** Notifies a snapshot of UserModel listeners outside [lock]; failures are isolated per listener. */
    private fun notifyUserModelListeners(revision: Long, hash: String) {
        val snapshot = synchronized(lock) { userModelListeners.toList() }
        for (listener in snapshot) {
            try {
                listener(revision, hash)
            } catch (e: Exception) {
                Log.e(TAG, "UserModel listener error rev=$revision", e)
            }
        }
    }

    /** Atomic defensive snapshot: deep copy + revision + hash + serialized form from one lock acquisition. */
    fun getUserModelSnapshot(): UserModelSnapshot = synchronized(lock) {
        val serialized = serializeUserModelLocked(userModel)
        UserModelSnapshot(
            model = deepCopyUserModelLocked(),
            revision = userModelRevision,
            serializedHash = sha256Hex(serialized.toByteArray(Charsets.UTF_8)),
            serialized = serialized
        )
    }

    /** Hash of the canonical serialization of an arbitrary model map (e.g. a parsed buffer base). */
    fun serializedHashOfModel(model: Map<String, Any>): String =
        sha256Hex(serializeUserModelLocked(model).toByteArray(Charsets.UTF_8))

    private fun deepCopyUserModelLocked(): Map<String, Any> {
        val copy = LinkedHashMap<String, Any>()
        for ((key, value) in userModel) {
            copy[key] = (deepCopyValue(value) ?: JSONObject.NULL) as Any
        }
        return copy
    }

    private fun deepCopyValue(value: Any?): Any? {
        if (value == null || value === JSONObject.NULL) return value
        return when (value) {
            is Map<*, *> -> LinkedHashMap<String, Any>().apply {
                for ((k, v) in value) {
                    put(k.toString(), (deepCopyValue(v) ?: JSONObject.NULL) as Any)
                }
            }
            is List<*> -> ArrayList<Any>().apply {
                for (v in value) add((deepCopyValue(v) ?: JSONObject.NULL) as Any)
            }
            is Array<*> -> ArrayList<Any>().apply {
                for (v in value) add((deepCopyValue(v) ?: JSONObject.NULL) as Any)
            }
            is JSONObject -> JSONObject().apply {
                val keys = value.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, (deepCopyValue(value.opt(k)) ?: JSONObject.NULL) as Any)
                }
            }
            is JSONArray -> JSONArray().apply {
                for (i in 0 until value.length()) {
                    put((deepCopyValue(value.opt(i)) ?: JSONObject.NULL) as Any)
                }
            }
            else -> value
        }
    }

    /** Best-effort copy of an unparseable settings file. Called under [lock]. */
    private fun backupCorruptSettingsFileLocked() {
        try {
            val backup = File(settingsFile.parentFile ?: File("."), settingsFile.name + ".bak")
            settingsFile.copyTo(backup, overwrite = true)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to back up corrupt settings.json", e)
        }
    }

    // Internal migration meta lives in a sibling file, never inside the
    // user-edited settings.json. Missing/corrupt meta reads as "not migrated"
    // (fail-safe: R3 may re-run once, exactly like the pre-marker behavior).
    private fun internalMetaFile(): File =
        File(settingsFile.parentFile ?: File("."), settingsFile.name + ".meta")

    private fun readInternalMetaLocked(): Boolean {
        return try {
            val meta = internalMetaFile()
            if (!meta.exists()) {
                false
            } else {
                JSONObject(meta.readText()).optBoolean("schemaMigrated", false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read internal settings meta", e)
            false
        }
    }

    private fun writeInternalMetaLocked(migrated: Boolean): Boolean {
        val dir = settingsFile.parentFile ?: File(".")
        val metaFile = internalMetaFile()
        val tmpFile = File(dir, metaFile.name + ".tmp." + UUID.randomUUID())
        var written = false
        try {
            dir.mkdirs()
            FileOutputStream(tmpFile).use { out ->
                out.write(JSONObject().put("schemaMigrated", migrated).toString(2).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            written = tmpFile.renameTo(metaFile)
            if (!written) {
                Log.e(TAG, "Failed to rename internal settings meta into place")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write internal settings meta", e)
        }
        if (tmpFile.exists()) {
            tmpFile.delete()
        }
        return written
    }

    /**
     * Write settings map to settings.json. MUST be called under [lock].
     * Returns false (already logged) on failure; callers must then keep the
     * last committed state and skip publishing/notifying.
     *
     * Atomic: content is written+fsynced to a unique temp file in the same
     * directory, then renamed over settings.json, so concurrent readers
     * (other manager instances, RootfsManager, the editor) only ever observe
     * a complete old or complete new file — never a truncated/partial one.
     */
    private fun persistJsonLocked(map: Map<String, Any>): Boolean {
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
        return atomicWriteLocked(settingsFile, json.toString(2), null) is AtomicWriteOutcome.Success
    }

    /** (readOk, hashOrNullIfAbsent) for [file]; readOk=false only on I/O error. */
    private fun readDiskHash(file: File): Pair<Boolean, String?> {
        return try {
            if (!file.exists()) {
                Pair(true, null)
            } else {
                Pair(true, sha256Hex(file.readBytes()))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read disk hash for ${file.name}", e)
            Pair(false, null)
        }
    }

    /**
     * Shared atomic core (Layer 0 guarantees: unique temp in same directory,
     * write+flush+fsync before close, rename, temp cleanup on every path).
     * With a non-null [expectedDiskHash] the current disk hash is validated
     * after the temp is synced and immediately before rename, then verified
     * again after rename; mismatch yields DiskChanged rather than writing.
     * A null [expectedDiskHash] is exactly the legacy unconditional write.
     * MUST be called under [lock].
     */
    private fun atomicWriteLocked(
        targetFile: File,
        content: String,
        expectedDiskHash: String?
    ): AtomicWriteOutcome {
        val dir = targetFile.parentFile ?: File(".")
        val tmpFile = File(dir, targetFile.name + ".tmp." + UUID.randomUUID())
        val contentBytes = content.toByteArray(Charsets.UTF_8)
        try {
            dir.mkdirs()
            FileOutputStream(tmpFile).use { out ->
                out.write(contentBytes)
                out.flush()
                out.fd.sync()
            }
            if (expectedDiskHash != null) {
                persistCheckpointHook?.invoke(PersistStage.BeforeDiskHashCheck)
                val (readOk, currentHash) = readDiskHash(targetFile)
                if (!readOk) {
                    Log.e(TAG, "Failed to verify disk hash before persist; aborting write")
                    if (tmpFile.exists()) tmpFile.delete()
                    return AtomicWriteOutcome.DiskChanged
                }
                val matches = if (expectedDiskHash == ABSENT_DISK_HASH) {
                    currentHash == null
                } else {
                    currentHash == expectedDiskHash
                }
                if (!matches) {
                    if (tmpFile.exists()) tmpFile.delete()
                    return AtomicWriteOutcome.DiskChanged
                }
                persistCheckpointHook?.invoke(PersistStage.AfterDiskHashCheck)
            }
            if (!tmpFile.renameTo(targetFile)) {
                Log.e(TAG, "Failed to rename temp settings file into place")
                if (tmpFile.exists()) tmpFile.delete()
                return AtomicWriteOutcome.IoFailure
            }
            persistCheckpointHook?.invoke(PersistStage.AfterRename)
            if (expectedDiskHash != null) {
                val (readOk, verifyHash) = readDiskHash(targetFile)
                if (!readOk || verifyHash != sha256Hex(contentBytes)) {
                    return AtomicWriteOutcome.DiskChanged
                }
            }
            return AtomicWriteOutcome.Success(sha256Hex(contentBytes))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist settings.json", e)
            if (tmpFile.exists()) tmpFile.delete()
            return AtomicWriteOutcome.IoFailure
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
        var userNotification: Pair<Long, String>? = null
        val notification: Pair<String, Any>? = synchronized(lock) {
            val def = SCHEMA.find { it.key == key }
            if (def == null) {
                Log.w(TAG, "Ignoring unknown setting key: $key")
                return@synchronized null
            }
            // Before the live Mythic schema is registered this process, editor
            // INT values are accepted unclamped (range deferred to the live
            // schema); type/enum validation still runs against the baked def.
            val validated = if (!editorSchemaReplaced &&
                def.key.startsWith("editor.") && def.key != KEY_EDITOR_THEME &&
                def.type == SettingType.INT && value is Number &&
                value.toDouble().let { it.isFinite() && it % 1.0 == 0.0 }
            ) {
                normalizeRawValue(value)
            } else {
                validateValue(def, value, clampRange = true)
            }
            if (validated == null) {
                Log.w(TAG, "Rejecting invalid value for $key: $value")
                return@synchronized null
            }
            // Explicit values are stored even when equal to the default;
            // only reset() removes keys. Persist UserModel only.
            val newUserModel = userModel.toMutableMap()
            newUserModel[key] = validated
            if (!persistJsonLocked(newUserModel)) {
                // Keep last committed state; failure already logged.
                return@synchronized null
            }
            userModel = newUserModel
            _settingsState.value = computeEffectiveLocked()
            userNotification = updateUserModelMetaLocked()
            Pair(key, validated)
        }
        notification?.let { (k, v) -> notifyListeners(listOf(k to v)) }
        userNotification?.let { (rev, hash) -> notifyUserModelListeners(rev, hash) }
    }

    /** Removes ONLY [key] from the user layer (effective falls back to its default). */
    fun reset(key: String) {
        var userNotification: Pair<Long, String>? = null
        val notification: Pair<String, Any>? = synchronized(lock) {
            if (key !in userModel) return@synchronized null
            val newUserModel = userModel.toMutableMap()
            newUserModel.remove(key)
            if (!persistJsonLocked(newUserModel)) {
                return@synchronized null
            }
            userModel = newUserModel
            val effective = computeEffectiveLocked()
            _settingsState.value = effective
            userNotification = updateUserModelMetaLocked()
            effective[key]?.let { key to it }
        }
        notification?.let { (k, v) -> notifyListeners(listOf(k to v)) }
        userNotification?.let { (rev, hash) -> notifyUserModelListeners(rev, hash) }
    }

    /** Removes every registered key from the user layer; unknown keys are retained. */
    fun resetAll() {
        var userNotification: Pair<Long, String>? = null
        val notifications: List<Pair<String, Any>>? = synchronized(lock) {
            val definedKeys = SCHEMA.map { it.key }.toSet()
            val newUserModel = userModel.filterKeys { it !in definedKeys }.toMutableMap()
            if (!persistJsonLocked(newUserModel)) {
                null
            } else {
                userModel = newUserModel
                val effective = computeEffectiveLocked()
                _settingsState.value = effective
                userNotification = updateUserModelMetaLocked()
                SCHEMA.mapNotNull { def -> effective[def.key]?.let { def.key to it } }
            }
        }
        notifications?.let { notifyListeners(it) }
        userNotification?.let { (rev, hash) -> notifyUserModelListeners(rev, hash) }
    }

    fun isModified(key: String): Boolean {
        val userValue = synchronized(lock) { userModel[key] } ?: return false
        val def = SCHEMA.find { it.key == key } ?: return true
        return validateValue(def, userValue, clampRange = false) != null
    }

    /** Absolute path of the persisted settings file (no creation side effect). */
    val settingsFilePath: String
        get() = settingsFile.absolutePath

    fun getSettingsFile(): File {
        synchronized(lock) {
            if (!settingsFile.exists()) {
                // Create the file (possibly "{}") from the user layer only;
                // defaults are runtime-only and never written.
                persistJsonLocked(userModel.toMap())
            }
        }
        return settingsFile
    }

    fun getRawJson(): String {
        if (settingsFile.exists()) {
            return settingsFile.readText()
        }
        return toJsonObject(getUserModelSnapshot().model).toString(2)
    }

    fun setRawJson(rawJson: String, persistFormatted: Boolean = true): Result<Unit> {
        val parsed = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return Result.failure(e)
        }

        var userNotification: Pair<Long, String>? = null
        val notifications: List<Pair<String, Any>>? = synchronized(lock) {
            val oldEffective = _settingsState.value
            val newUserModel = userModel.toMutableMap()
            val definedKeys = SCHEMA.map { it.key }.toSet()

            SCHEMA.forEach { def ->
                if (parsed.has(def.key)) {
                    // Per-key validation: invalid entries keep the committed value.
                    validatedFromJson(def, parsed.opt(def.key))?.let { newUserModel[def.key] = it }
                }
            }
            // Unknown keys from the raw document are retained in the user layer.
            val parsedKeys = parsed.keys()
            while (parsedKeys.hasNext()) {
                val key = parsedKeys.next()
                if (key !in definedKeys) {
                    normalizeRawValue(parsed.opt(key))?.let { newUserModel[key] = it }
                }
            }

            // persistFormatted=false means the caller already committed the file
            // externally (editor save flow in MainViewModel); publishing then
            // still reflects committed disk state.
            val persisted = if (persistFormatted) {
                persistJsonLocked(newUserModel)
            } else {
                true
            }
            if (!persisted) {
                Log.e(TAG, "Failed to persist settings.json in setRawJson; keeping last committed state")
                null
            } else {
                userModel = newUserModel
                val newEffective = computeEffectiveLocked()
                _settingsState.value = newEffective
                userNotification = updateUserModelMetaLocked()
                newEffective.entries
                    .filter { (k, v) -> oldEffective[k]?.toString() != v.toString() }
                    .map { it.toPair() }
            }
        }
        if (notifications == null) {
            return Result.failure(IllegalStateException("Failed to persist settings.json"))
        }
        notifyListeners(notifications)
        userNotification?.let { (rev, hash) -> notifyUserModelListeners(rev, hash) }
        return Result.success(Unit)
    }

    /**
     * Layer 4 buffer-save transaction (all under [lock], atomic vs internal writers):
     * parse buffer → read disk + adopt drift → three-way merge vs [baseState] →
     * sanitize → conditional persist (expected disk hash, bounded retries on
     * DiskChanged with merge recompute) → publish. On any failure the buffer
     * side is never written to disk and manager state stays at last committed.
     * [forceEditorKeys] resolves named conflicts buffer-wins (accept-editor-all
     * passes the previously reported conflict paths).
     */
    fun applyBufferMerge(
        baseState: SettingsBaseState,
        bufferRaw: String,
        forceEditorKeys: Set<String> = emptySet()
    ): BufferMergeOutcome {
        val bufferJson = try {
            JSONObject(bufferRaw)
        } catch (e: Exception) {
            return BufferMergeOutcome.ParseFailure(e)
        }
        if (baseState is SettingsBaseState.Missing) {
            return BufferMergeOutcome.UntrustedBase
        }
        @Suppress("UNCHECKED_CAST")
        val bufferMap = SettingsMerge.normalizeValue(bufferJson) as Map<String, Any>
        var effNotification: List<Pair<String, Any>>? = null
        var userNotification: Pair<Long, String>? = null
        val outcome = synchronized(lock) {
            val oldEffective = _settingsState.value
            fun finish(result: BufferMergeOutcome): BufferMergeOutcome {
                val newEffective = computeEffectiveLocked()
                _settingsState.value = newEffective
                userNotification = updateUserModelMetaLocked()
                effNotification = newEffective.entries
                    .filter { (k, v) -> oldEffective[k]?.toString() != v.toString() }
                    .map { it.toPair() }
                return result
            }
            fun adoptDiskBestEffortLocked() {
                try {
                    if (settingsFile.exists()) {
                        val parsed = JSONObject(settingsFile.readText())
                        userModel = normalizeLoadedUserLocked(parsed)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to adopt disk settings after persist race", e)
                }
            }
            fun sanitizeLocked(merged: Map<String, Any>, diskSide: Map<String, Any>): Pair<Map<String, Any>, List<String>> {
                val candidate = merged.toMutableMap()
                val invalid = mutableListOf<String>()
                for (def in SCHEMA) {
                    if (def.key in merged) {
                        val validated = validateValue(def, merged[def.key] as Any, clampRange = false)
                        if (validated != null) {
                            candidate[def.key] = validated
                        } else {
                            invalid.add(def.key)
                            val diskValue = diskSide[def.key]
                            if (diskValue != null) candidate[def.key] = diskValue else candidate.remove(def.key)
                        }
                    }
                }
                return Pair(candidate, invalid)
            }

            var attempt = 0
            var finalOutcome: BufferMergeOutcome? = null
            while (finalOutcome == null) {
                attempt++
                val diskExists = settingsFile.exists()
                val diskBytes: ByteArray? = try {
                    if (diskExists) settingsFile.readBytes() else null
                } catch (e: Exception) {
                    return@synchronized finish(BufferMergeOutcome.DiskInvalid)
                }
                val diskHash = diskBytes?.let { sha256Hex(it) }
                var diskJson: JSONObject? = null
                var diskParseError: Exception? = null
                if (diskBytes != null) {
                    try {
                        diskJson = JSONObject(String(diskBytes, Charsets.UTF_8))
                    } catch (e: Exception) {
                        diskParseError = e
                    }
                }

                if (baseState is SettingsBaseState.UntrustedInvalidDisk &&
                    (diskParseError != null || diskBytes == null)
                ) {
                    // Recovery overlay: disk holds no parseable values to lose;
                    // buffer values overlay current manager state (setRawJson
                    // semantics), persisted with expected = current disk hash.
                    val overlay = userModel.toMutableMap()
                    val invalidOverlay = mutableListOf<String>()
                    val definedKeys = SCHEMA.map { it.key }.toSet()
                    for (def in SCHEMA) {
                        if (def.key in bufferMap) {
                            val validated = validateValue(def, bufferMap[def.key] as Any, clampRange = false)
                            if (validated != null) overlay[def.key] = validated else invalidOverlay.add(def.key)
                        }
                    }
                    for ((k, v) in bufferMap) {
                        if (k !in definedKeys) overlay[k] = v
                    }
                    if (overlay == userModel) {
                        finalOutcome = BufferMergeOutcome.Success(
                            mergedModel = deepCopyUserModelLocked(),
                            nextBase = deepCopyUserModelLocked(),
                            serializedHash = sha256Hex(serializeUserModelLocked(userModel).toByteArray(Charsets.UTF_8)),
                            conflicts = emptyList(),
                            invalidKeys = invalidOverlay
                        )
                        break
                    }
                    when (val w = atomicWriteLocked(
                        settingsFile,
                        serializeUserModelLocked(overlay),
                        diskHash ?: ABSENT_DISK_HASH
                    )) {
                        is AtomicWriteOutcome.Success -> {
                            userModel = overlay
                            finalOutcome = BufferMergeOutcome.Success(
                                mergedModel = deepCopyUserModelLocked(),
                                nextBase = deepCopyUserModelLocked(),
                                serializedHash = w.hash,
                                conflicts = emptyList(),
                                invalidKeys = invalidOverlay
                            )
                        }
                        is AtomicWriteOutcome.DiskChanged -> {
                            if (attempt < 3) continue
                            adoptDiskBestEffortLocked()
                            finalOutcome = BufferMergeOutcome.PersistFailed(diskChangedExhausted = true)
                        }
                        is AtomicWriteOutcome.IoFailure ->
                            finalOutcome = BufferMergeOutcome.PersistFailed(diskChangedExhausted = false)
                    }
                    break
                }

                if (diskParseError != null) {
                    return@synchronized finish(BufferMergeOutcome.DiskInvalid)
                }
                val diskMap = if (diskJson != null) normalizeLoadedUserLocked(diskJson) else mutableMapOf()
                if (diskMap != userModel) {
                    userModel = diskMap.toMutableMap()
                }
                if (baseState is SettingsBaseState.UntrustedInvalidDisk) {
                    // Disk became valid (externally fixed): buffer lineage is
                    // untrusted; require reopen to record a valid base.
                    return@synchronized finish(BufferMergeOutcome.UntrustedBase)
                }

                val baseMap = (baseState as SettingsBaseState.Valid).model
                val merge = SettingsMerge.threeWayMerge(baseMap, userModel, bufferMap, forceEditorKeys)
                val (candidate, invalidKeys) = sanitizeLocked(merge.merged, userModel)
                val nextBase = merge.nextBase.toMutableMap()
                for (key in invalidKeys) {
                    val candidateValue = candidate[key]
                    if (candidateValue != null) nextBase[key] = candidateValue else nextBase.remove(key)
                }

                if (candidate == userModel) {
                    finalOutcome = BufferMergeOutcome.Success(
                        mergedModel = deepCopyUserModelLocked(),
                        nextBase = (deepCopyValue(nextBase) as? Map<String, Any>) ?: nextBase,
                        serializedHash = sha256Hex(serializeUserModelLocked(userModel).toByteArray(Charsets.UTF_8)),
                        conflicts = merge.conflicts,
                        invalidKeys = invalidKeys
                    )
                    break
                }
                val content = serializeUserModelLocked(candidate)
                when (val w = atomicWriteLocked(settingsFile, content, diskHash ?: ABSENT_DISK_HASH)) {
                    is AtomicWriteOutcome.Success -> {
                        userModel = candidate.toMutableMap()
                        finalOutcome = BufferMergeOutcome.Success(
                            mergedModel = deepCopyUserModelLocked(),
                            nextBase = (deepCopyValue(nextBase) as? Map<String, Any>) ?: nextBase,
                            serializedHash = w.hash,
                            conflicts = merge.conflicts,
                            invalidKeys = invalidKeys
                        )
                    }
                    is AtomicWriteOutcome.DiskChanged -> {
                        if (attempt < 3) continue
                        adoptDiskBestEffortLocked()
                        finalOutcome = BufferMergeOutcome.PersistFailed(diskChangedExhausted = true)
                    }
                    is AtomicWriteOutcome.IoFailure ->
                        finalOutcome = BufferMergeOutcome.PersistFailed(diskChangedExhausted = false)
                }
            }
            finish(finalOutcome!!)
        }
        effNotification?.let { if (it.isNotEmpty()) notifyListeners(it) }
        userNotification?.let { (rev, hash) -> notifyUserModelListeners(rev, hash) }
        return outcome
    }

    /**
     * Replaces the baked-in editor definitions with Mythic Editor's schema
     * (EDITOR_SETTING_DEFINITIONS as JSON). Persisted values are preserved
     * (R2 validation per key; R3 seeded-default adoption only on the
     * first-ever baked→Mythic transition, gated by the persisted internal
     * meta). Crest-only sections (files/search/terminal
     * and editor.theme) are untouched. Idempotent and thread-safe: state
     * mutation + persistence are atomic under [lock]; listeners are
     * notified afterwards with changed keys only. Returns false (state
     * unchanged) on malformed schema or persistence failure.
     */
    fun replaceEditorDefinitions(schemaJson: String): Boolean {
        val incoming = parseMythicSchema(schemaJson) ?: return false
        if (incoming.isEmpty()) return false

        var userNotification: Pair<Long, String>? = null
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

            val oldEffective = _settingsState.value
            val oldSchemaKeys = SCHEMA.map { it.key }.toSet()
            val mergedKeys = merged.map { it.key }.toSet()
            // Legacy derivation: a file written by a pre-marker handshake
            // already contains Mythic-only keys, which proves the migration
            // ran in an earlier process even without a meta file.
            val derivedMigrated = !persistedSchemaMigrated &&
                userModel.keys.any { it in mergedKeys && it !in oldSchemaKeys }
            val transition = !editorSchemaReplaced && !persistedSchemaMigrated && !derivedMigrated
            // Rebuild the USER layer against the incoming definitions:
            // valid user values survive; absent/invalid entries are omitted
            // (effective falls back to the Mythic default at read time —
            // defaults themselves are never persisted).
            val newUserModel = mutableMapOf<String, Any>()
            for (def in merged) {
                val userValue = userModel[def.key]
                val validated = userValue?.let { validateValue(def, it, clampRange = false) }
                if (validated != null) {
                    val seededByBakedDefault = transition &&
                        def.key.startsWith("editor.") &&
                        def.key != KEY_EDITOR_THEME &&
                        userValue.toString() == oldDefaultsByKey[def.key]?.toString()
                    // R3 (unchanged lifecycle): seeded baked-default values
                    // adopt the Mythic default by dropping the user key.
                    if (!seededByBakedDefault) {
                        newUserModel[def.key] = validated
                    }
                }
            }
            // Retain keys that were never registered; drop keys whose
            // definition this replacement removed (obsolete settings).
            for ((key, value) in userModel) {
                if (key !in mergedKeys && key !in oldSchemaKeys) {
                    newUserModel[key] = value
                }
            }

            // Revalidation only: when the user layer is unchanged, settings.json
            // is not rewritten at all (valid user values stay byte-identical).
            if (newUserModel != userModel && !persistJsonLocked(newUserModel)) {
                Log.e(TAG, "Failed to persist settings.json in replaceEditorDefinitions; keeping last committed state")
                return@synchronized null
            }
            SCHEMA = merged
            userModel = newUserModel
            val newEffective = computeEffectiveLocked()
            _settingsState.value = newEffective
            editorSchemaReplaced = true
            userNotification = updateUserModelMetaLocked()
            if (!persistedSchemaMigrated) {
                persistedSchemaMigrated = writeInternalMetaLocked(true)
                if (!persistedSchemaMigrated) {
                    Log.w(TAG, "Schema migration marker not persisted; R3 may re-run next process")
                }
            }
            newEffective.entries
                .filter { (k, v) -> oldEffective[k]?.toString() != v.toString() }
                .map { it.toPair() }
        }
        if (notifications == null) return false
        notifyListeners(notifications)
        userNotification?.let { (rev, hash) -> notifyUserModelListeners(rev, hash) }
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

    private fun toJsonObject(map: Map<String, Any>): JSONObject {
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
        return json
    }

    /** UserModel only: values exactly as persisted in settings.json (no defaults). */
    fun getSettingsJsonObject(): JSONObject {
        return toJsonObject(getUserModelSnapshot().model)
    }

    /** EffectiveModel: defaults overlaid with valid user values. For bridge/UI consumers. */
    fun getEffectiveSettingsJsonObject(): JSONObject {
        return toJsonObject(_settingsState.value)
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
