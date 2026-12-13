package com.crestide.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMergeTest {

    private fun m(vararg pairs: Pair<String, Any>): Map<String, Any> = mapOf(*pairs)

    @Test
    fun diskOnlyChangeWins() {
        val r = SettingsMerge.threeWayMerge(m("a" to 1), m("a" to 2), m("a" to 1))
        assertEquals(2, r.merged["a"])
        assertTrue(r.conflicts.isEmpty())
        assertEquals(2, r.nextBase["a"])
    }

    @Test
    fun bufferOnlyChangeWins() {
        val r = SettingsMerge.threeWayMerge(m("a" to 1), m("a" to 1), m("a" to 3))
        assertEquals(3, r.merged["a"])
        assertTrue(r.conflicts.isEmpty())
        assertEquals(3, r.nextBase["a"])
    }

    @Test
    fun identicalBothSidesChangeIsNotConflict() {
        val r = SettingsMerge.threeWayMerge(m("a" to 1), m("a" to 2), m("a" to 2))
        assertEquals(2, r.merged["a"])
        assertTrue(r.conflicts.isEmpty())
    }

    @Test
    fun scalarConflictKeepsDiskAndRetainsOldBase() {
        val r = SettingsMerge.threeWayMerge(m("a" to 1), m("a" to 2), m("a" to 3))
        assertEquals(listOf("a"), r.conflicts)
        assertEquals(2, r.merged["a"])
        assertEquals(1, r.nextBase["a"])
    }

    @Test
    fun deleteVsModifyIsConflict() {
        val r = SettingsMerge.threeWayMerge(m("a" to 1), m("a" to 2), emptyMap())
        assertEquals(listOf("a"), r.conflicts)
        assertEquals(2, r.merged["a"])
        assertEquals(1, r.nextBase["a"])
    }

    @Test
    fun deleteVsUnchangedDeletes() {
        val r = SettingsMerge.threeWayMerge(m("a" to 1, "b" to 1), m("a" to 1, "b" to 1), m("b" to 1))
        assertFalse(r.merged.containsKey("a"))
        assertTrue(r.conflicts.isEmpty())
        assertFalse(r.nextBase.containsKey("a"))
    }

    @Test
    fun addAddDifferentConflictsAddAddSameWins() {
        val conflict = SettingsMerge.threeWayMerge(emptyMap(), m("a" to 1), m("a" to 2))
        assertEquals(listOf("a"), conflict.conflicts)
        assertEquals(1, conflict.merged["a"])

        val same = SettingsMerge.threeWayMerge(emptyMap(), m("a" to 1), m("a" to 1))
        assertTrue(same.conflicts.isEmpty())
        assertEquals(1, same.merged["a"])
    }

    @Test
    fun nestedObjectsMergeRecursivelyWithDottedConflictPath() {
        val base = m("obj" to m("x" to 1, "y" to 1))
        val disk = m("obj" to m("x" to 2, "y" to 1))
        val buffer = m("obj" to m("x" to 3, "y" to 9))
        val r = SettingsMerge.threeWayMerge(base, disk, buffer)
        assertEquals(listOf("obj.x"), r.conflicts)
        val mergedObj = r.merged["obj"] as Map<*, *>
        assertEquals(2, mergedObj["x"])
        assertEquals(9, mergedObj["y"])
        val nextBaseObj = r.nextBase["obj"] as Map<*, *>
        assertEquals(1, nextBaseObj["x"])
        assertEquals(9, nextBaseObj["y"])
    }

    @Test
    fun arraysAreAtomic() {
        val r = SettingsMerge.threeWayMerge(
            m("a" to listOf(1, 2)), m("a" to listOf(1, 3)), m("a" to listOf(1, 4))
        )
        assertEquals(listOf("a"), r.conflicts)
        assertEquals(listOf(1, 3), r.merged["a"])
    }

    @Test
    fun unknownKeysFromEitherSideSurvive() {
        val r = SettingsMerge.threeWayMerge(
            m("a" to 1),
            m("a" to 1, "custom.disk" to true),
            m("a" to 1, "custom.buffer" to "x")
        )
        assertEquals(true, r.merged["custom.disk"])
        assertEquals("x", r.merged["custom.buffer"])
        assertTrue(r.conflicts.isEmpty())
    }

    @Test
    fun forcedEditorKeysResolveBufferWins() {
        val byPath = SettingsMerge.threeWayMerge(
            m("a" to 1), m("a" to 2), m("a" to 3), forceEditorKeys = setOf("a")
        )
        assertEquals(3, byPath.merged["a"])
        assertTrue(byPath.conflicts.isEmpty())
        assertEquals(3, byPath.nextBase["a"])
    }

    @Test
    fun integralNumberTypesCompareEqualAcrossIntLongDouble() {
        val r = SettingsMerge.threeWayMerge(m("a" to 1), m("a" to 2L), m("a" to 2.0))
        assertTrue(r.conflicts.isEmpty())
        assertEquals(2L, r.merged["a"])
    }
}
