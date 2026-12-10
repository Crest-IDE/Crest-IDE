package com.crestide.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the split-tab-close data-loss bug.
 *
 * Reproduction: open a file, split (the secondary pane is seeded with the
 * same file), close the secondary pane's tab with its close icon, reopen
 * split — the secondary editor came up blank (one empty line) until rotation
 * recreated its WebView.
 *
 * Root cause these pin down: the JS `closeFile` empties the closing surface's
 * buffer and clears its current-file pointer, but Kotlin still believed the
 * surface showed that path. Reopening therefore chose
 * `AdoptionPlan.SyncExistingBuffer`, and JS `syncExternalContent` only paints
 * when its current file is that path — it no longer was — so canonical
 * content was stored into a model map that was never displayed. The separate
 * split-close button never calls `closeFile`, which is why it kept working.
 *
 * Surfaces are plain string tokens here; the tracker is generic and
 * production keys it by WebView instance.
 */
class SurfaceBufferStateTest {

    private fun showing(tracker: SurfaceBufferState<String>, surface: String, path: String) {
        tracker.markLoaded(surface, path)
        tracker.markShowing(surface, path)
    }

    @Test
    fun `closing the secondary tab icon invalidates only that surface`() {
        // Pane 0 and the seeded secondary pane both display file A.
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane0", "/w/a.py")
        showing(tracker, "pane1", "/w/a.py")

        // Tab close icon on pane 1 -> closeTab -> closeFile(pane1 surface)
        // -> onBufferClosed. The JS buffer is now empty with no current file.
        tracker.onBufferClosed("pane1", "/w/a.py")

        // Reopening split must remount (openFile), not sync into the void.
        assertFalse(tracker.isShowing("pane1", "/w/a.py"))
        assertFalse(tracker.isLoaded("pane1", "/w/a.py"))
        assertTrue(
            AdoptionPlan.mustMountOnActivation("/w/a.py", tracker.isShowing("pane1", "/w/a.py"))
        )
        assertEquals(
            AdoptionPlan.Step.OpenFile,
            AdoptionPlan.plan(
                path = "/w/a.py",
                isBufferShowing = tracker.isShowing("pane1", "/w/a.py"),
                hasCanonicalContent = true
            )
        )

        // The other pane's live buffer belief is untouched.
        assertTrue(tracker.isShowing("pane0", "/w/a.py"))
        assertTrue(tracker.isLoaded("pane0", "/w/a.py"))
    }

    @Test
    fun `the separate split close button leaves the buffer intact so reopen syncs`() {
        // Contrast case that always worked: collapsing via the split-close
        // button flushes to canonical and parks the surface without
        // closeFile, so its JS buffer still displays the file on reopen.
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane1", "/w/a.py")

        assertFalse(
            AdoptionPlan.mustMountOnActivation("/w/a.py", tracker.isShowing("pane1", "/w/a.py"))
        )
        assertEquals(
            AdoptionPlan.Step.SyncExistingBuffer,
            AdoptionPlan.plan(
                path = "/w/a.py",
                isBufferShowing = tracker.isShowing("pane1", "/w/a.py"),
                hasCanonicalContent = true
            )
        )
    }

    @Test
    fun `closing and reopening split repeatedly remounts after every tab close`() {
        val tracker = SurfaceBufferState<String>()
        repeat(3) {
            // Reopen (or first open): mount the file into the surface.
            showing(tracker, "pane1", "/w/a.py")
            assertTrue(tracker.isShowing("pane1", "/w/a.py"))

            // Close via the tab icon, then reopen: must remount again,
            // never sync into the emptied buffer.
            tracker.onBufferClosed("pane1", "/w/a.py")
            assertFalse(tracker.isShowing("pane1", "/w/a.py"))
            assertTrue(
                AdoptionPlan.mustMountOnActivation("/w/a.py", tracker.isShowing("pane1", "/w/a.py"))
            )
        }
    }

    @Test
    fun `closing a background tab does not blank the file still on screen`() {
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane1", "/w/a.py")
        showing(tracker, "pane1", "/w/b.py")

        // Close the inactive A tab while B stays displayed.
        tracker.onBufferClosed("pane1", "/w/a.py")

        assertTrue(tracker.isShowing("pane1", "/w/b.py"))
        assertTrue(tracker.isLoaded("pane1", "/w/b.py"))
        assertFalse(tracker.isLoaded("pane1", "/w/a.py"))
    }

    @Test
    fun `closing one pane leaves the other pane active and intact`() {
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane0", "/w/a.js")
        showing(tracker, "pane1", "/w/b.py")

        tracker.onBufferClosed("pane1", "/w/b.py")

        assertFalse(tracker.isShowing("pane1", "/w/b.py"))
        assertTrue(tracker.isShowing("pane0", "/w/a.js"))
        assertTrue(tracker.isLoaded("pane0", "/w/a.js"))
    }

