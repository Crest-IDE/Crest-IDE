package com.crestide.ui

/**
 * Decides whether an editor reported content that must not be treated as an edit.
 *
 * The WebViews in the split layout can answer "empty" before their buffer is mounted
 * (a freshly created or just adopted surface). Such an answer is not an edit: saving
 * it truncates the file, and broadcasting it blanks the other pane and poisons the
 * canonical copy that later reopens restore from.
 *
 * Plain Kotlin so the rule can be unit-tested without Android.
 */
object EmptyBufferGuard {

    /**
     * @param content what the editor reported.
     * @param tabModified whether the tab is known to have unsaved edits (a user can
     *   legitimately empty a modified file).
     * @param canonicalContent the canonical copy held for this path, if any.
     * @param onDiskLength size of the file on disk, if it exists.
     */
    fun isStaleEmpty(
        content: String,
        tabModified: Boolean,
        canonicalContent: String?,
        onDiskLength: Long?
    ): Boolean {
        if (content.isNotEmpty()) return false
        // A modified tab may really be empty: the user deleted everything.
        if (tabModified) return false
        if (!canonicalContent.isNullOrEmpty()) return true
        return onDiskLength != null && onDiskLength > 0L
    }

    /**
     * Whether content reported by an editor surface must be rejected instead
     * of being accepted as an edit (canonical update, broadcast, or save) for
     * [content]'s path.
     *
     * Origin and readiness gate the edit, not the emptiness of the string:
     * only a surface that signalled editor readiness *and* is recorded as
     * currently displaying this path may report its buffer. That rejects, in
     * particular:
     *
     *  - a booting/uninitialized surface answering with its empty initial
     *    buffer, and
     *  - a surface whose buffer was just closed/cleared by a tab close
     *    (`SurfaceBufferState.onBufferClosed`): its JS buffer is empty and
     *    its current-file pointer is gone, so what it reports is not an edit
     *    to this path at all — even if that close spuriously flipped the
     *    tab's modified flag, which [isStaleEmpty] alone would trust.
     *
     * A legitimately empty file still passes: a ready surface showing it
     * reports "" with an empty canonical copy and a zero-length file, which
     * is neither untrusted nor stale. A user who deleted everything in a
     * modified tab likewise passes via [isStaleEmpty].
     */
    fun isUntrustedReport(
        content: String,
        surfaceReady: Boolean,
        surfaceShowsPath: Boolean,
        tabModified: Boolean,
        canonicalContent: String?,
        onDiskLength: Long?
    ): Boolean {
        if (!surfaceReady || !surfaceShowsPath) return true
        return isStaleEmpty(content, tabModified, canonicalContent, onDiskLength)
    }
}
