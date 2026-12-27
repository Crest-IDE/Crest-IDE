package com.crestide.core.extensions.marketplace

import com.crestide.BuildConfig
import com.crestide.core.extensions.model.ExtensionManifest
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.core.extensions.model.ParsedRegistryIndex
import com.crestide.core.extensions.model.RegistryCategory
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.core.extensions.model.SemanticVersion
import com.crestide.core.logger.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Discover-section category filter (ALL = no filtering). */
enum class DiscoverCategory(val label: String) {
    ALL("All"),
    EXTENSION("Extension"),
    THEME("Theme"),
    LANGUAGE("Language"),
    LSP("LSP");

    fun matches(category: RegistryCategory): Boolean =
        this == ALL || name.equals(category.name, ignoreCase = true)
}

/** Discover-section sort order. */
enum class DiscoverSort(val label: String) {
    RECENT("Recently updated"),
    NAME("Name")
}

/**
 * Marketplace state, owned independently from installed-extension state:
 * network/marketplace failures never touch `ExtensionRegistry.extensions`.
 * `Ready.isStale` marks cached data shown while offline or after a failed refresh.
 */
sealed interface MarketplaceState {
    data object Idle : MarketplaceState
    data class Loading(val cached: List<RegistryExtension>?) : MarketplaceState
    data class Ready(
        val index: ParsedRegistryIndex,
        val fetchedAtEpochMs: Long,
        val isStale: Boolean
    ) : MarketplaceState

    data class Failed(val message: String) : MarketplaceState
}

/** Per-extension install progress, keyed by extension ID in [ExtensionRepository.installStates]. */
sealed interface InstallState {
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : InstallState
    data object Verifying : InstallState
    data object Installing : InstallState
    data class Failed(val message: String) : InstallState
}

/** Whether [entry] can be installed/updated from the marketplace right now. */
sealed interface InstallAvailability {
    data object Available : InstallAvailability
    data object Update : InstallAvailability
    data object Installed : InstallAvailability
    data object DowngradeBlocked : InstallAvailability
    data class Incompatible(val reason: String) : InstallAvailability
}

/**
 * Browse + install repository for the static Extensions Registry.
 *
 * - Single-flight refresh: concurrent [refresh] calls coalesce onto one fetch.
 * - Caches the last *valid* index (raw JSON + fetch time) in app-private
 *   storage using tmp-write + rename (same pattern as `ExtensionStateStore`);
 *   corrupt cache is discarded and treated as absent.
 * - On fetch failure with a cache present, keeps serving the cache as stale.
 * - Installs require a fresh successful fetch in the current attempt, then
 *   download → size/SHA-256 + manifest verification → existing installer
 *   (which re-verifies digest over the exact consumed bytes). The temporary
 *   package file is always deleted; installed state changes only through the
 *   installer's own reload path.
 */
