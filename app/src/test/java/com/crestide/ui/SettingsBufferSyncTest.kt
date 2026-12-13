package com.crestide.ui

import com.crestide.core.settings.SettingsBaseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBufferSyncTest {

    private fun input(rev: Long, hash: String, serialized: String) =
        SettingsBufferSyncState.Input(model = mapOf("k" to rev), revision = rev, hash = hash, serialized = serialized)

    // Condition A: dirty-skip sets state.pending AND surfaces in pendingSurfaces();
    // successful sync clears both — the two representations cannot diverge.
    @Test
    fun dirtySkipMarksPendingConsistentlyAndSuccessClearsBoth() {
        val sync = SettingsBufferSyncState<String>()
        sync.recordDelivery("A", mapOf("k" to 0), "H0")

        assertEquals(
            SettingsBufferSyncState.Decision.SkipDirtyPending,
            sync.decide("A", "H1", surfaceDirty = true)
        )
        assertTrue(sync.stateFor("A")!!.pending)
        assertEquals(setOf("A"), sync.pendingSurfaces())

        assertEquals(
            SettingsBufferSyncState.Decision.Push,
            sync.decide("A", "H1", surfaceDirty = false)
        )
        sync.onPushSuccess("A", "H1", mapOf("k" to 1))
        assertFalse(sync.stateFor("A")!!.pending)
        assertTrue(sync.pendingSurfaces().isEmpty())
        assertEquals(
            SettingsBufferSyncState.Decision.SkipSynced,
            sync.decide("A", "H1", surfaceDirty = false)
        )
    }

    // Rev 2 correction: global hash equality must not skip a pending dirty surface.
    @Test
    fun dirtySurfaceIsPendingThenSyncsOnDirtyClearWithoutNewRevision() {
        val sync = SettingsBufferSyncState<String>()
        sync.recordDelivery("A", mapOf("k" to 0), "H0")
        sync.recordDelivery("B", mapOf("k" to 0), "H0")
        var bDirty = true
        val pushes = mutableListOf<Pair<String, String>>()
        val snapshot = input(rev = 1, hash = "H1", serialized = "S1")

        val failed1 = sync.reconcileLoop(
            snapshotProvider = { snapshot },
            surfacesProvider = { listOf("A", "B") },
            isSurfaceDirty = { it == "B" && bDirty },
            pusher = { surface, text -> pushes.add(surface to text); true }
        )
        assertTrue(failed1.isEmpty())
        assertEquals(listOf("A" to "S1"), pushes)
        assertEquals(setOf("B"), sync.pendingSurfaces())
        assertEquals("H1", sync.lastSyncedHash)
        assertEquals(1L, sync.lastProcessedRevision)

        // B becomes clean; NO new revision (same snapshot). B must still sync.
        bDirty = false
        val failed2 = sync.reconcileLoop(
            snapshotProvider = { snapshot },
            surfacesProvider = { listOf("A", "B") },
            isSurfaceDirty = { it == "B" && bDirty },
            pusher = { surface, text -> pushes.add(surface to text); true }
        )
        assertTrue(failed2.isEmpty())
        assertEquals(listOf("A" to "S1", "B" to "S1"), pushes)
        assertTrue(sync.pendingSurfaces().isEmpty())
        assertEquals("H1", sync.stateFor("B")!!.lastDeliveredHash)
    }

    // Condition B: a newer revision landing mid-pass is reconciled in the same
    // bounded loop via a fresh snapshot, not by comparing lastProcessedRevision.
    @Test
    fun newerRevisionMidPassIsReconciledInSameLoop() {
        val sync = SettingsBufferSyncState<String>()
        sync.recordDelivery("A", mapOf("k" to 0), "H0")
        val snap1 = input(rev = 1, hash = "H1", serialized = "S1")
        val snap2 = input(rev = 2, hash = "H2", serialized = "S2")
        var providerCalls = 0
        val pushes = mutableListOf<String>()

        val failed = sync.reconcileLoop(
            snapshotProvider = {
                providerCalls++
                if (providerCalls <= 1) snap1 else snap2
            },
            surfacesProvider = { listOf("A") },
            isSurfaceDirty = { false },
            pusher = { _, text -> pushes.add(text); true }
        )
        assertTrue(failed.isEmpty())
        assertEquals(listOf("S1", "S2"), pushes)
        assertEquals(2L, sync.lastProcessedRevision)
        assertEquals("H2", sync.lastSyncedHash)
    }

    @Test
    fun pushFailureBlocksAdvanceAndRetrySucceedsLater() {
        val sync = SettingsBufferSyncState<String>()
        sync.recordDelivery("A", mapOf("k" to 0), "H0")
        val snapshot = input(rev = 1, hash = "H1", serialized = "S1")
        var failNext = true

        val failed1 = sync.reconcileLoop(
            snapshotProvider = { snapshot },
            surfacesProvider = { listOf("A") },
            isSurfaceDirty = { false },
            pusher = { _, _ -> if (failNext) false else true }
        )
        assertEquals(setOf("A"), failed1)
        assertEquals(-1L, sync.lastProcessedRevision)
        assertEquals(null, sync.lastSyncedHash)
        assertTrue(sync.stateFor("A")!!.pending)
        assertFalse(sync.retryExhausted("A", "H1"))

        failNext = false
        val failed2 = sync.reconcileLoop(
            snapshotProvider = { snapshot },
            surfacesProvider = { listOf("A") },
            isSurfaceDirty = { false },
            pusher = { _, _ -> true }
        )
        assertTrue(failed2.isEmpty())
        assertEquals(1L, sync.lastProcessedRevision)
        assertEquals("H1", sync.lastSyncedHash)
        assertFalse(sync.stateFor("A")!!.pending)
    }

    @Test
    fun untrustedSurfaceIsNeverPushed() {
        val sync = SettingsBufferSyncState<String>()
        sync.recordDelivery("A", null, null)
        assertTrue(sync.stateFor("A")!!.base is SettingsBaseState.UntrustedInvalidDisk)
        assertEquals(
            SettingsBufferSyncState.Decision.SkipDirtyPending,
            sync.decide("A", "H1", surfaceDirty = false)
        )
        assertTrue(sync.stateFor("A")!!.pending)
    }

    @Test
    fun unknownSurfaceIsSkippedAndClearedSurfaceForgetsBase() {
        val sync = SettingsBufferSyncState<String>()
        assertEquals(
            SettingsBufferSyncState.Decision.SkipUnknown,
            sync.decide("ghost", "H1", surfaceDirty = false)
        )
        sync.recordDelivery("A", mapOf("k" to 0), "H0")
        sync.clearSurface("A")
        assertEquals(SettingsBaseState.Missing, sync.baseStateFor("A"))
        assertEquals(
            SettingsBufferSyncState.Decision.SkipUnknown,
            sync.decide("A", "H1", surfaceDirty = false)
        )
    }
}
