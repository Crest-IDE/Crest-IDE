package com.crestide.core.extensions.marketplace

import com.crestide.core.extensions.loader.ExtensionManifestParser
import com.crestide.core.extensions.model.ExtensionManifest
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Pre-install consistency checks on a downloaded package file.
 *
 * This is defense-in-depth early failure (size/SHA-256 + a bounded manifest
 * peek compared against registry metadata). The authoritative digest gate is
 * the installer's in-stream verification over the exact bytes it consumes
 * immediately afterwards; a mismatch at either layer rejects the package and
 * the temporary file is deleted by the caller.
 */
class ExtensionIntegrityVerifier {

    /** Verifies exact size and SHA-256 of [file]. Throws on any mismatch. */
    fun verify(file: File, expectedSha256: String, expectedSizeBytes: Long) {
        val actualSize = file.length()
        if (actualSize != expectedSizeBytes) {
            throw IOException(
                "Package size mismatch: expected $expectedSizeBytes bytes, got $actualSize"
            )
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(expectedSha256.lowercase(Locale.ROOT))) {
            throw SecurityException(
                "SHA-256 mismatch: expected ${expectedSha256.lowercase(Locale.ROOT)}, got $actual"
            )
        }
    }

    /**
     * Reads `extension.json` (flat or `extension/`-nested) from [file] with a
     * hard 1 MiB cap on manifest bytes and parses it with the existing
     * manifest parser. Throws when missing, ambiguous, oversized, or invalid.
     * Nothing is extracted to disk.
     */
    fun peekManifest(file: File): ExtensionManifest {
        var flat: ByteArray? = null
        var nested: ByteArray? = null
        file.inputStream().buffered().use { raw ->
            ZipInputStream(raw).use { zip ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val isFlat = entry.name == "extension.json"
                    val isNested = entry.name == "extension/extension.json"
                    if (isFlat || isNested) {
                        val bytes = readBounded(zip, buffer)
                        if (isFlat) flat = bytes else nested = bytes
                    }
                    zip.closeEntry()
                }
            }
        }
        if (flat != null && nested != null) {
            throw IOException("Package contains both flat and nested extension.json (ambiguous)")
        }
        val manifestBytes = flat ?: nested
            ?: throw IOException("Package is missing extension.json")
        return ExtensionManifestParser.parse(manifestBytes.toString(Charsets.UTF_8)).getOrThrow()
    }

    private fun readBounded(zip: ZipInputStream, buffer: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_MANIFEST_BYTES) {
                throw IOException("Manifest exceeds $MAX_MANIFEST_BYTES bytes")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        const val MAX_MANIFEST_BYTES = 1024L * 1024
    }
}
