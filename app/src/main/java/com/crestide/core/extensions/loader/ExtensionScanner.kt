package com.crestide.core.extensions.loader

import com.crestide.core.extensions.model.ExtensionManifest
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.extensions.model.InstalledExtension
import java.io.File

/**
 * Scans extension directories on disk and parses each extension's manifest
 * without executing any extension code.
 */
class ExtensionScanner(
    private val extensionsRootDir: File
) {
    fun scanAll(disabledIds: Set<String> = emptySet()): List<InstalledExtension> {
        if (!extensionsRootDir.exists() || !extensionsRootDir.isDirectory) {
            return emptyList()
        }

        val candidates = extensionsRootDir.listFiles { file -> file.isDirectory }
            ?.sortedBy { it.name }
            ?: return emptyList()

        val seenIds = hashSetOf<String>()
        return candidates.mapNotNull { dir ->
            val ext = scanDirectory(dir, disabledIds) ?: return@mapNotNull null
            if (!seenIds.add(ext.id)) {
                return@mapNotNull null
            }
            ext
        }
    }

    private fun scanDirectory(dir: File, disabledIds: Set<String>): InstalledExtension? {
        val manifestFile = File(dir, ExtensionManifest.MANIFEST_FILE_NAME)
        if (!manifestFile.exists() || !manifestFile.isFile) return null

        val rawJson = runCatching { manifestFile.readText() }.getOrElse { err ->
            return errorExtension(dir, err.message ?: "Failed to read manifest")
        }

        return ExtensionManifestParser.parse(rawJson).fold(
            onSuccess = { manifest ->
                val state = if (manifest.id in disabledIds) {
                    ExtensionState.DISABLED
                } else {
                    ExtensionState.INSTALLED
                }
                InstalledExtension(manifest = manifest, rootDir = dir, state = state)
            },
            onFailure = { err ->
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
}
