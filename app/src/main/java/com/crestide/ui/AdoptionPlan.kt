package com.crestide.ui

/**
 * What to do when a split pane's surface becomes live (or is adopted from the
 * pre-warm slot).
 *
 * Two different failures were caused by getting this wrong, and both looked like
 * "the secondary editor is blank":
 *
 *  - Mounting a file into a surface that is *not* showing it, without remounting,
 *    left the pane with an empty buffer.
 *  - Blindly remounting a surface that already shows the file replaced its live
 *    buffer with the canonical copy, throwing away the caret/undo state and any
 *    edit that had not been broadcast yet.
 */
object AdoptionPlan {

    sealed interface Step {
        /** Nothing to show (the pane has no active tab). */
        data object Nothing : Step

        /** The surface already shows the file: align it with the canonical copy. */
        data object SyncExistingBuffer : Step

        /** The surface shows something else (or nothing): mount the file properly. */
        data object OpenFile : Step
    }

    /**
     * Whether a surface that is *becoming* the live split pane has to mount its file.
     *
     * A re-created surface has an empty buffer but its pane still remembers the tab,
     * so "the pane has this file" is not enough: the decision belongs to the surface.
     * Remounting a surface that already shows the file resets its buffer, while not
     * mounting one that was re-created leaves the pane blank.
     */
    fun mustMountOnActivation(path: String, surfaceShowsPath: Boolean): Boolean =
        path.isNotEmpty() && !surfaceShowsPath

    fun plan(path: String, isBufferShowing: Boolean, hasCanonicalContent: Boolean): Step = when {
        path.isEmpty() -> Step.Nothing
        isBufferShowing && hasCanonicalContent -> Step.SyncExistingBuffer
        else -> Step.OpenFile
    }
}
