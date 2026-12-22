package com.crestide.workspace

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Per-directory cache for lazily loaded Explorer listings.
 *
 * Guarantees:
 * - Successful listings are memoized per normalized directory path.
 * - Concurrent requests for the same directory share one in-flight load (single-flight).
 * - [getOrLoad] returns `null` when an in-flight result was invalidated while loading
 *   (global [invalidateAll] generation change or targeted [invalidate] / [invalidateDirectoryTree]).
 * - Failed and missing results are returned to callers but not memoized, so a later request retries.
 *
 * The default loader dispatches [WorkspaceManager.listDirectoryChildren] to [Dispatchers.IO].
 */
class WorkspaceDirectoryCache(
    private val listDirectory: suspend (
        directory: File,
        level: Int,
        rootDir: File,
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
) {
    private class InFlightLoad(
        val generation: Long,
        val pathVersion: Long,
        val result: CompletableDeferred<DirectoryListing?> = CompletableDeferred()
    )

    private val lock = Any()
    private val cache = mutableMapOf<String, DirectoryListing.Success>()
    private val inFlight = mutableMapOf<String, InFlightLoad>()
    private val pathVersions = mutableMapOf<String, Long>()
    private var generation = 0L

    /** Current workspace generation; increments on every [invalidateAll]. */
    val currentGeneration: Long
        get() = synchronized(lock) { generation }

    /** Returns the cached successful listing for [directory], if any. */
    fun getCached(directory: File): DirectoryListing.Success? {
        val key = keyOf(directory)
        return synchronized(lock) { cache[key] }
    }

    /**
     * Returns the cached listing for [directory], or loads its immediate children once.
     *
     * Returns `null` if the load was invalidated (stale) before it could be committed.
     */
    suspend fun getOrLoad(
        directory: File,
        level: Int = 0,
        rootDir: File = directory,
        excludePatterns: Map<String, Boolean> = emptyMap(),
        showHiddenFiles: Boolean = false
    ): DirectoryListing? {
        val key = keyOf(directory)
        var cached: DirectoryListing.Success? = null
        var existing: InFlightLoad? = null
        var owned: InFlightLoad? = null

        synchronized(lock) {
            cached = cache[key]
            if (cached == null) {
                existing = inFlight[key]
                if (existing == null) {
                    owned = InFlightLoad(
                        generation = generation,
                        pathVersion = pathVersions[key] ?: 0L
                    ).also { inFlight[key] = it }
                }
            }
        }

        cached?.let { return it }
        val existingLoad = existing
        if (owned == null) {
            return existingLoad!!.result.await()
        }

        val myLoad = owned!!
        var committed = false
        try {
            val listing: DirectoryListing = try {
                listDirectory(directory, level, rootDir, excludePatterns, showHiddenFiles)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DirectoryListing.Failed(e)
            }

            val result: DirectoryListing? = synchronized(lock) {
                val stillValid = generation == myLoad.generation &&
                    (pathVersions[key] ?: 0L) == myLoad.pathVersion
                val committedListing = if (stillValid) {
                    if (listing is DirectoryListing.Success) {
                        cache[key] = listing
                    }
                    listing
                } else {
                    null
                }
                if (inFlight[key] === myLoad) {
                    inFlight.remove(key)
                }
                myLoad.result.complete(committedListing)
                committed = true
                committedListing
            }
            return result
        } finally {
            if (!committed) {
                synchronized(lock) {
                    if (inFlight[key] === myLoad) {
                        inFlight.remove(key)
                    }
                    myLoad.result.complete(null)
                }
            }
        }
    }

    /** Removes the cached listing for [directory] and invalidates any in-flight load for it. */
    fun invalidate(directory: File) {
        invalidateKey(keyOf(directory))
    }

    /** Removes the cached listing for [path] and invalidates any in-flight load for it. */
    fun invalidate(path: String) {
        invalidateKey(keyOf(File(path)))
    }

    /**
     * Removes cached/in-flight listings for [directory] and every descendant directory.
     * Useful after a recursive delete/rename of a directory subtree.
     */
    fun invalidateDirectoryTree(directory: File) {
        val rootKey = keyOf(directory)
        val prefix = if (rootKey.endsWith(File.separator)) rootKey else rootKey + File.separator
        var staleLoads: List<InFlightLoad> = emptyList()

        synchronized(lock) {
            val keys = (cache.keys + inFlight.keys)
                .filter { it == rootKey || it.startsWith(prefix) }
                .toSet()
            keys.forEach { key ->
                cache.remove(key)
                pathVersions[key] = (pathVersions[key] ?: 0L) + 1L
            }
            staleLoads = keys.mapNotNull { inFlight.remove(it) }
        }

        staleLoads.forEach { it.result.complete(null) }
    }

    /**
     * Drops all cached listings, advances the workspace generation and invalidates every
     * in-flight load so late results cannot repopulate the cache.
     */
    fun invalidateAll() {
        var staleLoads: List<InFlightLoad> = emptyList()
        synchronized(lock) {
            generation += 1L
            cache.clear()
            pathVersions.clear()
            staleLoads = inFlight.values.toList()
            inFlight.clear()
        }
        staleLoads.forEach { it.result.complete(null) }
    }

    private fun invalidateKey(key: String) {
        var staleLoad: InFlightLoad? = null
        synchronized(lock) {
            cache.remove(key)
            pathVersions[key] = (pathVersions[key] ?: 0L) + 1L
            staleLoad = inFlight.remove(key)
        }
        staleLoad?.result?.complete(null)
    }

    private fun keyOf(directory: File): String =
        try {
            directory.toPath().toAbsolutePath().normalize().toString()
        } catch (_: Exception) {
            directory.absolutePath
        }
}
