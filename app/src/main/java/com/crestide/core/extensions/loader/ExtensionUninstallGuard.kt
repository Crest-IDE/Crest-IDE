package com.crestide.core.extensions.loader

import java.io.File

/**
 * Resolves the on-disk directory an uninstall may delete.
 *
 * Defense in depth against ever deleting outside the extensions root:
 * the id must be a single path segment, and the canonical target must be
 * a direct child of the canonical root and exactly the directory the
 * scanner loaded the extension from. Returns null for anything else.
 */
internal object ExtensionUninstallGuard {

    fun targetDir(
        extensionsRoot: File,
        extensionId: String,
        installedRootDir: File
    ): File? {
        if (extensionId.isBlank() ||
            extensionId == "." ||
            extensionId == ".." ||
            extensionId.contains('/') ||
            extensionId.contains('\\')
        ) {
            return null
        }
        val root = extensionsRoot.canonicalFile
        val candidate = File(root, extensionId).canonicalFile
        if (candidate.parentFile != root) return null
        if (candidate != installedRootDir.canonicalFile) return null
        return candidate
    }
}
