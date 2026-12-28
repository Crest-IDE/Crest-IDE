package com.crestide.core.extensions

import com.crestide.core.extensions.loader.ExtensionUninstallGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ExtensionUninstallGuardTest {

    private fun tempRoot(): File = Files.createTempDirectory("uninstall-guard").toFile()

    @Test
    fun `installed extension folder directly under root resolves`() {
        val root = tempRoot()
        val installed = File(root, "crest.official-dark").apply { mkdirs() }

        val target = ExtensionUninstallGuard.targetDir(root, "crest.official-dark", installed)

        assertEquals(installed.canonicalFile, target)
    }

    @Test
    fun `traversal ids are rejected`() {
        val root = tempRoot()
        val installed = File(root, "ext").apply { mkdirs() }

        assertNull(ExtensionUninstallGuard.targetDir(root, "../evil", installed))
        assertNull(ExtensionUninstallGuard.targetDir(root, "sub/evil", installed))
        assertNull(ExtensionUninstallGuard.targetDir(root, "..\\evil", installed))
    }

    @Test
    fun `blank and dot ids are rejected`() {
        val root = tempRoot()

        assertNull(ExtensionUninstallGuard.targetDir(root, "", root))
        assertNull(ExtensionUninstallGuard.targetDir(root, ".", root))
        assertNull(ExtensionUninstallGuard.targetDir(root, "..", root))
    }

    @Test
    fun `mismatched installed dir is rejected`() {
        val root = tempRoot()
        val installed = File(root, "other").apply { mkdirs() }

        assertNull(ExtensionUninstallGuard.targetDir(root, "crest.official-dark", installed))
    }

    @Test
    fun `root itself can never be the target`() {
        val root = tempRoot()

        val target = ExtensionUninstallGuard.targetDir(root, root.name, root)

        assertNull(target)
        assertTrue(root.exists())
    }
}
