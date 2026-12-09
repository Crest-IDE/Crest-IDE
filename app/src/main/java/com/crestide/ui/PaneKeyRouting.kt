package com.crestide.ui

/**
 * Which pane an editor command must be delivered to.
 *
 * The rule that kept regressing: a command belongs to the *focused* pane only. If
 * that pane's surface is not available yet, the command must be dropped — falling
 * back to another pane (pane 0) sent keystrokes into the wrong editor, which is why
 * arrow keys in the secondary pane moved the primary pane's cursor.
 */
object PaneKeyRouting {

    /**
     * @param activePaneId the pane the user is editing in.
     * @param surfaceFor resolves a pane's editor surface, or null when it has none.
     */
    fun <T> target(activePaneId: Int, surfaceFor: (Int) -> T?): T? = surfaceFor(activePaneId)
}
