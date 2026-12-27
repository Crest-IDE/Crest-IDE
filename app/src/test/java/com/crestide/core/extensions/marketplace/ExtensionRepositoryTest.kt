package com.crestide.core.extensions.marketplace

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionManifest
import com.crestide.core.extensions.model.RegistryCategory
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.core.extensions.model.RegistryVersion
import com.crestide.core.extensions.model.SemanticVersion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    // ---- install orchestration (MVP-2) ----

    private fun fixtureCpm(entry: RegistryExtension): ByteArray {
        val manifest =
            """{"schemaVersion":1,"id":"${entry.id}","name":"${entry.name}","version":"${entry.latestVersion.version}","main":"main.js","capabilities":["commands"]}"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("extension.json"))
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("main.js"))
            zip.write("x".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun indexFor(entry: RegistryExtension): String {
        val v = entry.latestVersion
        return """{"registrySchemaVersion":1,"generatedAt":"2026-01-02T00:00:00Z","extensions":[
          {"registrySchemaVersion":1,"id":"${entry.id}","name":"${entry.name}","publisher":"${entry.publisher}",
           "description":"${entry.description}","category":"extension","tags":[],"license":"MIT",
           "repository":"${entry.repository}","homepage":null,
           "latestVersion":{"version":"${v.version}","publishedAt":"${v.publishedAt}",
             "downloadUrl":"${v.downloadUrl}","sha256":"${v.sha256}","sizeBytes":${v.sizeBytes},"manifestSchemaVersion":1,
             "capabilities":["commands"],"minCrestVersion":"0.2.0","maxCrestVersion":null,
             "changelogUrl":"https://example.com/changelog","yanked":false}}
        ],"yanked":[]}"""
    }

    private class FakeDownloadManager(
        private val dir: File,
        val behavior: (File) -> File
    ) : ExtensionDownloadManager(dir) {
        override suspend fun download(
            downloadUrl: String,
            expectedVersion: String,
            expectedRepository: String,
            expectedSizeBytes: Long,
            fileName: String,
            onProgress: (Long, Long) -> Unit
        ): File {
            val file = behavior(File(dir, fileName).parentFile)
            onProgress(expectedSizeBytes, expectedSizeBytes)
            return file
        }
    }

    private fun installedManifest(entry: RegistryExtension) = ExtensionManifest(
        schemaVersion = 1,
        id = entry.id,
        name = entry.name,
        version = entry.latestVersion.version,
        publisher = entry.publisher,
        description = entry.description,
        capabilities = setOf(ExtensionCapability.COMMANDS)
    )

    private fun repoWith(
        entry: RegistryExtension,
        cpm: ByteArray,
        downloadDir: File,
        installPackage: suspend (File, String, Long) -> Result<ExtensionManifest>
    ): ExtensionRepository {
        val cacheFile = File(tempFolder.newFolder("cache-" + System.nanoTime()), "cache.json")
        val dm = FakeDownloadManager(downloadDir) { dir ->
            File(dir, "pkg.cpm").apply { writeBytes(cpm) }
        }
        return ExtensionRepository(
            client = FakeClient { indexFor(entry) },
            cacheFile = cacheFile,
            downloadManager = dm,
            installedExtensions = MutableStateFlow(emptyList()),
            currentVersion = "0.2.3",
            installPackage = installPackage
        )
    }

    @Test
    fun `install downloads verifies and invokes installer only after verification`() = runBlocking {
        val downloadDir = tempFolder.newFolder("dl")
        val template = entry("acme.hello", "Hello")
        val cpm = fixtureCpm(template)
        val finalEntry = template.copy(
            latestVersion = template.latestVersion.copy(
                sha256 = sha256Of(cpm),
                sizeBytes = cpm.size.toLong()
            )
        )
        val calls = AtomicInteger(0)
        val repo = repoWith(finalEntry, cpm, downloadDir) { file, sha, size ->
            calls.incrementAndGet()
            assertTrue(file.isFile)
            assertEquals(finalEntry.latestVersion.sha256, sha)
            assertEquals(finalEntry.latestVersion.sizeBytes, size)
            Result.success(installedManifest(finalEntry))
        }
        awaitState(repo) { it is MarketplaceState.Ready }

        repo.install(finalEntry)

        assertEquals(1, calls.get())
        assertTrue(repo.installStates.value.isEmpty())
        assertEquals(emptyList<String>(), downloadDir.listFiles()!!.map { it.name })
    }

    @Test
    fun `sha mismatch prevents installation and cleans temp file`() = runBlocking {
        val downloadDir = tempFolder.newFolder("dl")
        val template = entry("acme.hello", "Hello")
        val cpm = fixtureCpm(template)
        val badEntry = template.copy(
            latestVersion = template.latestVersion.copy(
                sha256 = "0".repeat(64),
                sizeBytes = cpm.size.toLong()
            )
        )
        val calls = AtomicInteger(0)
        val repo = repoWith(badEntry, cpm, downloadDir) { _, _, _ ->
            calls.incrementAndGet()
            Result.success(installedManifest(badEntry))
        }
        awaitState(repo) { it is MarketplaceState.Ready }

        repo.install(badEntry)

        assertEquals(0, calls.get())
        val failed = repo.installStates.value["acme.hello"]
        assertTrue(failed is InstallState.Failed)
        assertTrue((failed as InstallState.Failed).message.contains("SHA-256 mismatch"))
        assertEquals(emptyList<String>(), downloadDir.listFiles()!!.map { it.name })
    }

    @Test
    fun `duplicate concurrent install for same id is coalesced`() {
        val downloadDir = tempFolder.newFolder("dl")
        val template = entry("acme.hello", "Hello")
        val cpm = fixtureCpm(template)
        val finalEntry = template.copy(
            latestVersion = template.latestVersion.copy(
                sha256 = sha256Of(cpm),
                sizeBytes = cpm.size.toLong()
            )
        )
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val repo = repoWith(finalEntry, cpm, downloadDir) { _, _, _ ->
            calls.incrementAndGet()
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            Result.success(installedManifest(finalEntry))
        }
        runBlocking { awaitState(repo) { it is MarketplaceState.Ready } }

        val first = Thread { runBlocking { repo.install(finalEntry) } }
        first.start()
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val second = Thread { runBlocking { repo.install(finalEntry) } }
        second.start()
        second.join(3_000)
        assertFalse(second.isAlive) // duplicate returned immediately via per-id guard
        release.countDown()
        first.join(10_000)
        assertFalse(first.isAlive)
        assertEquals(1, calls.get())
        assertTrue(repo.installStates.value.isEmpty())
    }

    @Test
    fun `availability covers compat installed update and downgrade`() {
        val cacheFile = File(tempFolder.newFolder("cache").apply { mkdirs() }, "cache.json")
        val repo = ExtensionRepository(
            client = FakeClient { indexJson() },
            cacheFile = cacheFile,
            currentVersion = "0.2.3"
        )
        val base = entry("acme.hello", "Hello") // latest 1.0.0, min 0.2.0
        assertEquals(
            InstallAvailability.Available,
            repo.availabilityFor(base, installedVersion = null)
        )
        assertEquals(
            InstallAvailability.Installed,
            repo.availabilityFor(base, installedVersion = "1.0.0")
        )
        assertEquals(
            InstallAvailability.Update,
            repo.availabilityFor(base, installedVersion = "0.9.0")
        )
        assertEquals(
            InstallAvailability.DowngradeBlocked,
            repo.availabilityFor(base, installedVersion = "2.0.0")
        )
        val tooNew = base.copy(latestVersion = base.latestVersion.copy(minCrestVersion = "9.9.9"))
        assertTrue(repo.availabilityFor(tooNew, null) is InstallAvailability.Incompatible)
        val capped = base.copy(latestVersion = base.latestVersion.copy(maxCrestVersion = "0.1.0"))
        assertTrue(repo.availabilityFor(capped, null) is InstallAvailability.Incompatible)
    }

    @Test
    fun `semantic version precedence follows the spec`() {
        val chain = listOf(
            "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta",
            "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0"
        ).map { SemanticVersion.parse(it)!! }
        for (i in 0 until chain.size - 1) {
            assertTrue("${chain[i]} < ${chain[i + 1]}", chain[i] < chain[i + 1])
        }
        assertEquals(0, SemanticVersion.parse("1.0.0+build1")!!.compareTo(SemanticVersion.parse("1.0.0+build2")!!))
        assertEquals(SemanticVersion.parse("1.2.3"), SemanticVersion.parse("v1.2.3"))
        assertNull(SemanticVersion.parse("1.0"))
        assertNull(SemanticVersion.parse("not-a-version"))
        assertNull(SemanticVersion.parse(null))
    }
}
