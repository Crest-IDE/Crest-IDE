package com.crestide.core.extensions.loader

import com.crestide.core.extensions.model.ExtensionManifest
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Extracts and validates `.cpm` (and `.zip`) extension packages into [extensionsRootDir].
 *
 * Supports both VSIX-style (`extension/extension.json`) and flat (`extension.json`) archive layouts.
 *
 * Extraction is strictly sequential ([ZipInputStream]) with hard resource bounds
 * enforced on ACTUAL bytes written (never trusting ZIP metadata alone), strict
 * entry-name validation (no absolute/backslash/dot/traversal components, no
 * duplicate or normalization-colliding destinations), and a backup-swap
 * promotion that preserves the previously installed version until the new one
 * is fully in place. This mirrors the registry validator's accepted-archive
 * policy so both sides interpret a package the same way.
 */
object CpmExtensionInstaller {

    /** Resource bounds for extraction. Production defaults mirror the registry validator. */
    data class Limits(
        val maxEntries: Int = 10_000,
        val maxEntryBytes: Long = 100L * 1024 * 1024,
        val maxTotalBytes: Long = 500L * 1024 * 1024,
        val maxManifestBytes: Long = 1024L * 1024
    ) {
        init {
            require(maxEntries > 0 && maxEntryBytes > 0 && maxTotalBytes > 0 && maxManifestBytes > 0) {
                "Extraction limits must be positive"
            }
        }
    }

    /** Installer with injectable [Limits] (used by tests with small bounds). */
    class Installer(private val limits: Limits = Limits()) {

        fun installFromStream(
            inputStream: InputStream,
            extensionsRootDir: File
        ): Result<ExtensionManifest> = runCatching {
            if (!extensionsRootDir.exists() && !extensionsRootDir.mkdirs()) {
                error("Failed to create extensions directory: ${extensionsRootDir.absolutePath}")
            }

            val rootCanonical = extensionsRootDir.canonicalFile
            val stagingDir = File(rootCanonical, ".staging-${UUID.randomUUID()}")
            if (!stagingDir.mkdirs()) {
                error("Failed to create staging directory: ${stagingDir.absolutePath}")
            }

            try {
                val stagingCanonical = stagingDir.canonicalPath
                val seenTargets = HashSet<String>()
                var entryCount = 0
                var totalBytes = 0L

                ZipInputStream(BufferedInputStream(inputStream)).use { zip ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entryCount++
                        if (entryCount > limits.maxEntries) {
                            throw SecurityException(
                                "Archive contains more than ${limits.maxEntries} entries"
                            )
                        }
                        validateEntryName(entry.name)

                        val targetFile = File(stagingDir, entry.name)
                        val targetCanonical = targetFile.canonicalPath
                        if (targetCanonical != stagingCanonical &&
                            !targetCanonical.startsWith(stagingCanonical + File.separator)
                        ) {
                            throw SecurityException("Blocked unsafe zip entry path: ${entry.name}")
                        }
                        if (!seenTargets.add(targetCanonical)) {
                            throw SecurityException(
                                "Duplicate or colliding zip entry path: ${entry.name}"
                            )
                        }

                        if (entry.isDirectory) {
                            targetFile.mkdirs()
                        } else {
                            // Early reject on declared size when known; the
                            // streaming accounting below is authoritative.
                            if (entry.size >= 0 && entry.size > limits.maxEntryBytes) {
                                throw SecurityException(
                                    "Zip entry ${entry.name} exceeds the per-entry size limit"
                                )
                            }
                            targetFile.parentFile?.mkdirs()
                            var entryBytes = 0L
                            targetFile.outputStream().use { out ->
                                while (true) {
                                    val read = zip.read(buffer)
                                    if (read <= 0) break
                                    // Overflow-safe: totals stay bounded by the
                                    // limits because every chunk is checked
                                    // BEFORE it is written or added.
                                    if (read.toLong() > limits.maxEntryBytes - entryBytes) {
                                        throw SecurityException(
                                            "Zip entry ${entry.name} exceeds the per-entry size limit"
                                        )
                                    }
                                    if (read.toLong() > limits.maxTotalBytes - totalBytes) {
                                        throw SecurityException(
                                            "Archive exceeds the total extracted size limit"
                                        )
                                    }
                                    out.write(buffer, 0, read)
                                    entryBytes += read
                                    totalBytes += read
                                }
                            }
                        }
                        zip.closeEntry()
                    }
                }

                if (entryCount == 0) {
                    error("Archive is empty or not a valid .cpm/.zip package")
                }

                val nestedRoot = File(stagingDir, "extension")
                val nestedManifest = File(nestedRoot, ExtensionManifest.MANIFEST_FILE_NAME)
                val flatManifest = File(stagingDir, ExtensionManifest.MANIFEST_FILE_NAME)
                val hasNested = nestedManifest.isFile
                val hasFlat = flatManifest.isFile
                if (hasNested && hasFlat) {
                    error("Archive contains both flat and nested ${ExtensionManifest.MANIFEST_FILE_NAME} (ambiguous layout)")
                }

                val (packageRoot, manifestFile) = when {
                    hasNested -> nestedRoot to nestedManifest
                    hasFlat -> stagingDir to flatManifest
                    else -> error("Missing ${ExtensionManifest.MANIFEST_FILE_NAME} in .cpm package")
                }

                if (manifestFile.length() > limits.maxManifestBytes) {
                    error("Manifest exceeds the ${limits.maxManifestBytes}-byte size limit")
                }
                val manifest = ExtensionManifestParser.parse(manifestFile.readText()).getOrThrow()
                val extId = manifest.id.trim()
                if (extId.isEmpty() || extId.contains('/') || extId.contains('\\') || extId.contains("..")) {
                    error("Invalid extension id '${manifest.id}' in manifest")
                }

                val destDir = File(rootCanonical, extId)
                val destCanonical = destDir.canonicalPath
                if (!destCanonical.startsWith(rootCanonical.canonicalPath + File.separator)) {
                    throw SecurityException("Unsafe destination directory for extension '$extId'")
                }

                validateDeclaredPaths(packageRoot, manifest)
                promote(packageRoot, destDir, rootCanonical)

                manifest
            } finally {
                stagingDir.deleteRecursively()
            }
        }

