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
}
