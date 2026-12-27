package com.crestide.core.extensions.marketplace

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.RegistryCategory
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.core.extensions.model.RegistryVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ExtensionRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeClient(var behavior: () -> String) : ExtensionRegistryClient() {
        val calls = AtomicInteger(0)
        override fun fetchIndexJson(): String {
            calls.incrementAndGet()
            return behavior()
        }
    }

    private fun entry(
        id: String,
        name: String,
        category: RegistryCategory = RegistryCategory.EXTENSION,
        publishedAt: String = "2026-01-01T00:00:00Z",
        tags: List<String> = emptyList()
    ): RegistryExtension = RegistryExtension(
        id = id,
        name = name,
        publisher = "acme",
        description = "Description of $name",
        category = category,
        tags = tags,
        license = "MIT",
        repository = "https://github.com/acme/$id",
        homepage = null,
        latestVersion = RegistryVersion(
            version = "1.0.0",
            publishedAt = publishedAt,
            downloadUrl = "https://github.com/acme/$id/releases/download/v1.0.0/x.cpm",
            sha256 = "a".repeat(64),
            sizeBytes = 100,
            manifestSchemaVersion = 1,
            capabilities = listOf(ExtensionCapability.COMMANDS),
            minCrestVersion = "0.2.0",
            maxCrestVersion = null,
            changelogUrl = null
        )
    )

    private fun indexJson(): String = """
        {"registrySchemaVersion":1,"generatedAt":"2026-01-02T00:00:00Z","extensions":[
          {"registrySchemaVersion":1,"id":"acme.hello","name":"Hello","publisher":"acme",
           "description":"Says hello","category":"extension","tags":["hello"],"license":"MIT",
           "repository":"https://github.com/acme/crest-hello","homepage":null,
           "latestVersion":{"version":"1.2.0","publishedAt":"2026-01-01T00:00:00Z",
             "downloadUrl":"https://github.com/acme/crest-hello/releases/download/v1.2.0/acme.hello-1.2.0.cpm",
             "sha256":"${"a".repeat(64)}","sizeBytes":12345,"manifestSchemaVersion":1,
             "capabilities":["commands"],"minCrestVersion":"0.2.0","maxCrestVersion":null,
             "changelogUrl":"https://github.com/acme/crest-hello/releases/tag/v1.2.0","yanked":false}}
        ],"yanked":[]}
    """.trimIndent()

    private fun awaitState(
        repo: ExtensionRepository,
        timeoutMs: Long = 10_000,
        predicate: (MarketplaceState) -> Boolean
    ): MarketplaceState {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val state = repo.state.value
            if (predicate(state)) return state
            Thread.sleep(25)
        }
        return repo.state.value
    }

    @Test
    fun `successful fetch becomes ready and writes cache`() {
        val cacheFile = File(tempFolder.newFolder("cache"), "cache.json")
        val client = FakeClient { indexJson() }
        val repo = ExtensionRepository(client = client, cacheFile = cacheFile)

        val state = awaitState(repo) { it is MarketplaceState.Ready }
        assertTrue(state is MarketplaceState.Ready)
        val ready = state as MarketplaceState.Ready
        assertFalse(ready.isStale)
        assertEquals(listOf("acme.hello"), ready.index.extensions.map { it.id })
        assertTrue(cacheFile.isFile)
    }

    @Test
    fun `offline browsing falls back to stale cache`() {
        val cacheFile = File(tempFolder.newFolder("cache"), "cache.json")
        val online = ExtensionRepository(
            client = FakeClient { indexJson() },
            cacheFile = cacheFile
        )
        awaitState(online) { it is MarketplaceState.Ready && !it.isStale }

        val offline = ExtensionRepository(
            client = FakeClient { throw IOException("offline") },
            cacheFile = cacheFile
        )
        val state = awaitState(offline) { it is MarketplaceState.Ready }
        assertTrue(state is MarketplaceState.Ready)
        val ready = state as MarketplaceState.Ready
        assertTrue(ready.isStale)
        assertEquals(listOf("acme.hello"), ready.index.extensions.map { it.id })
    }

    @Test
    fun `fetch failure without cache surfaces failed state and corrupt cache is discarded`() {
        val cacheFile = File(tempFolder.newFolder("cache"), "cache.json")
        cacheFile.writeText("{corrupt")
        val repo = ExtensionRepository(
            client = FakeClient { throw IOException("offline") },
            cacheFile = cacheFile
        )
        val state = awaitState(repo) { it is MarketplaceState.Failed }
        assertTrue(state is MarketplaceState.Failed)
        assertFalse(cacheFile.exists())
    }

    @Test
    fun `concurrent refreshes coalesce into a single fetch`() {
        val cacheFile = File(tempFolder.newFolder("cache"), "cache.json")
        val client = FakeClient {
            Thread.sleep(400)
            indexJson()
        }
        val repo = ExtensionRepository(client = client, cacheFile = cacheFile)
        repo.refresh()
        repo.refresh()
        repo.refresh()
        awaitState(repo) { it is MarketplaceState.Ready && !it.isStale }
        assertEquals(1, client.calls.get())
    }

    @Test
    fun `filter search and sort behave as in the UI`() {
        val newer = entry("acme.newer", "Newer", publishedAt = "2026-06-01T00:00:00Z", tags = listOf("fresh"))
        val theme = entry(
            "acme.theme", "Theme One",
            category = RegistryCategory.THEME,
            publishedAt = "2026-03-01T00:00:00Z"
        )
        val older = entry("acme.older", "Older", publishedAt = "2025-01-01T00:00:00Z")
        val all = listOf(older, theme, newer)

        // Recent sort: publishedAt descending.
        assertEquals(
            listOf("acme.newer", "acme.theme", "acme.older"),
            ExtensionRepository.filterAndSort(all, "", DiscoverCategory.ALL, DiscoverSort.RECENT)
                .map { it.id }
        )
        // Name sort.
        assertEquals(
            listOf("acme.newer", "acme.older", "acme.theme"),
            ExtensionRepository.filterAndSort(all, "", DiscoverCategory.ALL, DiscoverSort.NAME)
                .map { it.id }
        )
        // Category filter.
        assertEquals(
            listOf("acme.theme"),
            ExtensionRepository.filterAndSort(all, "", DiscoverCategory.THEME, DiscoverSort.NAME)
                .map { it.id }
        )
        // Text search across name/tags (case-insensitive).
        assertEquals(
            listOf("acme.newer"),
            ExtensionRepository.filterAndSort(all, "FRESH", DiscoverCategory.ALL, DiscoverSort.NAME)
                .map { it.id }
        )
        assertEquals(
            listOf("acme.older"),
            ExtensionRepository.filterAndSort(all, "older", DiscoverCategory.ALL, DiscoverSort.NAME)
                .map { it.id }
        )
    }
}
