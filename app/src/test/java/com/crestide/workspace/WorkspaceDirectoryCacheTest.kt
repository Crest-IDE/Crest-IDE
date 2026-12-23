package com.crestide.workspace

import com.crestide.ui.components.FileTreeItem
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class WorkspaceDirectoryCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `getOrLoad caches successful listings and reuses them`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                DirectoryListing.Success(listOf(item("a.kt")))
            }

            val first = cache.getOrLoad(directory)
            val second = cache.getOrLoad(directory)

            assertTrue(first is DirectoryListing.Success)
            assertEquals(first, second)
            assertEquals(1, loadCount)
            assertEquals(first, cache.getCached(directory))
        }
    }

    @Test
    fun `getOrLoad does not cache Missing or Failed results`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            var calls = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                calls++
                when (calls) {
                    1 -> DirectoryListing.Missing
                    2 -> DirectoryListing.Failed(IOException("Permission denied"))
                    else -> DirectoryListing.Success(listOf(item("ok.kt")))
                }
            }

            val missing = cache.getOrLoad(directory)
            assertTrue(missing is DirectoryListing.Missing)
            assertNull(cache.getCached(directory))

            val failed = cache.getOrLoad(directory)
            assertTrue(failed is DirectoryListing.Failed)
            assertNull(cache.getCached(directory))

            val success = cache.getOrLoad(directory)
            assertTrue(success is DirectoryListing.Success)
            assertNotNull(cache.getCached(directory))

            val cached = cache.getOrLoad(directory)
            assertEquals(success, cached)
            assertEquals(3, calls)
        }
    }

    @Test
    fun `concurrent requests for the same directory share a single in-flight load`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                started.complete(Unit)
                gate.await()
                DirectoryListing.Success(listOf(item("a.kt")))
            }

            val first = async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad(directory) }
            started.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad(directory) }

            gate.complete(Unit)
            val firstResult = first.await()
            val secondResult = second.await()

            assertTrue(firstResult is DirectoryListing.Success)
            assertEquals(firstResult, secondResult)
            assertEquals(1, loadCount)
        }
    }

    @Test
    fun `invalidateAll discards an in-flight result and bumps generation`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                if (loadCount == 1) {
                    started.complete(Unit)
                    gate.await()
                    DirectoryListing.Success(listOf(item("stale.kt")))
                } else {
                    DirectoryListing.Success(listOf(item("fresh.kt")))
                }
            }

            val generationBefore = cache.currentGeneration
            val load = async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad(directory) }
            started.await()

            cache.invalidateAll()
            assertTrue(cache.currentGeneration > generationBefore)
            gate.complete(Unit)

            assertNull(load.await())
            assertNull(cache.getCached(directory))

            val fresh = cache.getOrLoad(directory)
            assertTrue(fresh is DirectoryListing.Success)
            assertEquals(
                listOf("fresh.kt"),
                (fresh as DirectoryListing.Success).items.map { it.name }
            )
            assertEquals(2, loadCount)
        }
    }

    @Test
    fun `invalidate removes cached listing and forces reload`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                DirectoryListing.Success(listOf(item("v$loadCount.kt")))
            }

            val first = cache.getOrLoad(directory)
            assertTrue(first is DirectoryListing.Success)
            assertEquals("v1.kt", (first as DirectoryListing.Success).items.single().name)

            cache.invalidate(directory)
            assertNull(cache.getCached(directory))

            val second = cache.getOrLoad(directory)
            assertTrue(second is DirectoryListing.Success)
            assertEquals("v2.kt", (second as DirectoryListing.Success).items.single().name)
            assertEquals(2, loadCount)
        }
    }

    @Test
    fun `invalidate discards an in-flight load for that directory`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                if (loadCount == 1) {
                    started.complete(Unit)
                    gate.await()
                    DirectoryListing.Success(listOf(item("stale.kt")))
                } else {
                    DirectoryListing.Success(listOf(item("fresh.kt")))
                }
            }

            val load = async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad(directory) }
            started.await()

            cache.invalidate(directory)
            gate.complete(Unit)

            assertNull(load.await())
            assertNull(cache.getCached(directory))

            val fresh = cache.getOrLoad(directory)
            assertTrue(fresh is DirectoryListing.Success)
            assertEquals(
                listOf("fresh.kt"),
                (fresh as DirectoryListing.Success).items.map { it.name }
            )
            assertEquals(2, loadCount)
        }
    }

    @Test
    fun `invalidateDirectoryTree removes descendants and keeps siblings`() = runBlocking {
        withTimeout(5_000) {
            val root = File("/virtual/root")
            val child = File(root, "child")
            val grandchild = File(child, "grand")
            val sibling = File(root, "sibling")
            val cache = WorkspaceDirectoryCache { directory, _, _, _, _ ->
                DirectoryListing.Success(listOf(item(directory.name)))
            }

            listOf(root, child, grandchild, sibling).forEach { directory ->
                assertTrue(cache.getOrLoad(directory) is DirectoryListing.Success)
            }

            cache.invalidateDirectoryTree(child)

            assertNotNull(cache.getCached(root))
            assertNotNull(cache.getCached(sibling))
            assertNull(cache.getCached(child))
            assertNull(cache.getCached(grandchild))
        }
    }

    @Test
    fun `cancelling the first caller does not abort the shared load for other waiters`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/cancel-owner")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                started.complete(Unit)
                gate.await()
                DirectoryListing.Success(listOf(item("shared.kt")))
            }

            val owner = launch(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }
            started.await()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }

            owner.cancelAndJoin()

            // The shared load lives in the cache-owned scope, so the waiter is
            // still suspended on it and goes on to receive the real result.
            assertTrue(waiter.isActive)
            gate.complete(Unit)
            val result = waiter.await()
            assertTrue(result is DirectoryListing.Success)
            assertEquals(result, cache.getCached(directory))
            assertEquals(1, loadCount)
            cache.close()
        }
    }

    @Test
    fun `cancelling a waiter does not abort the shared load`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/cancel-waiter")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                started.complete(Unit)
                gate.await()
                DirectoryListing.Success(listOf(item("shared.kt")))
            }

            val owner = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }
            started.await()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }

            waiter.cancelAndJoin()

            assertTrue(owner.isActive)
            gate.complete(Unit)
            val result = owner.await()
            assertTrue(result is DirectoryListing.Success)
            assertEquals(result, cache.getCached(directory))
            assertEquals(1, loadCount)
            cache.close()
        }
    }

    @Test
    fun `new callers can join a shared load after the first caller cancels`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/cancel-then-join")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                started.complete(Unit)
                gate.await()
                DirectoryListing.Success(listOf(item("late.kt")))
            }

            val owner = launch(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }
            started.await()
            owner.cancelAndJoin()

            val late = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }
            gate.complete(Unit)

            val result = late.await()
            assertTrue(result is DirectoryListing.Success)
            assertEquals(result, cache.getCached(directory))
            assertEquals(1, loadCount)
            cache.close()
        }
    }

    @Test
    fun `close completes in-flight waiters with null and rejects new callers`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/close")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                started.complete(Unit)
                gate.await()
                DirectoryListing.Success(listOf(item("never.kt")))
            }

            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }
            started.await()

            cache.close()

            assertTrue(cache.isClosed)
            assertNull(waiter.await())
            assertNull(cache.getCached(directory))
            // New callers after shutdown return null promptly instead of suspending.
            assertNull(cache.getOrLoad(directory))
            // Idempotent: a second close must not throw or hang.
            cache.close()
            gate.complete(Unit)
            assertEquals(1, loadCount)
        }
    }

    @Test
    fun `requests with different levels do not share cached listings`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, level, _, _, _ ->
                loadCount++
                DirectoryListing.Success(listOf(item("level-$level.kt", level = level)))
            }

            val levelZero = cache.getOrLoad(directory, level = 0)
            assertEquals(levelZero, cache.getOrLoad(directory, level = 0))
            assertEquals(1, loadCount)

            val levelTwo = cache.getOrLoad(directory, level = 2)
            assertEquals(2, loadCount)
            assertTrue(levelZero is DirectoryListing.Success)
            assertTrue(levelTwo is DirectoryListing.Success)
            assertEquals(0, (levelZero as DirectoryListing.Success).items.single().level)
            assertEquals(2, (levelTwo as DirectoryListing.Success).items.single().level)

            assertEquals(levelZero, cache.getCached(directory, level = 0))
            assertEquals(levelTwo, cache.getCached(directory, level = 2))
            assertNull(cache.getCached(directory, level = 1))
            cache.close()
        }
    }

    @Test
    fun `requests with different showHiddenFiles do not share cached listings`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, showHiddenFiles ->
                loadCount++
                DirectoryListing.Success(
                    listOf(item(if (showHiddenFiles) ".hidden.kt" else "visible.kt"))
                )
            }

            val hiddenOff = cache.getOrLoad(directory, showHiddenFiles = false)
            val hiddenOn = cache.getOrLoad(directory, showHiddenFiles = true)

            assertEquals(2, loadCount)
            assertEquals(
                "visible.kt",
                (hiddenOff as DirectoryListing.Success).items.single().name
            )
            assertEquals(
                ".hidden.kt",
                (hiddenOn as DirectoryListing.Success).items.single().name
            )
            assertEquals(hiddenOff, cache.getCached(directory, showHiddenFiles = false))
            assertEquals(hiddenOn, cache.getCached(directory, showHiddenFiles = true))
            cache.close()
        }
    }

    @Test
    fun `requests with different excludePatterns do not share cached listings`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, excludePatterns, _ ->
                loadCount++
                DirectoryListing.Success(
                    listOf(item(excludePatterns.keys.sorted().joinToString(",")))
                )
            }

            val mutablePatterns = mutableMapOf("*.log" to true)
            val logOnly = cache.getOrLoad(directory, excludePatterns = mutablePatterns)
            assertEquals(
                "*.log",
                (logOnly as DirectoryListing.Success).items.single().name
            )

            // Mutating the caller's map afterwards must not corrupt the stored key:
            // an equal-content map still hits the cached entry.
            mutablePatterns["*.tmp"] = true
            assertEquals(logOnly, cache.getOrLoad(directory, excludePatterns = mapOf("*.log" to true)))
            assertEquals(1, loadCount)

            val both = cache.getOrLoad(directory, excludePatterns = mutablePatterns)
            assertEquals(2, loadCount)
            assertEquals(
                "*.log,*.tmp",
                (both as DirectoryListing.Success).items.single().name
            )
            assertEquals(logOnly, cache.getCached(directory, excludePatterns = mapOf("*.log" to true)))
            assertEquals(both, cache.getCached(directory, excludePatterns = mutablePatterns))
            cache.close()
        }
    }

    @Test
    fun `requests with different rootDir do not share cached listings`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            val rootA = File("/virtual/rootA")
            val rootB = File("/virtual/rootB")
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { dir, _, rootDir, _, _ ->
                loadCount++
                DirectoryListing.Success(listOf(item((rootDir ?: dir).name)))
            }

            // Omitted rootDir and explicitly passing the directory itself are the
            // same parameters, so they share one entry.
            val defaulted = cache.getOrLoad(directory)
            assertEquals(defaulted, cache.getOrLoad(directory, rootDir = directory))
            assertEquals(1, loadCount)
            assertEquals(
                "root",
                (defaulted as DirectoryListing.Success).items.single().name
            )

            val fromA = cache.getOrLoad(directory, rootDir = rootA)
            assertEquals(2, loadCount)
            assertEquals(fromA, cache.getOrLoad(directory, rootDir = rootA))
            assertEquals(2, loadCount)
            assertEquals(
                "rootA",
                (fromA as DirectoryListing.Success).items.single().name
            )

            val fromB = cache.getOrLoad(directory, rootDir = rootB)
            assertEquals(3, loadCount)
            assertEquals(
                "rootB",
                (fromB as DirectoryListing.Success).items.single().name
            )
            assertEquals(defaulted, cache.getCached(directory))
            assertEquals(fromA, cache.getCached(directory, rootDir = rootA))
            assertNull(cache.getCached(directory, rootDir = File("/virtual/rootC")))
            cache.close()
        }
    }

    @Test
    fun `concurrent requests with different parameters do not share an in-flight load`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            val firstStarted = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val loadCount = AtomicInteger(0)
            val cache = WorkspaceDirectoryCache { _, level, _, _, _ ->
                val invocation = loadCount.incrementAndGet()
                if (invocation == 1) {
                    firstStarted.complete(Unit)
                } else {
                    secondStarted.complete(Unit)
                }
                gate.await()
                DirectoryListing.Success(listOf(item("level-$level.kt", level = level)))
            }

            val first = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory, level = 0)
            }
            firstStarted.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory, level = 1)
            }
            secondStarted.await()

            gate.complete(Unit)
            val firstResult = first.await()
            val secondResult = second.await()

            assertEquals(2, loadCount.get())
            assertEquals(
                0,
                (firstResult as DirectoryListing.Success).items.single().level
            )
            assertEquals(
                1,
                (secondResult as DirectoryListing.Success).items.single().level
            )
            cache.close()
        }
    }

    @Test
    fun `invalidate removes every parameter variant for a directory`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/root")
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                DirectoryListing.Success(listOf(item("v$loadCount.kt")))
            }

            cache.getOrLoad(directory)
            cache.getOrLoad(directory, level = 2)
            cache.getOrLoad(directory, showHiddenFiles = true)
            assertEquals(3, loadCount)

            cache.invalidate(directory)

            assertNull(cache.getCached(directory))
            assertNull(cache.getCached(directory, level = 2))
            assertNull(cache.getCached(directory, showHiddenFiles = true))

            cache.getOrLoad(directory, level = 2)
            assertEquals(4, loadCount)
            cache.close()
        }
    }

    @Test
    fun `invalidateDirectoryTree removes parameter variants under the tree only`() = runBlocking {
        withTimeout(5_000) {
            val root = File("/virtual/root")
            val child = File(root, "child")
            val sibling = File(root, "sibling")
            val cache = WorkspaceDirectoryCache { directory, _, _, _, _ ->
                DirectoryListing.Success(listOf(item(directory.name)))
            }

            assertTrue(cache.getOrLoad(root) is DirectoryListing.Success)
            assertTrue(cache.getOrLoad(child) is DirectoryListing.Success)
            assertTrue(cache.getOrLoad(child, level = 3) is DirectoryListing.Success)
            assertTrue(cache.getOrLoad(sibling) is DirectoryListing.Success)

            cache.invalidateDirectoryTree(child)

            assertNotNull(cache.getCached(root))
            assertNotNull(cache.getCached(sibling))
            assertNull(cache.getCached(child))
            assertNull(cache.getCached(child, level = 3))
            cache.close()
        }
    }

    @Test
    fun `default loader lists a real directory and refreshes after invalidation`() = runBlocking {
        withTimeout(5_000) {
            val root = tempFolder.newFolder("cache-real")
            File(root, "a.kt").writeText("a")
            val cache = WorkspaceDirectoryCache()

            val first = cache.getOrLoad(root)
            assertTrue(first is DirectoryListing.Success)
            assertEquals(
                listOf("a.kt"),
                (first as DirectoryListing.Success).items.map { it.name }
            )

            File(root, "b.kt").writeText("b")
            val cachedBeforeInvalidation = cache.getOrLoad(root)
            assertTrue(cachedBeforeInvalidation is DirectoryListing.Success)
            assertEquals(
                listOf("a.kt"),
                (cachedBeforeInvalidation as DirectoryListing.Success).items.map { it.name }
            )

            cache.invalidate(root)
            val refreshed = cache.getOrLoad(root)
            assertTrue(refreshed is DirectoryListing.Success)
            assertEquals(
                listOf("a.kt", "b.kt"),
                (refreshed as DirectoryListing.Success).items.map { it.name }
            )
        }
    }

    private fun item(name: String, level: Int = 0): FileTreeItem =
        FileTreeItem(
            id = "/virtual/$name",
            name = name,
            isDirectory = false,
            level = level,
            path = "/virtual/$name"
        )
}
