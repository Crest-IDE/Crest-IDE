package com.crestide.workspace

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

/**
 * Per-directory cache for lazily loaded Explorer listings.
 *
 * Guarantees:
 * - Successful listings are memoized per directory *and* listing parameters. The
 *   cache key is structured ([CacheKey]): normalized directory path, `level`,
 *   normalized `rootDir`, a snapshot copy of `excludePatterns`, and
 *   `showHiddenFiles`. Requests that differ in any of these never silently share a
 *   cached or in-flight result; requests with equal parameters (including an
 *   omitted `rootDir` vs. explicitly passing the directory itself) do share.
 * - Concurrent requests with the same key share one in-flight load (single-flight).
 *   The load runs in this cache's own scope ([scope]), never in a caller's
 *   coroutine: every caller is only a waiter on the shared result, so cancelling
 *   the first (or any) caller does not abort the load for the others.
 * - [getOrLoad] returns `null` when an in-flight result was invalidated while
 *   loading (global [invalidateAll] generation change, targeted [invalidate] /
 *   [invalidateDirectoryTree], or [close]).
 * - Failed and missing results are returned to callers but not memoized, so a later request retries.
 * - Waiters are never left suspended: every completion path — loader success or
 *   failure, loader cancellation, invalidation, and [close] — completes the shared
 *   deferred. Deferreds are always completed outside [lock].
 * - Stale results are discarded by in-flight identity: a finishing load only
 *   commits if its entry is still the registered one for its key. No per-path
 *   version ledger is kept, so invalidation state cannot grow without bound.
 *
 * Symlink aliases (F5): cache keys use the normalized absolute path only;
 * symlinks are intentionally not resolved, so e.g. `<link>/src` and `<real>/src`
 * are distinct entries and invalidating one alias does not invalidate the other.
 * Resolving canonical paths per call would add a filesystem hit to every lookup;
 * callers should consistently use paths derived from the same workspace root.
 * (Side note: [WorkspaceManager.listDirectoryChildren]'s heavy-root comparison
 * does use canonical paths, but that is a once-per-listing check, not a cache key.)
 *
 * Lifecycle: call [close] when the owning workspace/ViewModel goes away. [close]
 * drops all entries, completes every in-flight waiter with `null` (even if the
 * loader ignores cancellation), cancels the shared scope, and makes later
 * [getOrLoad] calls return `null` immediately. [close] is idempotent.
 *
 * The default loader dispatches [WorkspaceManager.listDirectoryChildren] to [Dispatchers.IO].
 */
