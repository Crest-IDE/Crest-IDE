package com.crestide.core.extensions.loader

import com.crestide.core.extensions.model.ExtensionManifest
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.core.logger.AppLogger
import java.io.File
import java.util.Locale

/**
 * Scans extension directories on disk and parses each extension's manifest
 * without executing any extension code.
 */
class ExtensionScanner(
    private val extensionsRootDir: File
) {
    fun scanAll(disabledIds: Set<String> = emptySet()): List<InstalledExtension> {
        if (!extensionsRootDir.exists() || !extensionsRootDir.isDirectory) {
            AppLogger.d(TAG, "Extensions root does not exist yet: ${extensionsRootDir.absolutePath}")
            return emptyList()
        }

        val candidates = extensionsRootDir.listFiles { file ->
            file.isDirectory && !file.name.startsWith(".")
        }?.sortedBy { it.name } ?: return emptyList()

        AppLogger.d(TAG, "Scanning ${candidates.size} folder(s) in ${extensionsRootDir.absolutePath}")

        val seenIds = hashSetOf<String>()
        val results = candidates.mapNotNull { dir ->
            val ext = scanDirectory(dir, disabledIds) ?: return@mapNotNull null
            if (!seenIds.add(ext.id.lowercase(Locale.ROOT))) {
                AppLogger.w(TAG, "Duplicate extension id '${ext.id}' in '${dir.name}', skipping")
                return@mapNotNull null
            }
            ext
        }
        AppLogger.i(TAG, "Scan complete: ${results.size} extension(s) found (${results.count { it.state == ExtensionState.ERROR }} error)")
        return results
    }

    private fun scanDirectory(dir: File, disabledIds: Set<String>): InstalledExtension? {
        val manifestFile = File(dir, ExtensionManifest.MANIFEST_FILE_NAME)
        if (!manifestFile.exists() || !manifestFile.isFile) {
            AppLogger.d(TAG, "Skipping '${dir.name}': missing ${ExtensionManifest.MANIFEST_FILE_NAME}")
            return null
        }

        val rawJson = runCatching { manifestFile.readText() }.getOrElse { err ->
            AppLogger.e(TAG, "Failed reading manifest in '${dir.name}': ${err.message}")
            return errorExtension(dir, err.message ?: "Failed to read manifest")
        }

        return ExtensionManifestParser.parse(rawJson).fold(
            onSuccess = { manifest ->
                val state = if (manifest.id in disabledIds) {
                    ExtensionState.DISABLED
                } else {
                    ExtensionState.INSTALLED
                }
                AppLogger.d(TAG, "Loaded manifest '${manifest.id}' v${manifest.version} state=$state")
                InstalledExtension(manifest = manifest, rootDir = dir, state = state)
            },
            onFailure = { err ->
                AppLogger.e(TAG, "Invalid manifest in '${dir.name}': ${err.message}")
                errorExtension(dir, err.message ?: "Invalid manifest")
            }
        )
    }

    private fun errorExtension(dir: File, message: String): InstalledExtension {
        val fallbackManifest = ExtensionManifest(
            id = "invalid.${dir.name}",
            name = dir.name,
            version = "0.0.0"
        )
        return InstalledExtension(
            manifest = fallbackManifest,
            rootDir = dir,
            state = ExtensionState.ERROR,
            errorMessage = message
        )
    }

    private companion object {
        const val TAG = "ExtScanner"
    }
}
