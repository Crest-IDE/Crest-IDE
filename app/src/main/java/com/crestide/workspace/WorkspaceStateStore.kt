package com.crestide.workspace

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Persistable editor-pane snapshot. All paths are workspace-relative. */
data class PaneSnapshot(
    val tabs: List<String> = emptyList(),
    val activeTabId: String = ""
)

/** Persistable Explorer slice. All paths are workspace-relative. */
data class ExplorerSnapshot(
    val activeView: String = WorkspaceStateStore.DEFAULT_ACTIVE_VIEW,
    val projectCollapsed: Boolean = false,
    val openEditorsCollapsed: Boolean = false,
    val outlineCollapsed: Boolean = true,
    val activeFilesVisible: Boolean = true,
    val outlineVisible: Boolean = true,
    val expandedPaths: List<String> = emptyList(),
    val activeFolderPath: String? = null,
    val treeScrollIndex: Int = 0,
    val treeScrollOffset: Int = 0
)

/** Full persisted UI state for one workspace (schema-shaped, relative paths). */
data class WorkspaceUiState(
    val activeView: String = WorkspaceStateStore.DEFAULT_ACTIVE_VIEW,
    val projectCollapsed: Boolean = false,
    val openEditorsCollapsed: Boolean = false,
    val outlineCollapsed: Boolean = true,
    val activeFilesVisible: Boolean = true,
    val outlineVisible: Boolean = true,
    val expandedPaths: List<String> = emptyList(),
    val activeFolderPath: String? = null,
    val treeScrollIndex: Int = 0,
    val treeScrollOffset: Int = 0,
    val activePaneId: Int = 0,
    val panes: List<PaneSnapshot> = emptyList()
)

/**
 * Disk persistence for Explorer/window UI state, scoped to one workspace.
 *
 * Pattern follows [com.crestide.core.settings.SettingsManager]: synchronous
 * load in `init` with defaults-first tolerant parsing, a single lock guarding
 * mutation + persistence, and `Boolean`-returning saves. Two deliberate
 * deviations, both for crash-safety under frequent small writes:
 *  - writes are atomic (tmp file + rename) instead of direct `writeText`;
 *  - there is no StateFlow here — MainViewModel owns runtime state and this
 *    store is only its disk sidecar (partial saves read-modify-write the
 *    in-memory snapshot under the lock so concurrent savers cannot clobber
 *    each other's fields).
 *
 * Exactly one instance must exist per workspace: create it once (MainActivity)
 * and hand it to the ViewModel. Never construct per call site.
 */
