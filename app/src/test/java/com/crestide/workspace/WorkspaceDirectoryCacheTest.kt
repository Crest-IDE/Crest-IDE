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
    fun `cancelling the loading coroutine unblocks waiters without caching`() = runBlocking {
        withTimeout(5_000) {
            val directory = File("/virtual/cancel")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            var loadCount = 0
            val cache = WorkspaceDirectoryCache { _, _, _, _, _ ->
                loadCount++
                started.complete(Unit)
                gate.await()
                DirectoryListing.Success(listOf(item("cancelled.kt")))
            }

            val owner = launch(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }
            started.await()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(directory)
            }

            owner.cancelAndJoin()

            assertNull(waiter.await())
            assertNull(cache.getCached(directory))
            assertEquals(1, loadCount)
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