    @Test
    fun `discarding a tab with unsaved edits requires a remount on reopen`() {
        // Modified tab closed via "Don't Save": closeFile discards the JS
        // model. Nothing from that surface may be treated as still showing
        // (or loaded) afterwards; reopening mounts canonical/disk content.
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane1", "/w/b.py")

        tracker.onBufferClosed("pane1", "/w/b.py")

        assertFalse(tracker.isShowing("pane1", "/w/b.py"))
        assertFalse(tracker.isLoaded("pane1", "/w/b.py"))
        assertTrue(
            AdoptionPlan.mustMountOnActivation("/w/b.py", tracker.isShowing("pane1", "/w/b.py"))
        )

        // The same file still open (with its unsaved edits) in pane 0 is
        // unaffected by pane 1's discard.
        showing(tracker, "pane0", "/w/b.py")
        tracker.onBufferClosed("pane1", "/w/b.py")
        assertTrue(tracker.isShowing("pane0", "/w/b.py"))
    }

    @Test
    fun `a fresh surface shows nothing, including a legitimately empty file after mount`() {
        val tracker = SurfaceBufferState<String>()

        // Uninitialized surface: no mount may be skipped on its behalf.
        tracker.onSurfaceCreated("fresh")
        assertFalse(tracker.isShowing("fresh", "/w/empty.txt"))
        assertTrue(
            AdoptionPlan.mustMountOnActivation("/w/empty.txt", tracker.isShowing("fresh", "/w/empty.txt"))
        )

        // Once the (empty) file is mounted, the surface does show it:
        // emptiness of content is not absence of a buffer.
        showing(tracker, "fresh", "/w/empty.txt")
        assertTrue(tracker.isShowing("fresh", "/w/empty.txt"))
        assertFalse(
            AdoptionPlan.mustMountOnActivation("/w/empty.txt", tracker.isShowing("fresh", "/w/empty.txt"))
        )
    }

    @Test
    fun `rotation after closing and reopening a secondary tab mounts into the new surface`() {
        // Rotation destroys every surface and creates new instances (the
        // ViewModel and canonical copy survive). The new surface must mount
        // from canonical/disk — previously this is what "healed" the blank
        // pane, and it must keep working now by construction, not by accident.
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane1-old", "/w/a.py")
        tracker.onBufferClosed("pane1-old", "/w/a.py") // tab-icon close
        tracker.reset("pane1-old") // destroyed on rotation

        tracker.onSurfaceCreated("pane1-new")
        assertFalse(tracker.isShowing("pane1-new", "/w/a.py"))
        assertFalse(tracker.isLoaded("pane1-new", "/w/a.py"))
        assertEquals(
            AdoptionPlan.Step.OpenFile,
            AdoptionPlan.plan(
                path = "/w/a.py",
                isBufferShowing = tracker.isShowing("pane1-new", "/w/a.py"),
                hasCanonicalContent = true
            )
        )

        // Reopened, remounted, then rotated again: same guarantee.
        showing(tracker, "pane1-new", "/w/a.py")
        tracker.reset("pane1-new")
        tracker.onSurfaceCreated("pane1-newest")
        assertTrue(
            AdoptionPlan.mustMountOnActivation(
                "/w/a.py",
                tracker.isShowing("pane1-newest", "/w/a.py")
            )
        )
    }

    @Test
    fun `clearing the editor drops the showing entry but keeps loaded models`() {
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane0", "/w/a.py")

        tracker.onBufferCleared("pane0")

        assertFalse(tracker.isShowing("pane0", "/w/a.py"))
        // clearEditor does not delete JS models, so a later openFile(null)
        // for a loaded path can still restore it without a disk read.
        assertTrue(tracker.isLoaded("pane0", "/w/a.py"))
    }

    @Test
    fun `a recreated surface drops stale loaded and showing entries`() {
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "surface", "/w/a.py")

        tracker.onSurfaceCreated("surface")

        assertFalse(tracker.isShowing("surface", "/w/a.py"))
        assertFalse(tracker.isLoaded("surface", "/w/a.py"))
    }

    @Test
    fun `rename follows the showing entry of the renamed surface`() {
        val tracker = SurfaceBufferState<String>()
        showing(tracker, "pane0", "/w/old.py")
        showing(tracker, "pane1", "/w/other.py")

        tracker.onPathRenamed("pane0", "/w/old.py", "/w/new.py")

        assertTrue(tracker.isShowing("pane0", "/w/new.py"))
        assertFalse(tracker.isShowing("pane0", "/w/old.py"))
        assertTrue(tracker.isLoaded("pane0", "/w/new.py"))
        // A surface that did not receive renameModel is untouched.
        assertTrue(tracker.isShowing("pane1", "/w/other.py"))
    }
}