class WorkspaceStateStore internal constructor(
    private val stateFile: File,
    val workspaceRootAbs: String
) {

    constructor(context: Context) : this(
        WorkspaceManager.getWorkspaceStateFile(context),
        WorkspaceManager.getWorkspaceDir(context).absolutePath
    )

    private val lock = Any()

    @Volatile
    private var currentState: WorkspaceUiState = loadFromDisk()

    /** The snapshot loaded at construction plus every successful save since. */
    fun snapshot(): WorkspaceUiState = currentState

    fun saveExplorer(snapshot: ExplorerSnapshot): Boolean = synchronized(lock) {
        val next = currentState.copy(
            activeView = snapshot.activeView,
            projectCollapsed = snapshot.projectCollapsed,
            openEditorsCollapsed = snapshot.openEditorsCollapsed,
            outlineCollapsed = snapshot.outlineCollapsed,
            activeFilesVisible = snapshot.activeFilesVisible,
            outlineVisible = snapshot.outlineVisible,
            expandedPaths = snapshot.expandedPaths,
            activeFolderPath = snapshot.activeFolderPath,
            treeScrollIndex = snapshot.treeScrollIndex,
            treeScrollOffset = snapshot.treeScrollOffset
        )
        if (!persistLocked(next)) return@synchronized false
        currentState = next
        true
    }

    fun savePanes(panes: List<PaneSnapshot>, activePaneId: Int): Boolean = synchronized(lock) {
        val next = currentState.copy(panes = panes, activePaneId = activePaneId)
        if (!persistLocked(next)) return@synchronized false
        currentState = next
        true
    }

    /** Absolute path → workspace-relative path, or null when outside the workspace. */
    fun relativize(absolutePath: String): String? = relativize(absolutePath, workspaceRootAbs)

    /** Workspace-relative path → absolute path, or null for unsafe/invalid entries. */
    fun absolutize(relativePath: String): String? = absolutize(relativePath, workspaceRootAbs)

    private fun loadFromDisk(): WorkspaceUiState {
        if (!stateFile.exists()) return WorkspaceUiState()
        return try {
            val json = JSONObject(stateFile.readText())
            // Unknown future schema: fall back to defaults rather than guessing.
            if (json.optInt(KEY_VERSION, 0) > SCHEMA_VERSION) {
                WorkspaceUiState()
            } else {
                parseState(json)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error reading ui-state.json, recreating with defaults", e)
            WorkspaceUiState()
        }
    }

    private fun parseState(json: JSONObject): WorkspaceUiState {
        val sections = json.optJSONObject(KEY_SECTIONS)
        val scroll = json.optJSONObject(KEY_TREE_SCROLL)

        val activeViewRaw = json.optString(KEY_ACTIVE_VIEW, DEFAULT_ACTIVE_VIEW)
        val activeView = if (activeViewRaw in VALID_ACTIVE_VIEWS) activeViewRaw else DEFAULT_ACTIVE_VIEW

        val expanded = parseRelativePaths(json.optJSONArray(KEY_EXPANDED_PATHS))
        val activeFolder = json.optString(KEY_ACTIVE_FOLDER, "")
            .takeIf { absolutize(it, workspaceRootAbs) != null && it.isNotEmpty() }

        val panes = mutableListOf<PaneSnapshot>()
        val panesJson = json.optJSONArray(KEY_PANES)
        if (panesJson != null) {
            for (i in 0 until panesJson.length()) {
                val paneObj = panesJson.optJSONObject(i) ?: continue
                val tabs = parseRelativePaths(paneObj.optJSONArray(KEY_TABS))
                val activeRaw = paneObj.optString(KEY_ACTIVE_TAB, "")
                val active = if (absolutize(activeRaw, workspaceRootAbs) != null) activeRaw else ""
                panes += PaneSnapshot(tabs = tabs, activeTabId = active)
            }
        }

        return WorkspaceUiState(
            activeView = activeView,
            projectCollapsed = sections?.optBoolean(KEY_PROJECT, false) ?: false,
            openEditorsCollapsed = sections?.optBoolean(KEY_OPEN_EDITORS, false) ?: false,
            // VS Code parity: Outline is collapsed by default.
            outlineCollapsed = sections?.optBoolean(KEY_OUTLINE, true) ?: true,
            activeFilesVisible = sections?.optBoolean(KEY_ACTIVE_FILES_VISIBLE, true) ?: true,
            outlineVisible = sections?.optBoolean(KEY_OUTLINE_VISIBLE, true) ?: true,
            expandedPaths = expanded,
            activeFolderPath = activeFolder,
            treeScrollIndex = (scroll?.optInt(KEY_SCROLL_INDEX, 0) ?: 0).coerceAtLeast(0),
            treeScrollOffset = (scroll?.optInt(KEY_SCROLL_OFFSET, 0) ?: 0).coerceAtLeast(0),
            activePaneId = json.optInt(KEY_ACTIVE_PANE, 0).coerceAtLeast(0),
            panes = panes
        )
    }

    /** Keeps only entries that are valid workspace-relative paths, order preserved. */
    private fun parseRelativePaths(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val raw = array.opt(i) as? String ?: continue
            if (absolutize(raw, workspaceRootAbs) != null) result += raw
        }
        return result
    }

    /** MUST be called under [lock]. Atomic via tmp file + rename in the same directory. */
    private fun persistLocked(state: WorkspaceUiState): Boolean {
        return try {
            val parent = stateFile.parentFile ?: return false
            parent.mkdirs()
            val tmp = File(parent, stateFile.name + TMP_SUFFIX)
            tmp.writeText(toJson(state).toString(2))
            if (!tmp.renameTo(stateFile)) {
                tmp.delete()
                Log.e(TAG, "Failed to rename tmp ui-state into place")
                return false
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist ui-state.json", e)
            false
        }
    }

    private fun toJson(state: WorkspaceUiState): JSONObject {
        val panesJson = JSONArray()
        state.panes.forEach { pane ->
            panesJson.put(
                JSONObject()
                    .put(KEY_ACTIVE_TAB, pane.activeTabId)
                    .put(KEY_TABS, JSONArray(pane.tabs))
            )
        }
        return JSONObject()
            .put(KEY_VERSION, SCHEMA_VERSION)
            .put(KEY_ACTIVE_VIEW, state.activeView)
            .put(
                KEY_SECTIONS, JSONObject()
                    .put(KEY_PROJECT, state.projectCollapsed)
                    .put(KEY_OPEN_EDITORS, state.openEditorsCollapsed)
                    .put(KEY_OUTLINE, state.outlineCollapsed)
                    .put(KEY_ACTIVE_FILES_VISIBLE, state.activeFilesVisible)
                    .put(KEY_OUTLINE_VISIBLE, state.outlineVisible)
            )
            .put(KEY_EXPANDED_PATHS, JSONArray(state.expandedPaths))
            .put(KEY_ACTIVE_FOLDER, state.activeFolderPath ?: JSONObject.NULL)
            .put(
                KEY_TREE_SCROLL, JSONObject()
                    .put(KEY_SCROLL_INDEX, state.treeScrollIndex)
                    .put(KEY_SCROLL_OFFSET, state.treeScrollOffset)
            )
            .put(KEY_ACTIVE_PANE, state.activePaneId)
            .put(KEY_PANES, panesJson)
    }

    /** Absolute-path pane produced by [restorePanes]. */
    data class RestoredPane(
        val tabs: List<String>,
        val activeTabId: String
    )

    companion object {
        private const val TAG = "WorkspaceStateStore"
        private const val SCHEMA_VERSION = 2
        private const val TMP_SUFFIX = ".tmp"

        const val DEFAULT_ACTIVE_VIEW = "EXPLORER"
        private val VALID_ACTIVE_VIEWS = setOf("EXPLORER", "SEARCH", "SOURCE_CONTROL")

        private const val KEY_VERSION = "version"
        private const val KEY_ACTIVE_VIEW = "activeView"
        private const val KEY_SECTIONS = "sections"
        private const val KEY_PROJECT = "project"
        private const val KEY_OPEN_EDITORS = "openEditors"
        private const val KEY_OUTLINE = "outline"
        private const val KEY_ACTIVE_FILES_VISIBLE = "activeFilesVisible"
        private const val KEY_OUTLINE_VISIBLE = "outlineVisible"
        private const val KEY_EXPANDED_PATHS = "expandedPaths"
        private const val KEY_ACTIVE_FOLDER = "activeFolderPath"
        private const val KEY_TREE_SCROLL = "treeScroll"
        private const val KEY_SCROLL_INDEX = "index"
        private const val KEY_SCROLL_OFFSET = "offset"
        private const val KEY_ACTIVE_PANE = "activePaneId"
        private const val KEY_PANES = "panes"
        private const val KEY_TABS = "tabs"
        private const val KEY_ACTIVE_TAB = "activeTabId"

        /** Max editor panes the split layout supports (mirrors `splitEditor`). */
        const val MAX_PANES = 2

        /**
         * Converts an absolute in-workspace path to a workspace-relative path
         * using plain `absolutePath` prefix matching (never canonical paths:
         * tab ids are absolute-path based, and canonicalization would rewrite
         * `/data/user/0/…` to `/data/data/…` and break id equality).
         * Returns `""` for the workspace root itself, null outside the root.
         */
        fun relativize(absolutePath: String, workspaceRootAbs: String): String? {
            val root = workspaceRootAbs.trimEnd('/')
            if (absolutePath == root) return ""
            val prefix = "$root/"
            return if (absolutePath.startsWith(prefix)) {
                absolutePath.substring(prefix.length)
            } else {
                null
            }
        }

        /**
         * Converts a workspace-relative path back to absolute form. Returns null
         * for absolute inputs or entries containing `..` segments; `""`/`.`-only
         * entries resolve to the workspace root.
         */
        fun absolutize(relativePath: String, workspaceRootAbs: String): String? {
            if (relativePath.isEmpty()) return workspaceRootAbs
            if (relativePath.startsWith("/")) return null
            val segments = relativePath.split('/')
            if (segments.any { it == ".." }) return null
            val cleaned = segments.filter { it.isNotEmpty() && it != "." }
            if (cleaned.isEmpty()) return workspaceRootAbs
            return File(workspaceRootAbs, cleaned.joinToString("/")).absolutePath
        }

        /**
         * Pure restore filter for persisted panes: absolutizes tab paths, drops
         * entries that are invalid or fail [fileExists], dedupes preserving
         * order, caps at [MAX_PANES], and repairs the active tab (stored active
         * when it survives, else first surviving tab, else `""`).
         * Panes left with no tabs are dropped entirely.
         */
        fun restorePanes(
            panes: List<PaneSnapshot>,
            workspaceRootAbs: String,
            fileExists: (absolutePath: String) -> Boolean
        ): List<RestoredPane> {
            return panes.take(MAX_PANES).mapNotNull { pane ->
                val tabs = pane.tabs
                    .mapNotNull { rel -> absolutize(rel, workspaceRootAbs) }
                    .filter { fileExists(it) }
                    .distinct()
                if (tabs.isEmpty()) return@mapNotNull null
                val storedActive = absolutize(pane.activeTabId, workspaceRootAbs)
                val active = if (storedActive != null && storedActive in tabs) storedActive else tabs.first()
                RestoredPane(tabs = tabs, activeTabId = active)
            }
        }
    }
}
