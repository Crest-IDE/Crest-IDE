package com.crestide.workspace

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceStateStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun rootAbs(): String = File(tempFolder.root, "workspace").apply { mkdirs() }.absolutePath

    private fun stateFile(): File = File(tempFolder.root, "ui-state.json")

    private fun store(): WorkspaceStateStore = WorkspaceStateStore(stateFile(), rootAbs())

    @Test
    fun `absent file yields defaults with outline collapsed`() {
        val state = store().snapshot()
        assertEquals(WorkspaceUiState(), state)
        assertTrue(state.outlineCollapsed)
        assertTrue(state.panes.isEmpty())
        assertEquals("EXPLORER", state.activeView)
    }

    @Test
    fun `explorer and panes round trip through disk`() {
        val first = store()
        assertTrue(
            first.saveExplorer(
                ExplorerSnapshot(
                    activeView = "SEARCH",
                    projectCollapsed = true,
                    openEditorsCollapsed = true,
                    outlineCollapsed = false,
                    expandedPaths = listOf("app/src"),
                    activeFolderPath = "app/src",
                    treeScrollIndex = 12,
                    treeScrollOffset = 40
                )
            )
        )
        assertTrue(
            first.savePanes(
                panes = listOf(
                    PaneSnapshot(tabs = listOf("index.html", "main.js"), activeTabId = "main.js"),
                    PaneSnapshot(tabs = listOf("main.js"), activeTabId = "main.js")
                ),
                activePaneId = 1
            )
        )

        val reloaded = store().snapshot()
        assertEquals("SEARCH", reloaded.activeView)
        assertTrue(reloaded.projectCollapsed)
        assertTrue(reloaded.openEditorsCollapsed)
        assertFalse(reloaded.outlineCollapsed)
        assertEquals(listOf("app/src"), reloaded.expandedPaths)
        assertEquals("app/src", reloaded.activeFolderPath)
        assertEquals(12, reloaded.treeScrollIndex)
        assertEquals(40, reloaded.treeScrollOffset)
        assertEquals(1, reloaded.activePaneId)
        assertEquals(2, reloaded.panes.size)
        assertEquals(listOf("index.html", "main.js"), reloaded.panes[0].tabs)
        assertEquals("main.js", reloaded.panes[0].activeTabId)
    }

    @Test
    fun `partial saves do not clobber each other`() {
        val first = store()
        first.savePanes(listOf(PaneSnapshot(tabs = listOf("a.kt"), activeTabId = "a.kt")), activePaneId = 0)
        first.saveExplorer(ExplorerSnapshot(treeScrollIndex = 7))

        val reloaded = store().snapshot()
        assertEquals(7, reloaded.treeScrollIndex)
        assertEquals(listOf("a.kt"), reloaded.panes.single().tabs)
    }

    @Test
    fun `corrupt file falls back to defaults`() {
        stateFile().writeText("{not json!!")
        assertEquals(WorkspaceUiState(), store().snapshot())
    }

    @Test
    fun `future schema version falls back to defaults`() {
        stateFile().writeText(JSONObject().put("version", 99).put("activeView", "SEARCH").toString())
        assertEquals(WorkspaceUiState(), store().snapshot())
    }

    @Test
    fun `unknown fields are ignored`() {
        val json = JSONObject()
            .put("version", 1)
            .put("activeView", "SEARCH")
            .put("somethingNew", JSONObject().put("x", 1))
        stateFile().writeText(json.toString())
        assertEquals("SEARCH", store().snapshot().activeView)
    }

    @Test
    fun `invalid active view falls back to explorer`() {
        stateFile().writeText(JSONObject().put("version", 1).put("activeView", "BOGUS").toString())
        assertEquals("EXPLORER", store().snapshot().activeView)
    }

    @Test
    fun `path escaping entries are dropped at parse`() {
        val json = JSONObject()
            .put("version", 1)
            .put("expandedPaths", org.json.JSONArray(listOf("../outside", "app/src", "/etc/passwd")))
        stateFile().writeText(json.toString())
        assertEquals(listOf("app/src"), store().snapshot().expandedPaths)
    }

    @Test
    fun `relativize and absolutize round trip`() {
        val root = rootAbs()
        val abs = File(root, "app/src/Main.kt").absolutePath
        val rel = WorkspaceStateStore.relativize(abs, root)
        assertEquals("app/src/Main.kt", rel)
        assertEquals(abs, WorkspaceStateStore.absolutize(rel!!, root))
        assertEquals("", WorkspaceStateStore.relativize(root, root))
        assertNull(WorkspaceStateStore.relativize("/somewhere/else.kt", root))
        assertNull(WorkspaceStateStore.absolutize("../escape.kt", root))
        assertNull(WorkspaceStateStore.absolutize("/absolute.kt", root))
        assertEquals(root, WorkspaceStateStore.absolutize("", root))
    }

    @Test
    fun `restorePanes filters missing files and repairs active tab`() {
        val root = rootAbs()
        File(root, "keep.kt").writeText("x")
        File(root, "also.kt").writeText("y")
        val existing = setOf(File(root, "keep.kt").absolutePath, File(root, "also.kt").absolutePath)

        val restored = WorkspaceStateStore.restorePanes(
            panes = listOf(
                PaneSnapshot(
                    tabs = listOf("keep.kt", "gone.kt", "keep.kt", "also.kt"),
                    activeTabId = "gone.kt"
                )
            ),
            workspaceRootAbs = root,
            fileExists = { it in existing }
        )

        assertEquals(1, restored.size)
        assertEquals(
            listOf(File(root, "keep.kt").absolutePath, File(root, "also.kt").absolutePath),
            restored[0].tabs
        )
        // Stored active was dropped -> first surviving tab becomes active.
        assertEquals(File(root, "keep.kt").absolutePath, restored[0].activeTabId)
    }

    @Test
    fun `restorePanes caps at two panes and drops empty panes`() {
        val root = rootAbs()
        File(root, "a.kt").writeText("x")
        val restored = WorkspaceStateStore.restorePanes(
            panes = listOf(
                PaneSnapshot(tabs = listOf("a.kt"), activeTabId = "a.kt"),
                PaneSnapshot(tabs = listOf("missing.kt"), activeTabId = "missing.kt"),
                PaneSnapshot(tabs = listOf("a.kt"), activeTabId = "a.kt")
            ),
            workspaceRootAbs = root,
            fileExists = { File(it).isFile }
        )
        // Only the first two stored panes are considered; the second has no
        // surviving files and is dropped, the third is beyond the cap.
        assertEquals(1, restored.size)
        assertEquals(listOf(File(root, "a.kt").absolutePath), restored[0].tabs)
    }

    @Test
    fun `failed save leaves previous file intact`() {
        val first = store()
        assertTrue(first.saveExplorer(ExplorerSnapshot(treeScrollIndex = 3)))
        val before = stateFile().readText()

        // Point a second store at a path whose parent is a regular file: writes must fail cleanly.
        val blocker = File(tempFolder.root, "blocker").apply { writeText("x") }
        val broken = WorkspaceStateStore(File(blocker, "ui-state.json"), rootAbs())
        assertFalse(broken.saveExplorer(ExplorerSnapshot(treeScrollIndex = 9)))

        assertEquals(before, stateFile().readText())
        assertEquals(3, store().snapshot().treeScrollIndex)
    }
}
