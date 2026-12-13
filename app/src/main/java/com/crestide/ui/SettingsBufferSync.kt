package com.crestide.ui

import com.crestide.core.settings.SettingsBaseState
import java.util.WeakHashMap

/**
 * Per-surface bookkeeping for settings.json editor-buffer synchronization.
 *
 * Generic over the surface token (production: WebView) so the lifecycle can be
 * unit-tested with plain fake tokens, mirroring [SurfaceBufferState].
 *
 * Invariants:
 *  - [SurfaceState.lastDeliveredHash] is tracked PER SURFACE, separately from
 *    the global [lastSyncedHash]. Global hash equality never implies a
 *    particular surface is synced.
 *  - `pendingSurfaces()` is a derived view of per-surface `pending` flags —
 *    there is no second mutable set that could diverge from them.
 *  - [lastProcessedRevision] advances only after a pass in which every
 *    eligible (non-dirty) surface is at the snapshot hash.
 *
 * Threading: the reconcile loop runs Main-confined in production; all methods
 * are additionally guarded by one lock so delivery recording from composition
 * callbacks is safe.
 */
class SettingsBufferSyncState<S> {

    class SurfaceState(
        var lastDeliveredHash: String? = null,
        var base: SettingsBaseState = SettingsBaseState.Missing,
        var pending: Boolean = false,
        var bufferDirty: Boolean = false,
        var retryAttemptsForHash: Int = 0,
        var retryHash: String? = null
    )

    data class Input(
        val model: Map<String, Any>,
        val revision: Long,
        val hash: String,
        val serialized: String
    )

    enum class Decision { Push, SkipSynced, SkipDirtyPending, SkipUnknown }

    private val lock = Any()
    private val states = WeakHashMap<S, SurfaceState>()

    var lastSyncedHash: String? = null
        private set
    var lastProcessedRevision: Long = -1L
        private set

    fun stateFor(surface: S): SurfaceState? = synchronized(lock) { states[surface] }

    fun pendingSurfaces(): Set<S> = synchronized(lock) {
        states.entries.filter { it.value.pending }.map { it.key }.toSet()
    }

    /** Records content just delivered to [surface]'s buffer. [baseModel] null means untrusted (invalid disk). */
    fun recordDelivery(surface: S, baseModel: Map<String, Any>?, deliveredHash: String?) {
        synchronized(lock) {
            val state = states.getOrPut(surface) { SurfaceState() }
            state.base = if (baseModel != null) SettingsBaseState.Valid(baseModel) else SettingsBaseState.UntrustedInvalidDisk
            state.lastDeliveredHash = deliveredHash
            state.pending = false
            state.bufferDirty = false
            state.retryAttemptsForHash = 0
            state.retryHash = null
        }
    }

    /** Marks this surface's buffer dirty/clean (existing state only; never creates one). */
    fun markDirty(surface: S, dirty: Boolean) {
        synchronized(lock) { states[surface]?.bufferDirty = dirty }
    }

    /** Advances only the base snapshot (used after a merge for the saving surface). */
    fun advanceBase(surface: S, nextBase: Map<String, Any>) {
        synchronized(lock) {
            val state = states.getOrPut(surface) { SurfaceState() }
            state.base = SettingsBaseState.Valid(nextBase)
        }
    }

    fun setPending(surface: S, pending: Boolean) {
        synchronized(lock) { states[surface]?.pending = pending }
    }

    fun baseStateFor(surface: S): SettingsBaseState = synchronized(lock) {
        states[surface]?.base ?: SettingsBaseState.Missing
    }

    fun clearSurface(surface: S) {
        synchronized(lock) { states.remove(surface) }
    }

    fun decide(surface: S, snapshotHash: String, surfaceDirty: Boolean): Decision = synchronized(lock) {
        val state = states[surface] ?: return@synchronized Decision.SkipUnknown
        if (state.base is SettingsBaseState.UntrustedInvalidDisk) {
            // Never auto-push over a buffer loaded from invalid disk content:
            // it may hold the user's repair-in-progress. Save path handles it.
            state.pending = true
            return@synchronized Decision.SkipDirtyPending
        }
        if (state.lastDeliveredHash == snapshotHash) {
            state.pending = false
            return@synchronized Decision.SkipSynced
        }
        if (surfaceDirty) {
            state.pending = true
            return@synchronized Decision.SkipDirtyPending
        }
        Decision.Push
    }

    fun onPushSuccess(surface: S, hash: String, baseModel: Map<String, Any>) {
        synchronized(lock) {
            val state = states.getOrPut(surface) { SurfaceState() }
            state.lastDeliveredHash = hash
            state.base = SettingsBaseState.Valid(baseModel)
            state.pending = false
            state.bufferDirty = false
            state.retryAttemptsForHash = 0
            state.retryHash = null
        }
    }

    /** Returns true when another attempt for this hash is worthwhile (attempts < 3). */
    fun onPushFailure(surface: S, hash: String): Boolean = synchronized(lock) {
        val state = states.getOrPut(surface) { SurfaceState() }
        state.pending = true
        if (state.retryHash != hash) {
            state.retryHash = hash
            state.retryAttemptsForHash = 0
        }
        state.retryAttemptsForHash++
        state.retryAttemptsForHash <= 3
    }

    fun retryExhausted(surface: S, hash: String): Boolean = synchronized(lock) {
        val state = states[surface] ?: return@synchronized false
        state.retryHash == hash && state.retryAttemptsForHash > 3
    }

    /**
     * Advances globals iff [failedSurfaces] is empty. Dirty-pending surfaces
     * do not block advancement (they reconcile on dirty-clear via [decide]);
     * dispatch-failed surfaces do.
     */
    fun tryAdvanceGlobal(snapshotHash: String, snapshotRevision: Long, failedSurfaces: Set<S>) {
        if (failedSurfaces.isNotEmpty()) return
        synchronized(lock) {
            lastSyncedHash = snapshotHash
            if (snapshotRevision > lastProcessedRevision) {
                lastProcessedRevision = snapshotRevision
            }
        }
    }

    /**
     * Bounded coalesced reconcile loop (Condition B): each pass takes a fresh
     * snapshot via [snapshotProvider] and re-checks revision afterwards; if a
     * newer revision landed mid-pass, the loop reconciles the latest snapshot
     * instead of relying on the pre-pass revision. Returns surfaces that
     * still need a retry (dispatch-failed, attempts remaining).
     */
    fun reconcileLoop(
        snapshotProvider: () -> Input,
        surfacesProvider: () -> List<S>,
        isSurfaceDirty: (S) -> Boolean,
        pusher: (S, String) -> Boolean
    ): Set<S> {
        var failed = mutableSetOf<S>()
        var guard = 0
        while (guard++ < 10) {
            val snapshot = snapshotProvider()
            failed = mutableSetOf()
            for (surface in surfacesProvider()) {
                when (decide(surface, snapshot.hash, isSurfaceDirty(surface))) {
                    Decision.Push -> {
                        val ok = try {
                            pusher(surface, snapshot.serialized)
                        } catch (e: Exception) {
                            false
                        }
                        if (ok) {
                            onPushSuccess(surface, snapshot.hash, snapshot.model)
                        } else {
                            onPushFailure(surface, snapshot.hash)
                            failed.add(surface)
                        }
                    }
                    else -> Unit
                }
            }
            tryAdvanceGlobal(snapshot.hash, snapshot.revision, failed)
            val fresh = snapshotProvider()
            if (fresh.revision == snapshot.revision && fresh.hash == snapshot.hash) {
                break
            }
        }
        return failed
    }
}
