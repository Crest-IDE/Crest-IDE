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
 */
object CpmExtensionInstaller {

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
            var entryCount = 0

            ZipInputStream(BufferedInputStream(inputStream)).use { zip ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val rawName = entry.name.trimStart('/')
                    if (rawName.isEmpty()) {
                        zip.closeEntry()
                        continue
                    }

                    val targetFile = File(stagingDir, rawName)
                    val targetCanonical = targetFile.canonicalPath
                    if (targetCanonical != stagingCanonical &&
                        !targetCanonical.startsWith(stagingCanonical + File.separator)
                    ) {
                        throw SecurityException("Blocked unsafe zip entry path: ${entry.name}")
                    }

                    entryCount++
                    if (entry.isDirectory) {
                        targetFile.mkdirs()
                    } else {
                        targetFile.parentFile?.mkdirs()
                        targetFile.outputStream().use { out ->
                            while (true) {
                                val read = zip.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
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

            val (packageRoot, manifestFile) = when {
                nestedManifest.isFile -> nestedRoot to nestedManifest
                flatManifest.isFile -> stagingDir to flatManifest
                else -> error("Missing ${ExtensionManifest.MANIFEST_FILE_NAME} in .cpm package")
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

            if (destDir.exists() && !destDir.deleteRecursively()) {
                error("Failed to replace existing extension directory: ${destDir.absolutePath}")
            }

            if (!packageRoot.renameTo(destDir)) {
                if (!packageRoot.copyRecursively(destDir, overwrite = true)) {
                    error("Failed to install extension into ${destDir.absolutePath}")
                }
            }

            manifest
        } finally {
            stagingDir.deleteRecursively()
        }
    }
}
