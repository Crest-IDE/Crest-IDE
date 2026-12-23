package com.crestide.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WorkspaceManagerDirectoryListingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `listDirectoryChildren returns directories first then case-insensitive names with requested level`() {
        val root = tempFolder.newFolder("sorted")
        File(root, "beta").mkdirs()
        File(root, "Alpha").mkdirs()
        File(root, "zeta.txt").writeText("z")
        File(root, "Beta.txt").writeText("b")

        val listing = WorkspaceManager.listDirectoryChildren(root, level = 2)

        assertTrue(listing is DirectoryListing.Success)
        val items = (listing as DirectoryListing.Success).items
        assertEquals(listOf("Alpha", "beta", "Beta.txt", "zeta.txt"), items.map { it.name })
        assertTrue(items[0].isDirectory)
        assertTrue(items[1].isDirectory)
        assertFalse(items[2].isDirectory)
        assertFalse(items[3].isDirectory)
        assertTrue(items.all { it.level == 2 })
        assertTrue(items.all { it.id == it.path })
        assertEquals(File(root, "Alpha").absolutePath, items[0].path)
    }

    @Test
    fun `listDirectoryChildren skips hidden entries by default and includes them when requested`() {
        val root = tempFolder.newFolder("hidden")
        File(root, ".hiddenDir").mkdirs()
        File(root, ".secret.txt").writeText("s")
        File(root, "visible.txt").writeText("v")

        val defaultListing = WorkspaceManager.listDirectoryChildren(root)
        assertTrue(defaultListing is DirectoryListing.Success)
        assertEquals(
            listOf("visible.txt"),
            (defaultListing as DirectoryListing.Success).items.map { it.name }
        )

        val shownListing = WorkspaceManager.listDirectoryChildren(root, showHiddenFiles = true)
        assertTrue(shownListing is DirectoryListing.Success)
        assertEquals(
            listOf(".hiddenDir", ".secret.txt", "visible.txt"),
            (shownListing as DirectoryListing.Success).items.map { it.name }
        )
    }

    @Test
    fun `listDirectoryChildren applies files exclude globs relative to root`() {
        val root = tempFolder.newFolder("excluded")
        val src = File(root, "src").apply { mkdirs() }
        File(src, "Keep.kt").writeText("k")
        File(src, "Drop.tmp").writeText("d")
        File(root, "ignored.log").writeText("l")

        val rootListing = WorkspaceManager.listDirectoryChildren(
            directory = root,
            rootDir = root,
            excludePatterns = mapOf("**/*.log" to true)
        )
        assertTrue(rootListing is DirectoryListing.Success)
        assertEquals(
            listOf("src"),
            (rootListing as DirectoryListing.Success).items.map { it.name }
        )

        val srcListing = WorkspaceManager.listDirectoryChildren(
            directory = src,
            level = 1,
            rootDir = root,
            excludePatterns = mapOf("src/*.tmp" to true)
        )
        assertTrue(srcListing is DirectoryListing.Success)
        assertEquals(
            listOf("Keep.kt"),
            (srcListing as DirectoryListing.Success).items.map { it.name }
        )
    }

    @Test
    fun `listDirectoryChildren emits heavy directory rows but does not enumerate their children`() {
        val root = tempFolder.newFolder("heavy")
        val nodeModules = File(root, "node_modules").apply { mkdirs() }
        File(nodeModules, "pkg.js").writeText("p")
        val build = File(root, "build").apply { mkdirs() }
        File(build, "out.txt").writeText("o")
        val normal = File(root, "normal").apply { mkdirs() }
        File(normal, "file.kt").writeText("f")

        val rootListing = WorkspaceManager.listDirectoryChildren(root)
        assertTrue(rootListing is DirectoryListing.Success)
        val rootNames = (rootListing as DirectoryListing.Success).items.map { it.name }
        assertTrue(rootNames.contains("node_modules"))
        assertTrue(rootNames.contains("build"))
        assertTrue(rootNames.contains("normal"))

        val nodeModulesListing = WorkspaceManager.listDirectoryChildren(
            directory = nodeModules,
            level = 1,
            rootDir = root
        )
        assertTrue(nodeModulesListing is DirectoryListing.Success)
        assertTrue((nodeModulesListing as DirectoryListing.Success).items.isEmpty())

        val buildListing = WorkspaceManager.listDirectoryChildren(
            directory = build,
            level = 1,
            rootDir = root
        )
        assertTrue(buildListing is DirectoryListing.Success)
        assertTrue((buildListing as DirectoryListing.Success).items.isEmpty())

        val normalListing = WorkspaceManager.listDirectoryChildren(
            directory = normal,
            level = 1,
            rootDir = root
        )
        assertTrue(normalListing is DirectoryListing.Success)
        assertEquals(listOf("file.kt"), (normalListing as DirectoryListing.Success).items.map { it.name })
    }

    @Test
    fun `listDirectoryChildren has no recursion depth cap`() {
        val root = tempFolder.newFolder("deep")
        val segments = (1..25).map { "d$it" }
        var cursor = root
        for (segment in segments) {
            cursor = File(cursor, segment).apply { mkdirs() }
        }
        File(cursor, "Deep.kt").writeText("deep")

        var level = 0
        var current = root
        for (segment in segments) {
            val listing = WorkspaceManager.listDirectoryChildren(
                directory = current,
                level = level,
                rootDir = root
            )
            assertTrue(listing is DirectoryListing.Success)
            val items = (listing as DirectoryListing.Success).items
            assertEquals(listOf(segment), items.map { it.name })
            assertTrue(items.single().isDirectory)
            assertEquals(level, items.single().level)

            current = File(current, segment)
            level += 1
        }

        val leafListing = WorkspaceManager.listDirectoryChildren(
            directory = current,
            level = level,
            rootDir = root
        )
        assertTrue(leafListing is DirectoryListing.Success)
        val leafItems = (leafListing as DirectoryListing.Success).items
        assertEquals(listOf("Deep.kt"), leafItems.map { it.name })
        assertEquals(level, leafItems.single().level)
    }

    @Test
    fun `listDirectoryChildren matches listRootFiles and level zero of recursive listing`() {
        val root = tempFolder.newFolder("parity")
        File(root, "dirB").mkdirs()
        File(root, "dirA").mkdirs()
        File(root, "b.txt").writeText("b")
        File(root, "A.txt").writeText("a")
        File(root, ".hidden.txt").writeText("h")
        val excludes = mapOf("**/*.skip" to true)
        File(root, "drop.skip").writeText("skip")

        val expectedRoot = WorkspaceManager.listRootFiles(root, excludes)
        val lazyRoot = WorkspaceManager.listDirectoryChildren(root, excludePatterns = excludes)
        assertTrue(lazyRoot is DirectoryListing.Success)
        assertEquals(expectedRoot, (lazyRoot as DirectoryListing.Success).items)

        val recursiveLevelZero = WorkspaceManager.listFilesRecursively(
            dir = root,
            excludePatterns = excludes
        ).filter { it.level == 0 }
        assertEquals(recursiveLevelZero, lazyRoot.items)
    }

    @Test
    fun `listDirectoryChildren returns Missing for missing paths and regular files`() {
        val root = tempFolder.newFolder("missing")
        val absent = WorkspaceManager.listDirectoryChildren(File(root, "does-not-exist"))
        assertTrue(absent is DirectoryListing.Missing)

        val regularFile = File(root, "file.txt").apply { writeText("x") }
        val notDirectory = WorkspaceManager.listDirectoryChildren(regularFile)
        assertTrue(notDirectory is DirectoryListing.Missing)
    }

    @Test
    fun `listDirectoryChildren returns Failed when the directory cannot be read`() {
        val root = tempFolder.newFolder("failed")

        val securityFailure = WorkspaceManager.listDirectoryChildren(ThrowingDirectory(root.path))
        assertTrue(securityFailure is DirectoryListing.Failed)
        assertTrue((securityFailure as DirectoryListing.Failed).error is SecurityException)

        val nullFailure = WorkspaceManager.listDirectoryChildren(NullListingDirectory(root.path))
        assertTrue(nullFailure is DirectoryListing.Failed)
        assertTrue((nullFailure as DirectoryListing.Failed).error is IOException)
    }

    @Test
    fun `listDirectoryChildren does not enumerate a heavy directory when rootDir is omitted`() {
        val root = tempFolder.newFolder("heavy-omitted")
        val nodeModules = File(root, "node_modules").apply { mkdirs() }
        File(nodeModules, "pkg.js").writeText("p")
        val build = File(root, "build").apply { mkdirs() }
        File(build, "out.txt").writeText("o")
        val normal = File(root, "normal").apply { mkdirs() }
        File(normal, "file.kt").writeText("f")

        // No rootDir passed: heavy protection must still apply, even though the
        // omitted-rootDir default would otherwise treat the directory as its
        // own root.
        val nodeModulesListing = WorkspaceManager.listDirectoryChildren(nodeModules)
        assertTrue(nodeModulesListing is DirectoryListing.Success)
        assertTrue((nodeModulesListing as DirectoryListing.Success).items.isEmpty())

        val buildListing = WorkspaceManager.listDirectoryChildren(build)
        assertTrue(buildListing is DirectoryListing.Success)
        assertTrue((buildListing as DirectoryListing.Success).items.isEmpty())

        // Control: a normal directory listed the same way still enumerates.
        val normalListing = WorkspaceManager.listDirectoryChildren(normal)
        assertTrue(normalListing is DirectoryListing.Success)
        assertEquals(
            listOf("file.kt"),
            (normalListing as DirectoryListing.Success).items.map { it.name }
        )
    }

    @Test
    fun `listDirectoryChildren enumerates a heavy directory explicitly passed as its own root`() {
        // A workspace whose root is literally named "build" keeps working when
        // the caller explicitly passes that directory as rootDir.
        val buildRoot = tempFolder.newFolder("build")
        File(buildRoot, "out.txt").writeText("o")
        File(buildRoot, "keep.kt").writeText("k")

        val listing = WorkspaceManager.listDirectoryChildren(
            directory = buildRoot,
            rootDir = buildRoot
        )
        assertTrue(listing is DirectoryListing.Success)
        assertEquals(
            listOf("keep.kt", "out.txt"),
            (listing as DirectoryListing.Success).items.map { it.name }
        )
    }

    @Test
    fun `listDirectoryChildren returns Missing when the directory disappears while listing`() {
        val root = tempFolder.newFolder("deleted-race")
        val doomed = File(root, "doomed").apply { mkdirs() }
        File(doomed, "file.txt").writeText("x")

        // Deterministic stand-in for the delete-between-check-and-listFiles race:
        // the directory exists at the initial check, listFiles() deletes it and
        // returns null, so the result must be Missing rather than Failed.
        val listing = WorkspaceManager.listDirectoryChildren(DeletingOnListDirectory(doomed.path))

        assertTrue(listing is DirectoryListing.Missing)
        assertFalse(doomed.exists())
    }

    @Test
    fun `listDirectoryChildren returns Missing when the directory is replaced by a file while listing`() {
        val root = tempFolder.newFolder("replaced-race")
        val replaced = File(root, "replaced").apply { mkdirs() }
        File(replaced, "file.txt").writeText("x")

        val listing = WorkspaceManager.listDirectoryChildren(ReplacingOnListDirectory(replaced.path))

        assertTrue(listing is DirectoryListing.Missing)
        assertTrue(File(replaced.path).isFile)
    }

    private class ThrowingDirectory(path: String) : File(path) {
        override fun listFiles(): Array<File>? = throw SecurityException("Permission denied")
    }

    private class NullListingDirectory(path: String) : File(path) {
        override fun listFiles(): Array<File>? = null
    }

    // NOTE: deletion goes through a plain File(path), not `this` — calling
    // deleteRecursively() on the subclass instance would re-enter this override
    // from the tree walk and recurse forever.
    private class DeletingOnListDirectory(path: String) : File(path) {
        private var acted = false
        override fun listFiles(): Array<File>? {
            if (!acted) {
                acted = true
                File(path).deleteRecursively()
            }
            return null
        }
    }

    private class ReplacingOnListDirectory(path: String) : File(path) {
        private var acted = false
        override fun listFiles(): Array<File>? {
            if (!acted) {
                acted = true
                File(path).deleteRecursively()
                File(path).writeText("now a file")
            }
            return null
        }
    }
}
