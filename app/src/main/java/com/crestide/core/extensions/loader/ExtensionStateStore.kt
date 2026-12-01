package com.crestide.core.extensions.loader

import com.crestide.core.logger.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persists extension enable/disable state across app restarts and reloads
 * (modeled after Zed's `ExtensionIndex` / VS Code `globalState`).
 */
class ExtensionStateStore(
    extensionsRootDir: File
) {
    private val stateFile = File(extensionsRootDir, STATE_FILE_NAME)

    @Synchronized
    fun loadDisabledIds(): Set<String> {
        if (!stateFile.exists() || !stateFile.isFile) {
            AppLogger.d(TAG, "No persisted state file at ${stateFile.absolutePath}; all extensions enabled by default")
            return emptySet()
        }
        return runCatching {
            val root = JSONObject(stateFile.readText())
            val array = root.optJSONArray(KEY_DISABLED_IDS) ?: JSONArray()
            buildSet {
                for (i in 0 until array.length()) {
                    val id = array.optString(i).trim()
                    if (id.isNotEmpty()) add(id)
                }
            }.also { ids ->
                AppLogger.i(TAG, "Loaded ${ids.size} disabled extension(s): $ids")
            }
        }.getOrElse { err ->
            AppLogger.w(TAG, "Failed to read ${stateFile.name}, resetting disabled state: ${err.message}")
            emptySet()
        }
    }

    @Synchronized
    fun saveDisabledIds(disabledIds: Set<String>) {
        runCatching {
            stateFile.parentFile?.mkdirs()
            val payload = JSONObject().apply {
                put(KEY_SCHEMA_VERSION, 1)
                put(KEY_DISABLED_IDS, JSONArray(disabledIds.sorted()))
            }.toString(2)

            val tmpFile = File(stateFile.parentFile, "$STATE_FILE_NAME.tmp")
            tmpFile.writeText(payload)
            if (!tmpFile.renameTo(stateFile)) {
                stateFile.writeText(payload)
                tmpFile.delete()
            }
            AppLogger.d(TAG, "Saved disabledIds=$disabledIds to ${stateFile.name}")
        }.onFailure { err ->
            AppLogger.e(TAG, "Failed to persist ${stateFile.name}: ${err.message}")
        }
    }

    @Synchronized
    fun setDisabled(extensionId: String, disabled: Boolean): Set<String> {
        val updated = loadDisabledIds().toMutableSet()
        if (disabled) updated.add(extensionId) else updated.remove(extensionId)
        saveDisabledIds(updated)
        return updated
    }

    private companion object {
        const val TAG = "ExtensionState"
        const val STATE_FILE_NAME = ".extension-state.json"
        const val KEY_SCHEMA_VERSION = "schemaVersion"
        const val KEY_DISABLED_IDS = "disabledIds"
    }
}
