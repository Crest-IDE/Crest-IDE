package com.crestide.ui

import java.util.WeakHashMap

/**
 * Per-surface editor buffer bookkeeping: which paths a surface has loaded, and
 * the single path its buffer currently displays.
 *
 * Plain Kotlin (generic over the surface token) so the lifecycle can be
 * unit-tested without Android. Production uses WebView instances as tokens;
 * weak keys mean a destroyed surface does not leak.
 *
 * Invariant this class exists to protect:
 *
 *   `isShowing(surface, path)` is true only while that surface's JS buffer
 *   still displays [path].
 *
 * The JS side (`CrestEditorAPI.closeFile` / `clearEditor`) empties the buffer
 * and clears its current-file pointer when a tab is closed. Every Kotlin path
 * that issues those calls must therefore also call [onBufferClosed] /
 * [onBufferCleared], and surface destruction must call [onSurfaceCreated] /
 * [reset] bookkeeping off. Skipping the invalidation was the split-tab-close
 * bug: the parked secondary surface still claimed to show the closed file, so
 * reopening the split chose `AdoptionPlan.SyncExistingBuffer`, whose
 * `syncExternalContent` only paints when the JS current file *is* that path —
 * it no longer was, so the pane came up blank while the canonical copy and the
 * file on disk were intact (rotation, which recreates the surface, "healed" it).
 *
 * Threading: all operations are guarded by one lock; callers include the main
 * thread, IO coroutines and JavaBridge threads.
 */
class SurfaceBufferState<S> {

    private val lock = Any()
    private val loadedPathsBySurface = WeakHashMap<S, MutableSet<String>>()
    private val showingPathBySurface = WeakHashMap<S, String>()

    /** A fresh (or destroyed-and-forgotten) surface displays nothing. */
    fun onSurfaceCreated(surface: S) = reset(surface)

    /** Drops all bookkeeping for [surface] (created anew, or destroyed). */
    fun reset(surface: S) {
        synchronized(lock) {
            loadedPathsBySurface.remove(surface)
            showingPathBySurface.remove(surface)
        }
    }

    fun markLoaded(surface: S, path: String) {
        if (path.isEmpty()) return
        synchronized(lock) {
            loadedPathsBySurface.getOrPut(surface) { mutableSetOf() }.add(path)
        }
    }

    fun isLoaded(surface: S, path: String): Boolean {
        if (path.isEmpty()) return false
        return synchronized(lock) { loadedPathsBySurface[surface]?.contains(path) == true }
    }

    /** Records that [surface]'s buffer now displays [path] (a successful mount). */
    fun markShowing(surface: S, path: String) {
        if (path.isEmpty()) return
        synchronized(lock) { showingPathBySurface[surface] = path }
    }

    /** True only while [surface]'s JS buffer still displays [path]. See invariant above. */
    fun isShowing(surface: S, path: String): Boolean {
        if (path.isEmpty()) return false
        return synchronized(lock) { showingPathBySurface[surface] == path }
    }

    fun showingPath(surface: S): String? =
        synchronized(lock) { showingPathBySurface[surface] }

    /**
     * `closeFile(path)` was sent to [surface]: its JS model for [path] is
     * deleted, and if [path] was current the buffer is now empty with no
     * current file. Forget the loaded entry, and forget the showing entry
     * only when it names [path] — closing a background tab must not blank
     * the belief about the file still on screen, nor touch another surface.
     */
    fun onBufferClosed(surface: S, path: String) {
        if (path.isEmpty()) return
        synchronized(lock) {
            loadedPathsBySurface[surface]?.remove(path)
            if (showingPathBySurface[surface] == path) {
                showingPathBySurface.remove(surface)
            }
        }
    }

    /**
     * `renameModel(old, new)` was sent to [surface]: its JS model (and current
     * file, if it was [oldPath]) now lives under [newPath], so the loaded and
     * showing entries follow. Surfaces that did not receive the rename keep
     * their old entries and remount from disk on next open, as before.
     */
    fun onPathRenamed(surface: S, oldPath: String, newPath: String) {
        if (oldPath.isEmpty() || newPath.isEmpty() || oldPath == newPath) return
        synchronized(lock) {
            loadedPathsBySurface[surface]?.let { loaded ->
                if (loaded.remove(oldPath)) loaded.add(newPath)
            }
            if (showingPathBySurface[surface] == oldPath) {
                showingPathBySurface[surface] = newPath
            }
        }
    }

    /**
     * `clearEditor()` was sent to [surface]: unconditionally empties the JS
     * buffer and clears its current file, whichever path it showed. Models
     * already loaded stay in the JS map, so loaded entries are kept; only the
     * showing entry is dropped.
     */
    fun onBufferCleared(surface: S) {
        synchronized(lock) { showingPathBySurface.remove(surface) }
    }
}
