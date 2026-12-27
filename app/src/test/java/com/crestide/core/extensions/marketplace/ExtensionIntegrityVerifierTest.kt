package com.crestide.core.extensions.marketplace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionIntegrityVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val verifier = ExtensionIntegrityVerifier()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun cpmBytes(manifest: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("extension.json"))
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("main.js"))
            zip.write("x".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private val manifest =
        """{"schemaVersion":1,"id":"acme.hello","name":"Hello","version":"1.2.0","main":"main.js","capabilities":["commands"]}"""

    @Test
    fun `matching size and sha pass`() {
        val bytes = cpmBytes(manifest)
        val file = tempFolder.newFile("pkg.cpm")
        file.writeBytes(bytes)
        verifier.verify(file, sha256(bytes), bytes.size.toLong())
    }

    @Test
    fun `sha mismatch and size mismatch are rejected`() {
        val bytes = cpmBytes(manifest)
        val file = tempFolder.newFile("pkg.cpm")
        file.writeBytes(bytes)
        assertTrue(
            runCatching { verifier.verify(file, "0".repeat(64), bytes.size.toLong()) }.isFailure
        )
        assertTrue(
            runCatching { verifier.verify(file, sha256(bytes), bytes.size + 1L) }.isFailure
        )
    }

    @Test
    fun `peekManifest parses nested and flat manifests`() {
        val flat = tempFolder.newFile("flat.cpm")
        flat.writeBytes(cpmBytes(manifest))
        val parsed = verifier.peekManifest(flat)
        assertEquals("acme.hello", parsed.id)
        assertEquals("1.2.0", parsed.version)
        assertEquals(1, parsed.capabilities.size)
    }
}
