package com.crestide.workspace

import com.crestide.ui.components.FileTreeItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceTextSearchTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createTreeItem(file: File): FileTreeItem {
        return FileTreeItem(
            id = file.absolutePath,
            name = file.name,
            isDirectory = file.isDirectory,
            path = file.absolutePath
        )
    }

    @Test
    fun `plain substring search finds matches with 1-based line and column and escapes regex chars`() = runBlocking {
        val root = tempFolder.newFolder("plain-search")
        val file = File(root, "Main.kt").apply {
            writeText("    val x = items[0].name\r\nval y = itemsX0Yname\n// items[0] here")
        }

        val summary = WorkspaceTextSearch.search(
            query = "items[0]",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )

        assertNull(summary.invalidRegexError)
        assertFalse(summary.limitHit)
        assertEquals(2, summary.totalMatchCount)
        assertEquals(1, summary.fileResults.size)

        val fileResult = summary.fileResults.single()
        assertEquals("Main.kt", fileResult.fileName)
        assertEquals("Main.kt", fileResult.relativePath)
        assertEquals(2, fileResult.matches.size)

        val first = fileResult.matches[0]
        assertEquals(1, first.lineNumber)
        assertEquals(13, first.column)
        assertEquals("val x = ", first.before)
        assertEquals("items[0]", first.matchText)
        assertEquals(".name", first.after)

        val second = fileResult.matches[1]
        assertEquals(3, second.lineNumber)
        assertEquals(4, second.column)
        assertEquals("// ", second.before)
        assertEquals("items[0]", second.matchText)
        assertEquals(" here", second.after)
    }

    @Test
    fun `case-sensitive option distinguishes casing`() = runBlocking {
        val root = tempFolder.newFolder("case-search")
        val file = File(root, "Sample.txt").apply {
            writeText("Hello world\nhello world\nHELLO world")
        }

        val insensitive = WorkspaceTextSearch.search(
            query = "Hello",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(caseSensitive = false),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertEquals(3, insensitive.totalMatchCount)

        val sensitive = WorkspaceTextSearch.search(
            query = "Hello",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(caseSensitive = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertEquals(1, sensitive.totalMatchCount)
        assertEquals(1, sensitive.fileResults.single().matches.single().lineNumber)
    }

    @Test
    fun `whole-word option matches whole identifiers and handles non-word boundaries safely`() = runBlocking {
        val root = tempFolder.newFolder("whole-word")
        val file = File(root, "Code.kt").apply {
            writeText("val count = counter + account + count\nval x = \$foo + \$foobar\nfoo(); foobar()")
        }

        val wordSummary = WorkspaceTextSearch.search(
            query = "count",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(wholeWord = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertEquals(2, wordSummary.totalMatchCount)
        assertEquals(listOf(5, 33), wordSummary.fileResults.single().matches.map { it.column })

        val dollarSummary = WorkspaceTextSearch.search(
            query = "\$foo",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(wholeWord = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertEquals(1, dollarSummary.totalMatchCount)
        assertEquals(2, dollarSummary.fileResults.single().matches.single().lineNumber)

        val callSummary = WorkspaceTextSearch.search(
            query = "foo()",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(wholeWord = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertEquals(1, callSummary.totalMatchCount)
        assertEquals(1, callSummary.fileResults.single().matches.single().column)
    }

    @Test
    fun `regex mode matches patterns and reports invalid regex errors cleanly`() = runBlocking {
        val root = tempFolder.newFolder("regex-search")
        val file = File(root, "Routes.kt").apply {
            writeText("fun getUser12()\nval helper = 1\nfun postOrder99()")
        }

        val valid = WorkspaceTextSearch.search(
            query = "^fun\\s+\\w+\\d+",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(useRegex = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertNull(valid.invalidRegexError)
        assertEquals(2, valid.totalMatchCount)
        assertEquals(listOf(1, 3), valid.fileResults.single().matches.map { it.lineNumber })

        val invalid = WorkspaceTextSearch.search(
            query = "fun([unclosed",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(useRegex = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertNotNull(invalid.invalidRegexError)
        assertTrue(invalid.fileResults.isEmpty())
        assertEquals(0, invalid.totalMatchCount)
        assertFalse(invalid.limitHit)

        val unbalancedWithWholeWord = WorkspaceTextSearch.search(
            query = "foo)(?:bar",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(useRegex = true, wholeWord = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )
        assertNotNull(unbalancedWithWholeWord.invalidRegexError)
        assertTrue(unbalancedWithWholeWord.fileResults.isEmpty())
    }

    @Test
    fun `skips binary files oversized files and directories`() = runBlocking {
        val root = tempFolder.newFolder("skip-files")
        val subDir = File(root, "subdir").apply { mkdirs() }
        val textFile = File(root, "notes.txt").apply { writeText("target token in text") }
        val nulBinaryFile = File(root, "blob.dat").apply {
            writeBytes(byteArrayOf(0x41, 0x42, 0x00, 0x43) + "target".toByteArray())
        }
        val imageFile = File(root, "logo.png").apply {
            writeText("target inside fake png extension")
        }
        val bigFile = File(root, "huge.txt").apply {
            writeText("target " + "a".repeat(200))
        }

        val summary = WorkspaceTextSearch.search(
            query = "target",
            fileList = listOf(
                createTreeItem(subDir),
                createTreeItem(textFile),
                createTreeItem(nulBinaryFile),
                createTreeItem(imageFile),
                createTreeItem(bigFile)
            ),
            options = TextSearchOptions(maxFileSizeBytes = 64L),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )

        assertEquals(1, summary.totalMatchCount)
        assertEquals(1, summary.fileResults.size)
        assertEquals(textFile.absolutePath, summary.fileResults.single().filePath)
    }

    @Test
    fun `respects activeExcludes includeGlob and excludeGlob via GlobMatcher`() = runBlocking {
        val root = tempFolder.newFolder("glob-filter")
        val srcDir = File(root, "src").apply { mkdirs() }
        val buildDir = File(root, "build").apply { mkdirs() }

        val mainKt = File(srcDir, "Main.kt").apply { writeText("needle here") }
        val helperKt = File(srcDir, "Helper.kt").apply { writeText("needle here") }
        val readmeMd = File(srcDir, "README.md").apply { writeText("needle here") }
        val buildOut = File(buildDir, "Generated.kt").apply { writeText("needle here") }

        val items = listOf(mainKt, helperKt, readmeMd, buildOut).map(::createTreeItem)

        val summary = WorkspaceTextSearch.search(
            query = "needle",
            fileList = items,
            options = TextSearchOptions(),
            activeExcludes = mapOf("**/build" to true, "**/unused" to false),
            includeGlob = "src/*.kt",
            excludeGlob = "*Helper.kt",
            workspaceRootPath = root.absolutePath
        )

        assertEquals(1, summary.totalMatchCount)
        assertEquals("src/Main.kt", summary.fileResults.single().relativePath)
    }

    @Test
    fun `clips long and minified line previews to MatchImpl limits while preserving 1-based column`() = runBlocking {
        val root = tempFolder.newFolder("preview-clip")
        val prefix = "a".repeat(300)
        val suffix = "b".repeat(300)
        val minifiedLine = "${prefix}TARGET${suffix}"
        val mediumBeforeLine = "val veryLongIdentifierNameForTesting = computeValue(TARGET, extra)"
        val file = File(root, "bundle.min.js").apply {
            writeText("$minifiedLine\n$mediumBeforeLine")
        }

        val summary = WorkspaceTextSearch.search(
            query = "TARGET",
            fileList = listOf(createTreeItem(file)),
            options = TextSearchOptions(caseSensitive = true),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )

        assertEquals(2, summary.totalMatchCount)
        val matches = summary.fileResults.single().matches

        // Line 1: minified line (> 250 chars), match starts at index 300 (1-based col 301)
        val minifiedMatch = matches[0]
        assertEquals(1, minifiedMatch.lineNumber)
        assertEquals(301, minifiedMatch.column)
        assertTrue(minifiedMatch.before.startsWith("…"))
        assertTrue(minifiedMatch.before.length <= 26)
        assertEquals("…${"a".repeat(20)}", minifiedMatch.before)
        assertEquals("TARGET", minifiedMatch.matchText)
        assertEquals(250, minifiedMatch.before.length + minifiedMatch.matchText.length + minifiedMatch.after.length)

        // Line 2: medium line with long `before`
        val mediumMatch = matches[1]
        assertEquals(2, mediumMatch.lineNumber)
        assertEquals(53, mediumMatch.column)
        assertTrue(mediumMatch.before.startsWith("…"))
        assertTrue(mediumMatch.before.length <= 26)
        assertEquals("TARGET", mediumMatch.matchText)
        assertEquals(", extra)", mediumMatch.after)
    }

    @Test
    fun `stops at maxResults cap and sets limitHit to true`() = runBlocking {
        val root = tempFolder.newFolder("max-results")
        val file1 = File(root, "one.txt").apply {
            writeText("hit\nhit\nhit\n")
        }
        val file2 = File(root, "two.txt").apply {
            writeText("hit\nhit\nhit\n")
        }

        val summary = WorkspaceTextSearch.search(
            query = "hit",
            fileList = listOf(createTreeItem(file1), createTreeItem(file2)),
            options = TextSearchOptions(maxResults = 4),
            activeExcludes = emptyMap(),
            includeGlob = "",
            excludeGlob = "",
            workspaceRootPath = root.absolutePath
        )

        assertTrue(summary.limitHit)
        assertEquals(4, summary.totalMatchCount)
        assertEquals(2, summary.fileResults.size)
        assertEquals(3, summary.fileResults[0].matches.size)
        assertEquals(1, summary.fileResults[1].matches.size)
    }
}