class ExtensionRepository(
    private val client: ExtensionRegistryClient,
    private val parser: ExtensionRegistryParser = ExtensionRegistryParser(),
    private val cacheFile: File?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val downloadManager: ExtensionDownloadManager? = null,
    private val verifier: ExtensionIntegrityVerifier = ExtensionIntegrityVerifier(),
    private val installedExtensions: StateFlow<List<InstalledExtension>> =
        MutableStateFlow(emptyList()),
    private val currentVersion: String = BuildConfig.VERSION_NAME,
    private val installPackage: (suspend (File, String, Long) -> Result<ExtensionManifest>)? = null
) {
    private val _state = MutableStateFlow<MarketplaceState>(MarketplaceState.Idle)
    val state: StateFlow<MarketplaceState> = _state.asStateFlow()

    private val _installStates = MutableStateFlow<Map<String, InstallState>>(emptyMap())
    val installStates: StateFlow<Map<String, InstallState>> = _installStates.asStateFlow()
    private val installGuard = Any()

    private var fetchDeferred: Deferred<Result<ParsedRegistryIndex>>? = null

    init {
        scope.launch {
            loadCache()?.let { cached ->
                _state.value = MarketplaceState.Ready(
                    index = cached.index,
                    fetchedAtEpochMs = cached.fetchedAtEpochMs,
                    isStale = true
                )
            }
            refresh()
        }
    }

    /** Starts a fetch unless one is already running (single-flight). */
    fun refresh() {
        synchronized(this) {
            if (fetchDeferred?.isActive == true) return
            fetchDeferred = scope.async { performFetch() }
        }
    }

    /** Awaits a fresh fetch (joining any in-flight one); used as the install gate. */
    private suspend fun awaitFreshIndex(): Result<ParsedRegistryIndex> {
        val deferred = synchronized(this) {
            val existing = fetchDeferred
            if (existing?.isActive == true) {
                existing
            } else {
                scope.async { performFetch() }.also { fetchDeferred = it }
            }
        }
        return deferred.await()
    }

    private suspend fun performFetch(): Result<ParsedRegistryIndex> {
        val cachedEntries = (_state.value as? MarketplaceState.Ready)?.index?.extensions
        _state.value = MarketplaceState.Loading(cachedEntries)
        return try {
            val json = withContext(Dispatchers.IO) { client.fetchIndexJson() }
            val parsed = parser.parseIndex(json).getOrThrow()
            saveCache(json)
            _state.value = MarketplaceState.Ready(
                index = parsed,
                fetchedAtEpochMs = System.currentTimeMillis(),
                isStale = false
            )
            Result.success(parsed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            AppLogger.w(TAG, "Registry fetch failed: ${err.message}")
            val cached = loadCache()
            _state.value = if (cached != null) {
                MarketplaceState.Ready(
                    index = cached.index,
                    fetchedAtEpochMs = cached.fetchedAtEpochMs,
                    isStale = true
                )
            } else {
                MarketplaceState.Failed(err.message ?: "Could not load the extensions registry")
            }
            Result.failure(err)
        }
    }

    /** Compatibility/update evaluation for [entry] against the running app and installed version. */
    fun availabilityFor(entry: RegistryExtension, installedVersion: String?): InstallAvailability {
        val current = SemanticVersion.parse(currentVersion)
            ?: return InstallAvailability.Incompatible("Unknown Crest version")
        val latest = SemanticVersion.parse(entry.latestVersion.version)
            ?: return InstallAvailability.Incompatible("Invalid extension version")
        val min = entry.latestVersion.minCrestVersion?.let { SemanticVersion.parse(it) }
        if (min != null && current < min) {
            return InstallAvailability.Incompatible(
                "Requires Crest ≥ ${entry.latestVersion.minCrestVersion}"
            )
        }
        val max = entry.latestVersion.maxCrestVersion?.let { SemanticVersion.parse(it) }
        if (max != null && current > max) {
            return InstallAvailability.Incompatible(
                "Requires Crest ≤ ${entry.latestVersion.maxCrestVersion}"
            )
        }
        if (installedVersion == null) return InstallAvailability.Available
        val installed = SemanticVersion.parse(installedVersion)
            ?: return InstallAvailability.Update // legacy unparsable install: treat as older
        return when {
            installed == latest -> InstallAvailability.Installed
            latest > installed -> InstallAvailability.Update
            else -> InstallAvailability.DowngradeBlocked
        }
    }

    /**
     * Downloads, verifies and installs [entry]'s latest version.
     * Duplicate concurrent calls for the same ID are no-ops. The temporary
     * package is always deleted; previously installed versions are preserved
     * by the installer's backup-swap on every failure path.
     */
    suspend fun install(entry: RegistryExtension) {
        val id = entry.id
        val total = entry.latestVersion.sizeBytes
        synchronized(installGuard) {
            if (_installStates.value.containsKey(id)) return
            _installStates.update { it + (id to InstallState.Downloading(0L, total)) }
        }
        var tempFile: File? = null
        var completed = false
        try {
            val fresh = awaitFreshIndex().getOrThrow()
            val freshEntry = fresh.extensions.firstOrNull { it.id == id }
                ?: throw IllegalStateException("Extension is no longer listed in the registry")
            val freshVersion = freshEntry.latestVersion.version
            if ("$id@$freshVersion" in fresh.yankedRefs) {
                throw IllegalStateException("This version of the extension was yanked")
            }
            val installed = installedExtensions.value
                .firstOrNull { it.id.equals(id, ignoreCase = true) }
            when (val availability = availabilityFor(freshEntry, installed?.manifest?.version)) {
                is InstallAvailability.Incompatible ->
                    throw IllegalStateException(availability.reason)
                InstallAvailability.DowngradeBlocked ->
                    throw IllegalStateException("A newer version is already installed")
                InstallAvailability.Installed -> {
                    completed = true
                    return
                }
                InstallAvailability.Available, InstallAvailability.Update -> Unit
            }

            val downloader = downloadManager
                ?: throw IllegalStateException("Downloads are unavailable")
            val installer = installPackage
                ?: throw IllegalStateException("Installation is unavailable")

            val safeName = "$id-$freshVersion.cpm".replace(Regex("[^A-Za-z0-9._-]"), "_")
            tempFile = downloader.download(
                downloadUrl = freshEntry.latestVersion.downloadUrl,
                expectedVersion = freshVersion,
                expectedRepository = freshEntry.repository,
                expectedSizeBytes = freshEntry.latestVersion.sizeBytes,
                fileName = safeName,
                onProgress = { done, tot ->
                    if (_installStates.value.containsKey(id)) {
                        setInstallState(id, InstallState.Downloading(done, tot))
                    }
                }
            )

            withContext(Dispatchers.IO) {
                verifier.verify(
                    tempFile,
                    freshEntry.latestVersion.sha256,
                    freshEntry.latestVersion.sizeBytes
                )
                val peeked = verifier.peekManifest(tempFile)
                if (peeked.id != freshEntry.id ||
                    peeked.name != freshEntry.name ||
                    peeked.version != freshVersion ||
                    peeked.schemaVersion != freshEntry.latestVersion.manifestSchemaVersion ||
                    peeked.capabilities != freshEntry.latestVersion.capabilities.toSet()
                ) {
                    throw SecurityException(
                        "Downloaded package manifest does not match registry metadata"
                    )
                }
            }

            setInstallState(id, InstallState.Installing)
            val manifest = withContext(Dispatchers.IO) {
                installer(
                    tempFile,
                    freshEntry.latestVersion.sha256,
                    freshEntry.latestVersion.sizeBytes
                )
            }.getOrThrow()
            if (manifest.id != freshEntry.id ||
                manifest.version != freshVersion ||
                manifest.capabilities != freshEntry.latestVersion.capabilities.toSet()
            ) {
                throw IllegalStateException("Installed manifest does not match registry metadata")
            }
            completed = true
        } catch (cancelled: CancellationException) {
            removeInstallState(id)
            throw cancelled
        } catch (err: Exception) {
            setInstallState(id, InstallState.Failed(err.message ?: "Installation failed"))
        } finally {
            tempFile?.delete()
            if (completed) removeInstallState(id)
        }
    }

    private fun setInstallState(id: String, state: InstallState) {
        _installStates.update { it + (id to state) }
    }

    private fun removeInstallState(id: String) {
        _installStates.update { it - id }
    }

    private data class CachedIndex(val index: ParsedRegistryIndex, val fetchedAtEpochMs: Long)

    private fun loadCache(): CachedIndex? {
        val file = cacheFile ?: return null
        return runCatching {
            if (!file.isFile) return null
            val wrapper = JSONObject(file.readText())
            val fetchedAt = wrapper.optLong("fetchedAtEpochMs", 0L)
            val payload = wrapper.optString("payload")
            if (payload.isEmpty()) return null
            val parsed = parser.parseIndex(payload).getOrThrow()
            CachedIndex(parsed, fetchedAt)
        }.getOrElse { err ->
            AppLogger.w(TAG, "Discarding corrupt registry cache: ${err.message}")
            runCatching { file.delete() }
            null
        }
    }

    private fun saveCache(json: String) {
        val file = cacheFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val payload = JSONObject().apply {
                put("fetchedAtEpochMs", System.currentTimeMillis())
                put("payload", json)
            }.toString()
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            tmpFile.writeText(payload)
            if (!tmpFile.renameTo(file)) {
                file.writeText(payload)
                tmpFile.delete()
            }
        }.onFailure { err ->
            AppLogger.w(TAG, "Failed to persist registry cache: ${err.message}")
        }
    }

    companion object {
        private const val TAG = "ExtMarketplace"

        /** Pure Discover filtering/sorting used by the UI (unit-tested). */
        fun filterAndSort(
            entries: List<RegistryExtension>,
            query: String,
            category: DiscoverCategory,
            sort: DiscoverSort
        ): List<RegistryExtension> {
            val q = query.trim().lowercase(Locale.ROOT)
            val filtered = entries.filter { entry ->
                if (!category.matches(entry.category)) return@filter false
                if (q.isEmpty()) return@filter true
                val haystacks = listOf(
                    entry.name, entry.id, entry.description, entry.publisher, entry.license
                ) + entry.tags
                haystacks.any { it.lowercase(Locale.ROOT).contains(q) }
            }
            return when (sort) {
                DiscoverSort.NAME -> filtered.sortedBy { it.name.lowercase(Locale.ROOT) }
                DiscoverSort.RECENT -> filtered.sortedByDescending { it.latestVersion.publishedAt }
            }
        }
    }
}
