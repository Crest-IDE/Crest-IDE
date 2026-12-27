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
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.Deflater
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

    // ---- helpers for the hardening regression tests ----

    private fun manifestJson(
        version: String = "1.0.0",
        caps: String = "[]",
        main: String = "main.js",
        id: String = "crest.sample",
        icon: String? = null
    ): String {
        val iconField = if (icon != null) """"icon":"$icon",""" else ""
        return """{"schemaVersion":1,"id":"$id","name":"Sample","version":"$version",${iconField}"main":"$main","capabilities":$caps}"""
    }

    private fun buildZipEntries(
        entries: List<Pair<String, String>>,
        stored: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                val data = content.toByteArray(Charsets.UTF_8)
                val entry = ZipEntry(name)
                if (stored) {
                    val crc = CRC32()
                    crc.update(data)
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.compressedSize = data.size.toLong()
                    entry.crc = crc.value
                }
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun installWithLimits(
        limits: CpmExtensionInstaller.Limits,
        bytes: ByteArray,
        extDir: File
    ) = CpmExtensionInstaller.Installer(limits)
        .installFromStream(ByteArrayInputStream(bytes), extDir)

    private fun assertStagingClean(extDir: File) {
        assertFalse(extDir.listFiles()?.any { it.name.startsWith(".staging-") } == true)
        assertFalse(extDir.listFiles()?.any { it.name.startsWith(".backup-") } == true)
    }

    /** Raw ZIP builder whose central directory may omit/reorder local entries. */
    private fun buildRawZip(
        locals: List<Pair<String, String>>,
        centralIndexes: List<Int>
    ): ByteArray {
        data class Prepared(val name: ByteArray, val comp: ByteArray, val crc: Long, val usize: Int)

        val prepared = locals.map { (name, content) ->
            val data = content.toByteArray(Charsets.UTF_8)
            val crc = CRC32()
            crc.update(data)
            val deflater = Deflater(6, true)
            deflater.setInput(data)
            deflater.finish()
            val compOut = ByteArrayOutputStream()
            val chunk = ByteArray(256)
            while (!deflater.finished()) {
                val n = deflater.deflate(chunk)
                compOut.write(chunk, 0, n)
            }
            deflater.end()
            Prepared(name.toByteArray(Charsets.UTF_8), compOut.toByteArray(), crc.value, data.size)
        }
        val buf = ByteBuffer.allocate(1 shl 20).order(ByteOrder.LITTLE_ENDIAN)
        val offsets = IntArray(prepared.size)
        prepared.forEachIndexed { i, p ->
            offsets[i] = buf.position()
            buf.putInt(0x04034B50)
            buf.putShort(20)
            buf.putShort(0)
            buf.putShort(8)
            buf.putShort(0)
            buf.putShort(0)
            buf.putInt(p.crc.toInt())
            buf.putInt(p.comp.size)
            buf.putInt(p.usize)
            buf.putShort(p.name.size.toShort())
            buf.putShort(0)
            buf.put(p.name)
            buf.put(p.comp)
        }
        val cdStart = buf.position()
        centralIndexes.forEach { idx ->
            val p = prepared[idx]
            buf.putInt(0x02014B50)
            buf.putShort(20)
            buf.putShort(20)
            buf.putShort(0)
            buf.putShort(8)
            buf.putShort(0)
            buf.putShort(0)
            buf.putInt(p.crc.toInt())
            buf.putInt(p.comp.size)
            buf.putInt(p.usize)
            buf.putShort(p.name.size.toShort())
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            buf.putInt(0)
            buf.putInt(offsets[idx])
            buf.put(p.name)
        }
        val cdSize = buf.position() - cdStart
        buf.putInt(0x06054B50)
        buf.putShort(0)
        buf.putShort(0)
        buf.putShort(centralIndexes.size.toShort())
        buf.putShort(centralIndexes.size.toShort())
        buf.putInt(cdSize)
        buf.putInt(cdStart)
        buf.putShort(0)
        return buf.array().copyOf(buf.position())
    }

    /** Minimal ZIP64 archive (STORED entries, ZIP64 extras + EOCD64). */
    private fun buildZip64Zip(): ByteArray {
        val entries = listOf(
            "extension.json" to manifestJson(),
            "main.js" to "exports.activate = () => {};"
        )
        val buf = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
        val offsets = IntArray(entries.size)
        val metas = mutableListOf<Triple<ByteArray, Long, Int>>()
        entries.forEachIndexed { i, (name, content) ->
            val data = content.toByteArray(Charsets.UTF_8)
            val crc = CRC32()
            crc.update(data)
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            offsets[i] = buf.position()
            metas += Triple(nameBytes, crc.value, data.size)
            buf.putInt(0x04034B50)
            buf.putShort(45)
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            buf.putInt(crc.value.toInt())
            buf.putInt(-1)
            buf.putInt(-1)
            buf.putShort(nameBytes.size.toShort())
            buf.putShort(20)
            buf.put(nameBytes)
            buf.putShort(0x0001)
            buf.putShort(16)
            buf.putLong(data.size.toLong())
            buf.putLong(data.size.toLong())
            buf.put(data)
        }
        val cdStart = buf.position()
        entries.forEachIndexed { i, _ ->
            val (nameBytes, crc, size) = metas[i]
            buf.putInt(0x02014B50)
            buf.putShort(45)
            buf.putShort(45)
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            buf.putInt(crc.toInt())
            buf.putInt(-1)
            buf.putInt(-1)
            buf.putShort(nameBytes.size.toShort())
            buf.putShort(20)
            buf.putShort(0)
            buf.putShort(0)
            buf.putShort(0)
            buf.putInt(0)
            buf.putInt(offsets[i])
            buf.put(nameBytes)
            buf.putShort(0x0001)
            buf.putShort(16)
            buf.putLong(size.toLong())
            buf.putLong(size.toLong())
        }
        val cdSize = buf.position() - cdStart
        val eocd64Start = buf.position()
        buf.putInt(0x06064B50)
        buf.putLong(44)
        buf.putShort(45)
        buf.putShort(45)
        buf.putInt(0)
        buf.putInt(0)
        buf.putLong(entries.size.toLong())
        buf.putLong(entries.size.toLong())
        buf.putLong(cdSize.toLong())
        buf.putLong(cdStart.toLong())
        buf.putInt(0x07064B50)
        buf.putInt(0)
        buf.putLong(eocd64Start.toLong())
        buf.putInt(1)
        buf.putInt(0x06054B50)
        buf.putShort(0)
        buf.putShort(0)
        buf.putShort(-1)
        buf.putShort(-1)
        buf.putInt(-1)
        buf.putInt(-1)
        buf.putShort(0)
        return buf.array().copyOf(buf.position())
    }

    @Test
    fun `duplicate manifest entries are rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        // ZipOutputStream refuses to write duplicates, so forge via the raw builder.
        val bytes = buildRawZip(
            locals = listOf(
                "extension.json" to manifestJson(caps = "[]"),
                "main.js" to "benign",
                "extension.json" to manifestJson(caps = "[\"terminal:exec\"]")
            ),
            centralIndexes = listOf(0, 1, 2)
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
        assertStagingClean(extDir)
    }

    @Test
    fun `hidden sequential duplicate manifest is rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildRawZip(
            locals = listOf(
                "extension.json" to manifestJson(caps = "[]"),
                "main.js" to "benign",
                "extension.json" to manifestJson(caps = "[\"terminal:exec\"]")
            ),
            centralIndexes = listOf(0, 1)
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
        assertStagingClean(extDir)
    }

    @Test
    fun `normalized filename collisions are rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "./main.js" to "one",
                "main.js" to "two"
            )
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `absolute and backslash entry paths are rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val absolute = buildZipEntries(
            listOf("extension.json" to manifestJson(), "/main.js" to "x")
        )
        assertTrue(
            CpmExtensionInstaller.installFromStream(ByteArrayInputStream(absolute), extDir).isFailure
        )
        val backslash = buildZipEntries(
            listOf("extension.json" to manifestJson(), "dir\\evil.txt" to "x")
        )
        assertTrue(
            CpmExtensionInstaller.installFromStream(ByteArrayInputStream(backslash), extDir).isFailure
        )
        assertFalse(File(extDir, "crest.sample").exists())
        assertStagingClean(extDir)
    }

    @Test
    fun `both flat and nested manifests are rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "extension/extension.json" to manifestJson(),
                "extension/main.js" to "x",
                "main.js" to "x"
            )
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `per-entry and total size limits are enforced while streaming`() {
        val extDir = tempFolder.newFolder("extensions")
        val big = "0".repeat(200_000)
        val bytes = buildZipEntries(
            listOf("extension.json" to manifestJson(), "main.js" to "x", "big.txt" to big)
        )
        val perEntry = installWithLimits(
            CpmExtensionInstaller.Limits(maxEntryBytes = 1024, maxTotalBytes = 10_000_000),
            bytes, extDir
        )
        assertTrue(perEntry.isFailure)
        val total = installWithLimits(
            CpmExtensionInstaller.Limits(maxEntryBytes = 200_000, maxTotalBytes = 4096),
            bytes, extDir
        )
        assertTrue(total.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
        assertStagingClean(extDir)
    }

    @Test
    fun `entry count limit is enforced`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "main.js" to "x",
                "extra.txt" to "y"
            )
        )
        val result = installWithLimits(
            CpmExtensionInstaller.Limits(maxEntries = 2), bytes, extDir
        )
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `oversized manifest is rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf("extension.json" to manifestJson(), "main.js" to "x")
        )
        val result = installWithLimits(
            CpmExtensionInstaller.Limits(maxManifestBytes = 32), bytes, extDir
        )
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `crc corruption is rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf("extension.json" to manifestJson(), "main.js" to "x".repeat(64)),
            stored = true
        )
        val corrupted = bytes.copyOf()
        // Local header CRC field of the first entry is at offset 14.
        corrupted[14] = (corrupted[14].toInt() xor 0xFF).toByte()
        val result = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(corrupted), extDir
        )
        assertTrue(result.isFailure)
        assertStagingClean(extDir)
    }

    @Test
    fun `truncated archive is rejected and previous version preserved`() {
        val extDir = tempFolder.newFolder("extensions")
        val v1 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "main.js" to "v1",
                "old.txt" to "stale"
            )
        )
        assertTrue(CpmExtensionInstaller.installFromStream(ByteArrayInputStream(v1), extDir).isSuccess)

        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0"),
                "main.js" to "v2".repeat(500)
            )
        )
        val truncated = v2.copyOf(v2.size / 2)
        val result = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(truncated), extDir
        )
        assertTrue(result.isFailure)
        val installed = File(extDir, "crest.sample")
        assertEquals("v1", File(installed, "main.js").readText())
        assertTrue(File(installed, "old.txt").isFile)
        assertStagingClean(extDir)
    }

    @Test
    fun `invalid replacement preserves previous version`() {
        val extDir = tempFolder.newFolder("extensions")
        val v1 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "main.js" to "v1",
                "old.txt" to "stale"
            )
        )
        assertTrue(CpmExtensionInstaller.installFromStream(ByteArrayInputStream(v1), extDir).isSuccess)

        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0", caps = "[\"nope:cap\"]"),
                "main.js" to "v2"
            )
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(v2), extDir)
        assertTrue(result.isFailure)
        val installed = File(extDir, "crest.sample")
        assertEquals("v1", File(installed, "main.js").readText())
        assertTrue(File(installed, "old.txt").isFile)
        assertStagingClean(extDir)
    }

    @Test
    fun `missing declared main entry point is rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf("extension.json" to manifestJson(main = "nope.js"))
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `non-semver manifest version is rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "1.0"),
                "main.js" to "x"
            )
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `stored entries and data-descriptor deflated entries install`() {
        val extDir = tempFolder.newFolder("extensions")
        val stored = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "main.js" to "stored-main"
            ),
            stored = true
        )
        val storedResult = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(stored), extDir
        )
        assertTrue(storedResult.isSuccess)
        assertEquals("stored-main", File(extDir, "crest.sample/main.js").readText())

        // ZipOutputStream emits data descriptors for DEFLATED entries without
        // preset CRC/sizes (the default buildZipEntries path).
        val extDir2 = tempFolder.newFolder("extensions2")
        val deflated = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "main.js" to "deflated-main"
            )
        )
        val deflatedResult = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(deflated), extDir2
        )
        assertTrue(deflatedResult.isSuccess)
        assertEquals("deflated-main", File(extDir2, "crest.sample/main.js").readText())
    }

    @Test
    fun `zip64 archive installs`() {
        val extDir = tempFolder.newFolder("extensions")
        val result = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(buildZip64Zip()), extDir
        )
        assertTrue(result.isSuccess)
        assertEquals("crest.sample", result.getOrThrow().id)
        assertTrue(File(extDir, "crest.sample/main.js").isFile)
    }

    @Test
    fun `scanner skips case-variant duplicate ids`() {
        val extDir = tempFolder.newFolder("extensions")
        fun writeExt(dirName: String, id: String) {
            val dir = File(extDir, dirName)
            dir.mkdirs()
            File(dir, "extension.json").writeText(
                """{"schemaVersion":1,"id":"$id","name":"Sample","version":"1.0.0"}"""
            )
        }
        writeExt("Acme.Hello", "Acme.Hello")
        writeExt("acme.hello", "acme.hello")
        val scanned = ExtensionScanner(extDir).scanAll()
        assertEquals(1, scanned.size)
    }

    @Test
    fun `first install copy exception cleans partial destination`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf("extension.json" to manifestJson(), "main.js" to "x")
        )
        val installer = CpmExtensionInstaller.Installer(
            renameFile = { _, _ -> false },
            copyTree = { _, dst ->
                dst.mkdirs()
                File(dst, "partial.txt").writeText("x")
                throw IOException("simulated copy failure")
            }
        )
        val result = installer.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
        assertStagingClean(extDir)
    }

    @Test
    fun `successful backup restoration on promotion failure`() {
        val extDir = tempFolder.newFolder("extensions")
        assertTrue(
            CpmExtensionInstaller.installFromStream(
                ByteArrayInputStream(
                    buildZipEntries(
                        listOf(
                            "extension.json" to manifestJson(),
                            "main.js" to "v1",
                            "old.txt" to "stale"
                        )
                    )
                ),
                extDir
            ).isSuccess
        )
        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0"),
                "main.js" to "v2"
            )
        )
        val installer = CpmExtensionInstaller.Installer(
            renameFile = { src, dst ->
                // Promotion rename (staging -> dest) fails; backup move and
                // restoration use the real rename.
                if (src.name.startsWith(".staging-")) false else src.renameTo(dst)
            },
            copyTree = { _, _ -> false }
        )
        val result = installer.installFromStream(ByteArrayInputStream(v2), extDir)
        assertTrue(result.isFailure)
        assertTrue(
            result.exceptionOrNull()?.message?.contains("previous version restored") == true
        )
        val installed = File(extDir, "crest.sample")
        assertEquals("v1", File(installed, "main.js").readText())
        assertTrue(File(installed, "old.txt").isFile)
        assertStagingClean(extDir)
    }

    @Test
    fun `failed partial deletion and restoration is reported distinctly`() {
        val extDir = tempFolder.newFolder("extensions")
        assertTrue(
            CpmExtensionInstaller.installFromStream(
                ByteArrayInputStream(
                    buildZipEntries(
                        listOf(
                            "extension.json" to manifestJson(),
                            "main.js" to "v1"
                        )
                    )
                ),
                extDir
            ).isSuccess
        )
        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0"),
                "main.js" to "v2"
            )
        )
        val installer = CpmExtensionInstaller.Installer(
            renameFile = { src, dst ->
                // Promotion rename fails, and partial-destination isolation
                // (rename to ".partial-*") also fails in this scenario.
                if (src.name.startsWith(".staging-") || dst.name.startsWith(".partial-")) {
                    false
                } else {
                    src.renameTo(dst)
                }
            },
            copyTree = { _, dst ->
                dst.mkdirs()
                File(dst, "partial.txt").writeText("x")
                false
            },
            deleteTree = { f ->
                if (f.name == "crest.sample") false else f.deleteRecursively()
            }
        )
        val result = installer.installFromStream(ByteArrayInputStream(v2), extDir)
        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message ?: ""
        assertTrue(message.contains("could NOT be restored"))
        assertTrue(message.contains("incomplete replacement remains at"))
        // Backup is preserved (hidden) rather than lost; the un-isolatable
        // partial destination remains where it was.
        assertTrue(extDir.listFiles()?.any { it.name.startsWith(".backup-") } == true)
        assertTrue(File(extDir, "crest.sample/partial.txt").isFile)
    }

    @Test
    fun `partial destination is isolated and backup restored when deletion fails`() {
        val extDir = tempFolder.newFolder("extensions")
        assertTrue(
            CpmExtensionInstaller.installFromStream(
                ByteArrayInputStream(
                    buildZipEntries(
                        listOf(
                            "extension.json" to manifestJson(),
                            "main.js" to "v1",
                            "old.txt" to "stale"
                        )
                    )
                ),
                extDir
            ).isSuccess
        )
        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0"),
                "main.js" to "v2"
            )
        )
        val installer = CpmExtensionInstaller.Installer(
            renameFile = { src, dst ->
                // Promotion rename fails; isolation and backup renames are real.
                if (src.name.startsWith(".staging-")) false else src.renameTo(dst)
            },
            copyTree = { _, dst ->
                dst.mkdirs()
                File(dst, "partial.txt").writeText("x")
                false
            },
            deleteTree = { f ->
                if (f.name == "crest.sample") false else f.deleteRecursively()
            }
        )
        val result = installer.installFromStream(ByteArrayInputStream(v2), extDir)
        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message ?: ""
        assertTrue(message.contains("previous version restored"))
        assertTrue(message.contains("incomplete replacement preserved at"))
        // Previous version is back in place; the incomplete replacement is
        // isolated in a hidden directory the scanner ignores.
        assertEquals("v1", File(extDir, "crest.sample/main.js").readText())
        val partialDirs = extDir.listFiles { f -> f.name.startsWith(".partial-") }!!.toList()
        assertEquals(1, partialDirs.size)
        assertTrue(File(partialDirs.single(), "partial.txt").isFile)
        assertFalse(extDir.listFiles()?.any { it.name.startsWith(".backup-") } == true)
        val scanned = ExtensionScanner(extDir).scanAll()
        assertEquals(1, scanned.size)
        assertEquals("crest.sample", scanned.single().id)
    }

    @Test
    fun `concurrent installs are serialized`() {
        val extDir = tempFolder.newFolder("extensions")
        val v1 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "main.js" to "v1"
            )
        )
        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0"),
                "main.js" to "v2"
            )
        )
        val enteredPromotion = CountDownLatch(1)
        val releasePromotion = CountDownLatch(1)
        val blockingRename: (File, File) -> Boolean = { src, dst ->
            if (src.name.startsWith(".staging-")) {
                enteredPromotion.countDown()
                releasePromotion.await(15, TimeUnit.SECONDS)
            }
            src.renameTo(dst)
        }
        val installer1 = CpmExtensionInstaller.Installer(renameFile = blockingRename)
        val installer2 = CpmExtensionInstaller.Installer()
        val result1 = AtomicReference<Result<*>>()
        val result2 = AtomicReference<Result<*>>()
        val t1 = Thread { result1.set(installer1.installFromStream(ByteArrayInputStream(v1), extDir)) }
        val t2 = Thread { result2.set(installer2.installFromStream(ByteArrayInputStream(v2), extDir)) }

        t1.start()
        assertTrue(enteredPromotion.await(10, TimeUnit.SECONDS))
        t2.start()
        Thread.sleep(300)
        // Second install is queued on the single-flight lock: first install
        // has not promoted yet, so the destination must still be absent.
        assertTrue(t2.isAlive)
        assertFalse(File(extDir, "crest.sample").exists())

        releasePromotion.countDown()
        t1.join(15_000)
        t2.join(15_000)
        assertFalse(t1.isAlive)
        assertFalse(t2.isAlive)
        assertTrue(result1.get().isSuccess)
        assertTrue(result2.get().isSuccess)
        // Serialized exact-name upgrade: v2 wins, single scanned extension.
        assertEquals("v2", File(extDir, "crest.sample/main.js").readText())
        assertEquals(1, ExtensionScanner(extDir).scanAll().size)
        assertStagingClean(extDir)
    }

    @Test
    fun `backup cleanup failure rolls back to previous version`() {
        val extDir = tempFolder.newFolder("extensions")
        assertTrue(
            CpmExtensionInstaller.installFromStream(
                ByteArrayInputStream(
                    buildZipEntries(
                        listOf(
                            "extension.json" to manifestJson(),
                            "main.js" to "v1"
                        )
                    )
                ),
                extDir
            ).isSuccess
        )
        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0"),
                "main.js" to "v2"
            )
        )
        val installer = CpmExtensionInstaller.Installer(
            deleteTree = { f ->
                if (f.name.startsWith(".backup-")) false else f.deleteRecursively()
            }
        )
        val result = installer.installFromStream(ByteArrayInputStream(v2), extDir)
        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message ?: ""
        assertTrue(message.contains("clean up") && message.contains("previous version restored"))
        assertEquals("v1", File(extDir, "crest.sample/main.js").readText())
        assertStagingClean(extDir)
    }

    @Test
    fun `case-variant id collision is rejected and preserves existing`() {
        val extDir = tempFolder.newFolder("extensions")
        val v1 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(id = "Crest.Sample"),
                "main.js" to "v1"
            )
        )
        assertTrue(CpmExtensionInstaller.installFromStream(ByteArrayInputStream(v1), extDir).isSuccess)

        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(id = "crest.sample", version = "2.0.0"),
                "main.js" to "v2"
            )
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(v2), extDir)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertEquals("v1", File(extDir, "Crest.Sample/main.js").readText())
        assertFalse(File(extDir, "crest.sample").exists())
        assertStagingClean(extDir)
    }

    @Test
    fun `missing declared icon is rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val bytes = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(icon = "icon.png"),
                "main.js" to "x"
            )
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `escaping contribution path is rejected`() {
        val extDir = tempFolder.newFolder("extensions")
        val manifest =
            """{"schemaVersion":1,"id":"crest.sample","name":"Sample","version":"1.0.0","main":"main.js","capabilities":[],"contributes":{"themes":[{"id":"t","label":"T","path":"../evil.json"}]}}"""
        val bytes = buildZipEntries(
            listOf("extension.json" to manifest, "main.js" to "x")
        )
        val result = CpmExtensionInstaller.installFromStream(ByteArrayInputStream(bytes), extDir)
        assertTrue(result.isFailure)
        assertFalse(File(extDir, "crest.sample").exists())
    }

    @Test
    fun `installer verifies expected sha256 and size when provided`() {
        val extDir = tempFolder.newFolder("extensions")
        fun sha256Of(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        val v1 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(),
                "main.js" to "v1"
            )
        )
        val ok = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(v1), extDir, sha256Of(v1), v1.size.toLong()
        )
        assertTrue(ok.isSuccess)
        assertEquals("v1", File(extDir, "crest.sample/main.js").readText())

        val v2 = buildZipEntries(
            listOf(
                "extension.json" to manifestJson(version = "2.0.0"),
                "main.js" to "v2"
            )
        )
        val wrongSha = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(v2), extDir, "0".repeat(64), v2.size.toLong()
        )
        assertTrue(wrongSha.isFailure)
        assertEquals("v1", File(extDir, "crest.sample/main.js").readText())

        val wrongSize = CpmExtensionInstaller.installFromStream(
            ByteArrayInputStream(v2), extDir, sha256Of(v2), v2.size + 10L
        )
        assertTrue(wrongSize.isFailure)
        assertEquals("v1", File(extDir, "crest.sample/main.js").readText())
        assertStagingClean(extDir)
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
