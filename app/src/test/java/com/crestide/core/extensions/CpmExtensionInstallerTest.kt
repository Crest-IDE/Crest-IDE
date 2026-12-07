package com.crestide.core.extensions

import com.crestide.core.extensions.loader.CpmExtensionInstaller
import com.crestide.core.extensions.loader.ExtensionScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CpmExtensionInstallerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildZip(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `installs vsix-style cpm archive with nested extension directory and bundled server`() {
        val extDir = tempFolder.newFolder("extensions")
        val cpmBytes = buildZip(
            mapOf(
                "cpm.manifest.json" to """{"formatVersion":1,"id":"crest.python-pyright"}""",
                "extension/extension.json" to """
                    {
                      "schemaVersion": 1,
                      "id": "crest.python-pyright",
                      "name": "Python (Pyright LSP)",
                      "version": "1.1.414",
                      "main": "main.js",
                      "activationEvents": ["onLanguage:python"],
                      "capabilities": ["terminal:exec", "editor:read"]
                    }
                """.trimIndent(),
                "extension/main.js" to "exports.activate = function(ctx) {};",
                "extension/server/server.js" to "// pyright server"
            )
        )

        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(cpmBytes), extDir)
        assertTrue(result.isSuccess)
        val manifest = result.getOrThrow()
        assertEquals("crest.python-pyright", manifest.id)
        assertEquals("1.1.414", manifest.version)

        val installedRoot = File(extDir, "crest.python-pyright")
        assertTrue(File(installedRoot, "extension.json").isFile)
        assertTrue(File(installedRoot, "main.js").isFile)
        assertTrue(File(installedRoot, "server/server.js").isFile)
        assertFalse(extDir.listFiles()?.any { it.name.startsWith(".staging-") } == true)

        val scanned = ExtensionScanner(extDir).scanAll()
        assertEquals(1, scanned.size)
        assertEquals("crest.python-pyright", scanned.first().id)
    }

    @Test
    fun `installs flat cpm archive and upgrades existing extension cleanly`() {
        val extDir = tempFolder.newFolder("extensions")
        val v1 = buildZip(
            mapOf(
                "extension.json" to """{"schemaVersion":1,"id":"crest.sample","name":"Sample","version":"1.0.0","main":"main.js"}""",
                "main.js" to "exports.activate = () => 1;",
                "old.txt" to "stale"
            )
        )
        val v2 = buildZip(
            mapOf(
                "extension.json" to """{"schemaVersion":1,"id":"crest.sample","name":"Sample","version":"2.0.0","main":"main.js"}""",
                "main.js" to "exports.activate = () => 2;"
            )
        )

        assertTrue(CpmExtensionInstaller.installFromStream(ByteArrayInputStream(v1), extDir).isSuccess)
        assertTrue(File(extDir, "crest.sample/old.txt").exists())

        val upgradeResult = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(v2), extDir)
        assertTrue(upgradeResult.isSuccess)
        assertEquals("2.0.0", upgradeResult.getOrThrow().version)
        assertFalse(File(extDir, "crest.sample/old.txt").exists())
        assertEquals("exports.activate = () => 2;", File(extDir, "crest.sample/main.js").readText())
    }

    @Test
    fun `blocks zip slip path traversal and cleans staging directory`() {
        val extDir = tempFolder.newFolder("extensions")
        val evilBytes = buildZip(
            mapOf(
                "../../evil.txt" to "pwned",
                "extension/extension.json" to """{"schemaVersion":1,"id":"crest.evil","name":"Evil","version":"1.0.0"}"""
            )
        )

        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(evilBytes), extDir)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertFalse(File(tempFolder.root, "evil.txt").exists())
        assertFalse(extDir.listFiles()?.any { it.name.startsWith(".staging-") } == true)
    }

    @Test
    fun `fails cleanly when extension json is missing`() {
        val extDir = tempFolder.newFolder("extensions")
        val badBytes = buildZip(mapOf("extension/main.js" to "console.log('hi')"))

        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(badBytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(extDir.listFiles()?.any { it.name.startsWith(".staging-") } == true)
    }
}