class WorkspaceDirectoryCache(
    private val listDirectory: suspend (
        directory: File,
        level: Int,
        rootDir: File?,
        excludePatterns: Map<String, Boolean>,
        showHiddenFiles: Boolean
    ) -> DirectoryListing = { directory, level, rootDir, excludePatterns, showHiddenFiles ->
        withContext(Dispatchers.IO) {
            WorkspaceManager.listDirectoryChildren(
                directory = directory,
                level = level,
                rootDir = rootDir,
                excludePatterns = excludePatterns,
                showHiddenFiles = showHiddenFiles
            )
        }
    }
) : Closeable {

    /** Structured cache key: path alone is not enough, parameters shape the result. */
    private data class CacheKey(
        val directory: String,
        val level: Int,
        val rootDir: String,
        val excludePatterns: Map<String, Boolean>,
        val showHiddenFiles: Boolean
    )

    private class InFlightLoad(
        val key: CacheKey,
        val generation: Long,
        val result: CompletableDeferred<DirectoryListing?> = CompletableDeferred()
    ) {
        var job: Job? = null
    }

    private val lock = Any()
    private val cache = mutableMapOf<CacheKey, DirectoryListing.Success>()
    private val inFlight = mutableMapOf<CacheKey, InFlightLoad>()
    private var generation = 0L
    private var closed = false

    /**
     * Cache-owned scope for shared loads. Supervisor: one failing/cancelled load
     * must not tear down loads for other directories. IO: loaders do disk work and
     * the default loader already hops to IO; custom loaders should stay
     * cooperative (suspending) so [close] cancellation is prompt.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Current workspace generation; increments on every [invalidateAll] (and [close]). */
    val currentGeneration: Long
        get() = synchronized(lock) { generation }

    /** Whether [close] has been called. After that, [getOrLoad] always returns `null`. */
    val isClosed: Boolean
        get() = synchronized(lock) { closed }

    /**
     * Returns the cached successful listing for [directory] with the given listing
     * parameters, if any. Defaults match [getOrLoad]'s defaults, so for a directory
     * loaded with defaults `getCached(directory)` keeps its original meaning.
     */
    fun getCached(
        directory: File,
        level: Int = 0,
        rootDir: File? = null,
        excludePatterns: Map<String, Boolean> = emptyMap(),
        showHiddenFiles: Boolean = false
    ): DirectoryListing.Success? {
        val key = cacheKeyOf(directory, level, rootDir, excludePatterns, showHiddenFiles)
        return synchronized(lock) { cache[key] }
    }

    /**
     * Returns the cached listing for [directory] with the given parameters, or
     * loads its immediate children once (shared with concurrent callers using the
     * same parameters). Cancelling the calling coroutine cancels only this caller's
     * wait, never the shared load.
     *
     * Returns `null` if the load was invalidated (stale) before it could be
     * committed, if this cache is closed, or if the shared load was cancelled.
     */
    suspend fun getOrLoad(
        directory: File,
        level: Int = 0,
        rootDir: File? = null,
        excludePatterns: Map<String, Boolean> = emptyMap(),
        showHiddenFiles: Boolean = false
    ): DirectoryListing? {
        val patternsSnapshot = excludePatterns.toMap()
        val key = cacheKeyOf(directory, level, rootDir, patternsSnapshot, showHiddenFiles)
        var cached: DirectoryListing.Success? = null
        var load: InFlightLoad? = null
        var loadToStart: InFlightLoad? = null

        synchronized(lock) {
            if (closed) return null
            cached = cache[key]
            if (cached == null) {
                load = inFlight[key]
                if (load == null) {
                    loadToStart = InFlightLoad(key = key, generation = generation)
                        .also { inFlight[key] = it }
                    load = loadToStart
                }
            }
        }

        cached?.let { return it }
        val awaitedLoad = load!!
        loadToStart?.let {
            startLoad(it, directory, level, rootDir, patternsSnapshot, showHiddenFiles)
        }
        return awaitedLoad.result.await()
    }

    /**
     * Removes every cached/in-flight listing variant for [directory] (all listing
     * parameters) and completes any in-flight waiters with `null`. A load already
     * running for the directory finishes in the background but is discarded.
     */
    fun invalidate(directory: File) {
        invalidatePath(keyOf(directory))
    }

    /** Removes every cached/in-flight listing variant for [path]. See [invalidate]. */
    fun invalidate(path: String) {
        invalidatePath(keyOf(File(path)))
    }

    /**
     * Removes cached/in-flight listings for [directory] (all parameter variants)
     * and every descendant directory. Useful after a recursive delete/rename of a
     * directory subtree. Sibling directories are kept.
     */
    fun invalidateDirectoryTree(directory: File) {
        val rootKey = keyOf(directory)
        val prefix = if (rootKey.endsWith(File.separator)) rootKey else rootKey + File.separator
        val staleLoads = synchronized(lock) {
            val keys = (cache.keys + inFlight.keys)
                .filter { it.directory == rootKey || it.directory.startsWith(prefix) }
                .toSet()
            keys.forEach { cache.remove(it) }
            keys.mapNotNull { inFlight.remove(it) }
        }
        staleLoads.forEach { it.result.complete(null) }
    }

    /**
     * Drops all cached listings, advances the workspace generation and invalidates
     * every in-flight load so late results cannot repopulate the cache. Waiters are
     * completed with `null`; the cache stays usable for new loads.
     */
    fun invalidateAll() {
        val staleLoads = synchronized(lock) {
            generation += 1L
            cache.clear()
            val stale = inFlight.values.toList()
            inFlight.clear()
            stale
        }
        staleLoads.forEach { it.result.complete(null) }
    }

    /**
     * Shuts the cache down: drops all entries, completes all in-flight waiters
     * with `null`, and cancels the shared scope. Idempotent; later [getOrLoad]
     * calls return `null` immediately instead of suspending forever.
     */
    override fun close() {
        val staleLoads = synchronized(lock) {
            if (closed) return
            closed = true
            generation += 1L
            cache.clear()
            val stale = inFlight.values.toList()
            inFlight.clear()
            stale
        }
        // Complete waiters before cancelling the scope so that even a loader that
        // ignores cancellation cannot leave a waiter suspended.
        staleLoads.forEach { it.result.complete(null) }
        scope.cancel()
    }

    private fun startLoad(
        load: InFlightLoad,
        directory: File,
        level: Int,
        rootDir: File?,
        excludePatterns: Map<String, Boolean>,
        showHiddenFiles: Boolean
    ) {
        val job = scope.launch {
            try {
                val listing = try {
                    listDirectory(directory, level, rootDir, excludePatterns, showHiddenFiles)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DirectoryListing.Failed(e)
                }
                finishLoad(load, listing)
            } catch (e: CancellationException) {
                finishCancelled(load)
                throw e
            }
        }
        load.job = job
        // Safety net: if this job is cancelled before its body ever runs (e.g. the
        // scope is cancelled between registration and launch), the body cannot
        // complete the deferred — do it here instead. No-op when the body already
        // finished normally (the entry is no longer registered then).
        job.invokeOnCompletion { finishCancelled(load) }
    }

    /** Commits [listing] if [load] is still the current entry for its key, then completes its waiters. */
    private fun finishLoad(load: InFlightLoad, listing: DirectoryListing) {
        val committed: DirectoryListing? = synchronized(lock) {
            val stillCurrent = !closed &&
                generation == load.generation &&
                inFlight[load.key] === load
            if (!stillCurrent) {
                null
            } else {
                if (listing is DirectoryListing.Success) {
                    cache[load.key] = listing
                }
                inFlight.remove(load.key)
                listing
            }
        }
        // Outside the lock, and a no-op if an invalidation already completed it.
        load.result.complete(committed)
    }

    /** Completes [load]'s waiters with `null` if it is still the registered entry. */
    private fun finishCancelled(load: InFlightLoad) {
        val removed = synchronized(lock) {
            if (inFlight[load.key] === load) {
                inFlight.remove(load.key)
                true
            } else {
                false
            }
        }
        if (removed) {
            load.result.complete(null)
        }
    }

    private fun invalidatePath(directoryKey: String) {
        val staleLoads = synchronized(lock) {
            val keys = (cache.keys + inFlight.keys)
                .filter { it.directory == directoryKey }
                .toSet()
            keys.forEach { cache.remove(it) }
            keys.mapNotNull { inFlight.remove(it) }
        }
        staleLoads.forEach { it.result.complete(null) }
    }

    private fun cacheKeyOf(
        directory: File,
        level: Int,
        rootDir: File?,
        excludePatterns: Map<String, Boolean>,
        showHiddenFiles: Boolean
    ): CacheKey = CacheKey(
        directory = keyOf(directory),
        level = level,
        rootDir = keyOf(rootDir ?: directory),
        excludePatterns = excludePatterns.toMap(),
        showHiddenFiles = showHiddenFiles
    )

    /**
     * Normalized absolute path as the key directory. Symlinks are deliberately not
     * resolved (see class KDoc): `.`/`..` segments are normalized away, aliases are not.
     */
    private fun keyOf(directory: File): String =
        try {
            directory.toPath().toAbsolutePath().normalize().toString()
        } catch (_: Exception) {
            directory.absolutePath
        }
}