        /**
         * Reject ambiguous or unsafe entry names outright (no silent stripping):
         * empty names, NUL bytes, backslashes, absolute/drive paths, and any
         * empty, "." or ".." path component (including "//" runs and "./").
         */
        private fun validateEntryName(rawName: String) {
            if (rawName.isEmpty()) {
                throw SecurityException("Empty zip entry name")
            }
            if (rawName.contains('\u0000')) {
                throw SecurityException("Unsafe zip entry path (NUL byte): $rawName")
            }
            if (rawName.contains('\\')) {
                throw SecurityException("Unsafe zip entry path (backslash): $rawName")
            }
            if (rawName.startsWith("/") || WINDOWS_DRIVE_PREFIX.containsMatchIn(rawName)) {
                throw SecurityException("Unsafe zip entry path (absolute): $rawName")
            }
            val pathPart = if (rawName.endsWith("/")) rawName.dropLast(1) else rawName
            if (pathPart.isEmpty() || pathPart.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
                throw SecurityException("Unsafe zip entry path: $rawName")
            }
        }

        private fun resolveInsidePackageRoot(root: File, relativePath: String, fieldName: String): File {
            val rootCanonical = root.canonicalPath
            val target = File(root, relativePath)
            val canonical = target.canonicalPath
            if (canonical != rootCanonical && !canonical.startsWith(rootCanonical + File.separator)) {
                throw SecurityException("Declared $fieldName escapes the package root: $relativePath")
            }
            return target
        }

        private fun validateDeclaredPaths(packageRoot: File, manifest: ExtensionManifest) {
            manifest.main?.let { rel ->
                val file = resolveInsidePackageRoot(packageRoot, rel, "main")
                if (!file.isFile) {
                    error("Declared main entry point does not exist inside package: $rel")
                }
            }
            manifest.icon?.let { rel ->
                val file = resolveInsidePackageRoot(packageRoot, rel, "icon")
                if (!file.isFile) {
                    error("Declared icon does not exist inside package: $rel")
                }
            }
            // Contribution paths: containment (escape) check; existence is not
            // required (declared-but-optional resources stay compatible).
            manifest.contributes.themes.forEach { theme ->
                resolveInsidePackageRoot(packageRoot, theme.path, "theme.path")
            }
            manifest.contributes.languages.forEach { language ->
                language.grammarPath?.let { resolveInsidePackageRoot(packageRoot, it, "grammar") }
                language.highlightsQueryPath?.let { resolveInsidePackageRoot(packageRoot, it, "highlights") }
                language.configurationPath?.let { resolveInsidePackageRoot(packageRoot, it, "configuration") }
            }
        }

        /**
         * Atomically-ish replace the installed extension: move the old install
         * aside to a hidden backup directory, promote the new package, and on
         * any promotion failure remove the partial new install and restore the
         * backup. The backup is deleted only after successful promotion.
         */
        private fun promote(packageRoot: File, destDir: File, rootCanonical: File) {
            if (!destDir.exists()) {
                if (!packageRoot.renameTo(destDir) &&
                    !packageRoot.copyRecursively(destDir, overwrite = true)
                ) {
                    destDir.deleteRecursively()
                    error("Failed to install extension into ${destDir.absolutePath}")
                }
                return
            }

            val backupDir = File(rootCanonical, ".backup-${UUID.randomUUID()}")
            if (!destDir.renameTo(backupDir)) {
                // Old installation is left untouched.
                error("Failed to move existing extension aside for replacement")
            }
            var promoted = false
            try {
                promoted = packageRoot.renameTo(destDir) ||
                    packageRoot.copyRecursively(destDir, overwrite = true)
            } catch (err: Throwable) {
                restoreBackup(backupDir, destDir)
                throw err
            }
            if (!promoted) {
                restoreBackup(backupDir, destDir)
                error("Failed to install extension into ${destDir.absolutePath} (previous version restored)")
            }
            backupDir.deleteRecursively()
        }

        private fun restoreBackup(backupDir: File, destDir: File) {
            if (destDir.exists()) {
                destDir.deleteRecursively()
            }
            if (!backupDir.renameTo(destDir)) {
                // Last resort: leave the backup in place (hidden ".backup-*"
                // directory, ignored by the scanner) rather than lose it.
            }
        }

        private companion object {
            val WINDOWS_DRIVE_PREFIX = Regex("^[a-zA-Z]:")
        }
    }

    fun installFromStream(
        inputStream: InputStream,
        extensionsRootDir: File
    ): Result<ExtensionManifest> = Installer().installFromStream(inputStream, extensionsRootDir)
}
