package com.crestide.core.extensions.marketplace

import com.crestide.core.extensions.model.ParsedRegistryIndex
import com.crestide.core.extensions.model.RegistryCategory
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.core.logger.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/**
 * Browse-layer repository for the static Extensions Registry.
 *
 * - Single-flight refresh: concurrent [refresh] calls coalesce onto one fetch.
 * - Caches the last *valid* index (raw JSON + fetch time) in app-private
 *   storage using tmp-write + rename (same pattern as `ExtensionStateStore`);
 *   corrupt cache is discarded and treated as absent.
 * - On fetch failure with a cache present, keeps serving the cache as stale.
 * - Browse-only: performs no downloads or installs.
 */
class ExtensionRepository(
    private val client: ExtensionRegistryClient,
    private val parser: ExtensionRegistryParser = ExtensionRegistryParser(),
    private val cacheFile: File?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val _state = MutableStateFlow<MarketplaceState>(MarketplaceState.Idle)
    val state: StateFlow<MarketplaceState> = _state.asStateFlow()

    private var fetchJob: Job? = null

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
            if (fetchJob?.isActive == true) return
            fetchJob = scope.launch { performFetch() }
        }
    }

    private suspend fun performFetch() {
        val cachedEntries = (_state.value as? MarketplaceState.Ready)?.index?.extensions
        _state.value = MarketplaceState.Loading(cachedEntries)
        try {
            val json = withContext(Dispatchers.IO) { client.fetchIndexJson() }
            val parsed = parser.parseIndex(json).getOrThrow()
            saveCache(json)
            _state.value = MarketplaceState.Ready(
                index = parsed,
                fetchedAtEpochMs = System.currentTimeMillis(),
                isStale = false
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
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
        }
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
