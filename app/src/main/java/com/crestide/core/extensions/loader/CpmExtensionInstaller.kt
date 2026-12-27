package com.crestide.core.extensions.loader

import com.crestide.core.extensions.model.ExtensionManifest
import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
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

    /**
     * Installer with injectable [Limits] and promotion operations (used by
     * tests with small bounds / simulated promotion failures). Defaults are
     * the real filesystem operations; the public entry point below is unchanged.
     */
    class Installer(
        private val limits: Limits = Limits(),
        private val renameFile: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
        private val copyTree: (File, File) -> Boolean = { src, dst ->
            src.copyRecursively(dst, overwrite = true)
        },
        private val deleteTree: (File) -> Boolean = { it.deleteRecursively() }
    ) {

        /**
         * Single-flight entry point: concurrent install requests (even via
         * different [Installer] instances, and via the object delegate below)
         * are fully serialized — collision check, backup, promotion,
         * restoration and cleanup cannot interleave. The lock is reentrant
         * (Java monitor) and held only for the duration of one install;
         * scanning/reads elsewhere are unaffected.
         */
        fun installFromStream(
            inputStream: InputStream,
            extensionsRootDir: File,
            expectedSha256: String? = null,
            expectedSizeBytes: Long? = null
        ): Result<ExtensionManifest> = synchronized(INSTALL_LOCK) {
            installFromStreamLocked(inputStream, extensionsRootDir, expectedSha256, expectedSizeBytes)
        }

        private fun installFromStreamLocked(
            inputStream: InputStream,
            extensionsRootDir: File,
            expectedSha256: String?,
            expectedSizeBytes: Long?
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

                // Optional integrity gate (registry installs): digest/size are
                // computed over the exact bytes this installer consumes from
                // the source stream (no separate pre-verification TOCTOU).
                // Local-picker installs pass nulls and skip this entirely.
                val packageDigest = if (expectedSha256 != null || expectedSizeBytes != null) {
                    MessageDigest.getInstance("SHA-256")
                } else {
                    null
                }
                val countingSource = if (packageDigest != null || expectedSizeBytes != null) {
                    CountingDigestInputStream(
                        inputStream,
                        packageDigest,
                        expectedSizeBytes ?: MAX_PACKAGE_BYTES
                    )
                } else {
                    null
                }
                val bufferedSource = BufferedInputStream(countingSource ?: inputStream)

                ZipInputStream(bufferedSource).use { zip ->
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
                    // Drain any remaining source bytes (central directory,
                    // EOCD, trailing data) through the counting stream so the
                    // digest/size cover the exact package bytes, not just the
                    // entries the sequential reader happened to consume.
                    if (countingSource != null) {
                        val drainBuffer = ByteArray(8192)
                        while (bufferedSource.read(drainBuffer) >= 0) {
                            // discarded; counted + digested by countingSource
                        }
                    }
                }

                if (countingSource != null) {
                    val actualSize = countingSource.count
                    if (expectedSizeBytes != null && actualSize != expectedSizeBytes) {
                        throw SecurityException(
                            "Package size mismatch: expected $expectedSizeBytes bytes, got $actualSize"
                        )
                    }
                    if (expectedSha256 != null) {
                        val actualSha = packageDigest!!.digest()
                            .joinToString("") { "%02x".format(it) }
                        if (!actualSha.equals(expectedSha256.lowercase(Locale.ROOT))) {
                            throw SecurityException("Package SHA-256 mismatch")
                        }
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

                rejectCaseVariantCollision(rootCanonical, extId, destDir)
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

        /**
         * Reject installs whose ID collides case-insensitively with a DIFFERENT
         * existing extension directory. The scanner deduplicates IDs
         * case-insensitively (keeping the first by name), so installing a
         * case-variant would silently create a shadowed second directory
         * while reporting success. Exact-name matches are the normal upgrade
         * path and are allowed. The existing installation is untouched.
         */
        private fun rejectCaseVariantCollision(rootCanonical: File, extId: String, destDir: File) {
            val wanted = extId.lowercase(Locale.ROOT)
            val destCanonical = destDir.canonicalPath
            rootCanonical.listFiles()?.forEach { existing ->
                if (!existing.isDirectory || existing.name.startsWith(".")) return@forEach
                if (existing.canonicalPath == destCanonical) return@forEach
                val existingId = existingManifestId(existing) ?: existing.name
                if (existingId.lowercase(Locale.ROOT) == wanted) {
                    throw SecurityException(
                        "Extension ID '$extId' collides case-insensitively with existing " +
                            "extension '${existing.name}'"
                    )
                }
            }
        }

        private fun existingManifestId(dir: File): String? {
            val manifestFile = File(dir, ExtensionManifest.MANIFEST_FILE_NAME)
            if (!manifestFile.isFile) return null
            return runCatching {
                ExtensionManifestParser.parse(manifestFile.readText()).getOrThrow().id
            }.getOrNull()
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
                var promoted = false
                try {
                    promoted = renameFile(packageRoot, destDir) ||
                        copyTree(packageRoot, destDir)
                } catch (err: Throwable) {
                    if (!cleanupPartialDestination(destDir)) {
                        val partialDir = isolatePartialDestination(destDir)
                        throw IllegalStateException(
                            "Failed to install extension into ${destDir.absolutePath} and the " +
                                "partial destination could not be removed" +
                                partialLocationSuffix(partialDir, destDir),
                            err
                        )
                    }
                    throw err
                }
                if (!promoted) {
                    if (!cleanupPartialDestination(destDir)) {
                        val partialDir = isolatePartialDestination(destDir)
                        error(
                            "Failed to install extension into ${destDir.absolutePath} and the " +
                                "partial destination could not be removed" +
                                partialLocationSuffix(partialDir, destDir)
                        )
                    }
                    error("Failed to install extension into ${destDir.absolutePath}")
                }
                return
            }

            val backupDir = File(rootCanonical, ".backup-${UUID.randomUUID()}")
            if (!renameFile(destDir, backupDir)) {
                // Old installation is left untouched.
                error("Failed to move existing extension aside for replacement")
            }
            var promoted = false
            var promotionError: Throwable? = null
            try {
                promoted = renameFile(packageRoot, destDir) ||
                    copyTree(packageRoot, destDir)
            } catch (err: Throwable) {
                promotionError = err
            }
            if (!promoted) {
                val outcome = restoreBackup(backupDir, destDir)
                if (outcome.restored) {
                    if (promotionError != null) throw promotionError
                    error(
                        "Failed to install extension into ${destDir.absolutePath} " +
                            "(previous version restored)${partialLocationSuffix(outcome.partialDir, destDir)}"
                    )
                } else {
                    val message = "Failed to install extension into ${destDir.absolutePath}; " +
                        "previous version could NOT be restored and is preserved at " +
                        "${backupDir.absolutePath} (promotion failure: " +
                        "${promotionError?.message ?: "promotion returned failure"})" +
                        partialLocationSuffix(outcome.partialDir, destDir)
                    if (promotionError != null) {
                        throw IllegalStateException(message, promotionError)
                    }
                    error(message)
                }
            }
            if (backupDir.exists() && (!deleteTree(backupDir) || backupDir.exists())) {
                // Promotion itself succeeded, but the fallback copy left the
                // backup undeleted: do not report a half-clean result as
                // success — roll back to the previous version instead.
                val outcome = restoreBackup(backupDir, destDir)
                if (outcome.restored) {
                    error(
                        "Installed replacement but failed to clean up the previous-version " +
                            "backup; previous version restored" +
                            partialLocationSuffix(outcome.partialDir, destDir)
                    )
                } else {
                    error(
                        "Installed replacement but failed to clean up the previous-version " +
                            "backup, and the previous version could NOT be restored; " +
                            "backup preserved at ${backupDir.absolutePath}" +
                            partialLocationSuffix(outcome.partialDir, destDir)
                    )
                }
            }
        }

        /**
         * Outcome of a backup restoration. [partialDir] is the hidden isolation
         * location of an incomplete replacement when one was moved aside;
         * [partialAtDest] is true when an incomplete destination could neither
         * be deleted nor isolated and remains at the normal destination.
         */
        private data class RestoreOutcome(
            val restored: Boolean,
            val partialDir: File? = null,
            val partialAtDest: Boolean = false
        )

        /** Delete a partial destination; true only if it is verifiably gone. */
        private fun cleanupPartialDestination(destDir: File): Boolean {
            if (!destDir.exists()) return true
            deleteTree(destDir)
            return !destDir.exists()
        }

        /**
         * Move a partial destination aside to a unique hidden ".partial-*"
         * directory (ignored by the scanner) in the same parent. Returns the
         * isolation directory only if the rename verifiably succeeded and the
         * destination name is now free; null otherwise (partial remains).
         */
        private fun isolatePartialDestination(destDir: File): File? {
            val parent = destDir.parentFile ?: return null
            val partialDir = File(parent, ".partial-${UUID.randomUUID()}")
            return if (renameFile(destDir, partialDir) && !destDir.exists()) {
                partialDir
            } else {
                null
            }
        }

        private fun partialLocationSuffix(partialDir: File?, destDir: File): String = when {
            partialDir != null ->
                "; incomplete replacement preserved at ${partialDir.absolutePath}"
            destDir.exists() ->
                "; incomplete replacement remains at ${destDir.absolutePath} (isolation failed)"
            else -> ""
        }

        /**
         * Restore the backup into [destDir]. Restored is reported ONLY when
         * the partial destination was verifiably removed (or isolated) AND
         * the backup rename succeeded. If partial deletion fails, the partial
         * destination is first isolated to a hidden ".partial-*" directory so
         * no incomplete package remains at the normal destination; the backup
         * is left untouched until isolation succeeds. On failure the backup
         * stays in place (hidden ".backup-*", ignored by the scanner).
         */
        private fun restoreBackup(backupDir: File, destDir: File): RestoreOutcome {
            var partialDir: File? = null
            if (destDir.exists() && !cleanupPartialDestination(destDir)) {
                partialDir = isolatePartialDestination(destDir)
                if (partialDir == null) {
                    return RestoreOutcome(restored = false, partialAtDest = true)
                }
            }
            val restored = renameFile(backupDir, destDir)
            return RestoreOutcome(restored = restored, partialDir = partialDir)
        }

        /** Counts consumed bytes and (optionally) digests them; fails fast past [maxBytes]. */
        private class CountingDigestInputStream(
            input: InputStream,
            private val digest: MessageDigest?,
            private val maxBytes: Long
        ) : FilterInputStream(input) {
            var count: Long = 0
                private set

            override fun read(): Int {
                val value = super.read()
                if (value >= 0) onBytes(1)
                return value
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val read = super.read(buffer, offset, length)
                if (read > 0) onBytes(read, buffer, offset)
                return read
            }

            private fun onBytes(bytes: Int, buffer: ByteArray? = null, offset: Int = 0) {
                count += bytes
                if (count > maxBytes) {
                    throw IOException("Package exceeds expected size of $maxBytes bytes")
                }
                if (digest != null) {
                    if (buffer != null) {
                        digest.update(buffer, offset, bytes)
                    } else {
                        digest.update(bytes.toByte())
                    }
                }
            }
        }

        private companion object {
            val WINDOWS_DRIVE_PREFIX = Regex("^[a-zA-Z]:")
            val INSTALL_LOCK = Any()
            const val MAX_PACKAGE_BYTES = 100L * 1024 * 1024
        }
    }

    fun installFromStream(
        inputStream: InputStream,
        extensionsRootDir: File,
        expectedSha256: String? = null,
        expectedSizeBytes: Long? = null
    ): Result<ExtensionManifest> = Installer()
        .installFromStream(inputStream, extensionsRootDir, expectedSha256, expectedSizeBytes)
}
