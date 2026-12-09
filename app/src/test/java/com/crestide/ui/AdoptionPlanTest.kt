package com.crestide.ui

import com.crestide.ui.AdoptionPlan.Step
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for split-pane adoption (reopen split, tab close, theme push).
 *
 * The failure these pin down: a surface that is forced to re-mount a file it already
 * shows loses its live buffer, while a surface that is *not* re-mounted keeps an
 * empty one. Both looked like a blank secondary editor.
 */
class AdoptionPlanTest {

    @Test
    fun `an activated surface that shows another file must mount its own`() {
        // The reopened-split blank pane: the surface exists but never mounted the
        // pane's tab, so "the pane has a tab" alone would skip the mount.
        assertEquals(true, AdoptionPlan.mustMountOnActivation("/w/a.py", surfaceShowsPath = false))
    }

    @Test
    fun `an activated surface already showing the file must not remount`() {
        // Remounting resets the buffer: caret, selection and undo history.
        assertEquals(false, AdoptionPlan.mustMountOnActivation("/w/a.py", surfaceShowsPath = true))
    }

    @Test
    fun `an empty pane never mounts`() {
        assertEquals(false, AdoptionPlan.mustMountOnActivation("", surfaceShowsPath = false))
    }

    @Test
    fun `a pane with no active tab mounts nothing`() {
        assertEquals(
            Step.Nothing,
            AdoptionPlan.plan(path = "", isBufferShowing = false, hasCanonicalContent = false)
        )
    }

    @Test
    fun `a surface already showing the file is only synced`() {
        // This is the case that must not call openFile: it would reset the buffer
        // (caret, selection and undo history) of a live editor.
        assertEquals(
            Step.SyncExistingBuffer,
            AdoptionPlan.plan(path = "/w/a.py", isBufferShowing = true, hasCanonicalContent = true)
        )
    }

    @Test
    fun `a surface showing another file is mounted properly`() {
        assertEquals(
            Step.OpenFile,
            AdoptionPlan.plan(path = "/w/a.py", isBufferShowing = false, hasCanonicalContent = true)
        )
    }

    @Test
    fun `a surface with no canonical copy yet still mounts the file`() {
        // Freshly reopened split: the canonical map has been pruned, so there is
        // nothing to sync with and the file must be read from disk.
        assertEquals(
            Step.OpenFile,
            AdoptionPlan.plan(path = "/w/a.py", isBufferShowing = true, hasCanonicalContent = false)
        )
    }
}
