package com.crestide.core.settings

import org.json.JSONArray
import org.json.JSONObject

/**
 * Base snapshot provenance for a three-way settings merge.
 *  - [Valid]: exact parsed content the editor buffer was loaded with.
 *  - [UntrustedInvalidDisk]: buffer was loaded from a settings.json that could
 *    not be parsed; it has no trustworthy base and may only take the recovery
 *    overlay path while disk remains invalid/missing.
 *  - [Missing]: no delivery was ever recorded for this buffer; merge is refused.
 */
sealed interface SettingsBaseState {
    data class Valid(val model: Map<String, Any>) : SettingsBaseState
    data object UntrustedInvalidDisk : SettingsBaseState
    data object Missing : SettingsBaseState
}

/**
 * Pure three-way merge of settings maps (base / disk / buffer).
 *
 * Per top-level key (recursing into plain objects, arrays are atomic):
 *  - disk == buffer                     -> that value
 *  - disk == base (buffer-only change)  -> buffer value (deletion included)
 *  - buffer == base (disk-only change)  -> disk value
 *  - otherwise both changed differently -> recurse for plain objects, else
 *    CONFLICT: merged takes the disk value, key path is reported, and
 *    [Result.nextBase] retains the OLD base entry for that key so a re-save
 *    with unchanged sides re-detects the same conflict (idempotent).
 * Keys in [forceEditorKeys] (dotted paths or top-level keys) resolve
 * buffer-wins and are never reported as conflicts.
 *
 * Inputs may contain JSONObject/JSONArray values; they are normalized to
 * plain maps/lists first. The result never aliases mutable input containers
 * beyond immutable scalars and JSONObject.NULL.
 */
object SettingsMerge {

    data class Result(
        val merged: Map<String, Any>,
        val conflicts: List<String>,
        val nextBase: Map<String, Any>
    )

    private object Absent

    fun threeWayMerge(
        base: Map<String, Any>,
        disk: Map<String, Any>,
        buffer: Map<String, Any>,
        forceEditorKeys: Set<String> = emptySet()
    ): Result {
        val conflicts = mutableListOf<String>()
        val (merged, nextBase) = mergeMaps(
            normalizeMap(base), normalizeMap(disk), normalizeMap(buffer),
            path = "", conflicts = conflicts, forceEditorKeys = forceEditorKeys
        )
        return Result(merged, conflicts, nextBase)
    }

    private fun mergeMaps(
        base: Map<String, Any>,
        disk: Map<String, Any>,
        buffer: Map<String, Any>,
        path: String,
        conflicts: MutableList<String>,
        forceEditorKeys: Set<String>
    ): Pair<Map<String, Any>, Map<String, Any>> {
        val merged = LinkedHashMap<String, Any>()
        val nextBase = LinkedHashMap<String, Any>()
        val keys = LinkedHashSet<String>().apply {
            addAll(base.keys); addAll(disk.keys); addAll(buffer.keys)
        }
        for (key in keys) {
            val childPath = if (path.isEmpty()) key else "$path.$key"
            val resolved = resolveValue(
                base = if (key in base) base[key] as Any else Absent,
                disk = if (key in disk) disk[key] as Any else Absent,
                buffer = if (key in buffer) buffer[key] as Any else Absent,
                path = childPath,
                conflicts = conflicts,
                forceEditorKeys = forceEditorKeys
            )
            if (resolved.value !== Absent) {
                merged[key] = resolved.value as Any
            }
            if (resolved.nextBase !== Absent) {
                nextBase[key] = resolved.nextBase as Any
            }
        }
        return Pair(merged, nextBase)
    }

    private data class Resolution(val value: Any, val nextBase: Any)

    private fun resolveValue(
        base: Any,
        disk: Any,
        buffer: Any,
        path: String,
        conflicts: MutableList<String>,
        forceEditorKeys: Set<String>
    ): Resolution {
        if (deepEquals(disk, buffer)) return Resolution(disk, disk)
        val forced = path in forceEditorKeys || path.substringBefore('.') in forceEditorKeys
        if (forced) return Resolution(buffer, buffer)
        if (deepEquals(base, disk)) return Resolution(buffer, buffer)
        if (deepEquals(base, buffer)) return Resolution(disk, disk)
        if (base is Map<*, *> && disk is Map<*, *> && buffer is Map<*, *>) {
            val (mergedSub, nextBaseSub) = mergeMaps(
                stringKeyed(base), stringKeyed(disk), stringKeyed(buffer),
                path, conflicts, forceEditorKeys
            )
            return Resolution(mergedSub, nextBaseSub)
        }
        conflicts.add(path)
        return Resolution(disk, base)
    }

    @Suppress("UNCHECKED_CAST")
    private fun stringKeyed(map: Map<*, *>): Map<String, Any> =
        map as Map<String, Any>

    fun deepEquals(a: Any?, b: Any?): Boolean {
        if (a === b) return true
        if (a === Absent || b === Absent) return false
        if (a is Number && b is Number) {
            val ad = a.toDouble()
            val bd = b.toDouble()
            if (!ad.isFinite() || !bd.isFinite()) return a == b
            val integral = ad % 1.0 == 0.0 && bd % 1.0 == 0.0
            return if (integral) a.toLong() == b.toLong() else ad == bd
        }
        if (a is Map<*, *> && b is Map<*, *>) {
            if (a.size != b.size) return false
            for ((k, v) in a) {
                if (k !in b || !deepEquals(v, b[k])) return false
            }
            return true
        }
        if (a is List<*> && b is List<*>) {
            if (a.size != b.size) return false
            for (i in a.indices) {
                if (!deepEquals(a[i], b[i])) return false
            }
            return true
        }
        return a == b
    }

    fun normalizeMap(map: Map<String, Any>): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for ((k, v) in map) {
            out[k] = normalizeValue(v) as Any
        }
        return out
    }

    /** Converts JSONObject/JSONArray containers to plain maps/lists; integral doubles to Int. */
    fun normalizeValue(value: Any?): Any? {
        if (value == null || value === JSONObject.NULL) return value ?: JSONObject.NULL
        return when (value) {
            is Map<*, *> -> {
                val out = LinkedHashMap<String, Any>()
                for ((k, v) in value) {
                    out[k.toString()] = (normalizeValue(v) ?: JSONObject.NULL) as Any
                }
                out
            }
            is JSONObject -> {
                val out = LinkedHashMap<String, Any>()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = (normalizeValue(value.opt(k)) ?: JSONObject.NULL) as Any
                }
                out
            }
            is JSONArray -> {
                val out = ArrayList<Any>()
                for (i in 0 until value.length()) {
                    out.add((normalizeValue(value.opt(i)) ?: JSONObject.NULL) as Any)
                }
                out
            }
            is List<*> -> ArrayList<Any>().apply {
                for (v in value) add((normalizeValue(v) ?: JSONObject.NULL) as Any)
            }
            is Array<*> -> ArrayList<Any>().apply {
                for (v in value) add((normalizeValue(v) ?: JSONObject.NULL) as Any)
            }
            is Double -> {
                if (value.isFinite() && value % 1.0 == 0.0 &&
                    value >= Int.MIN_VALUE && value <= Int.MAX_VALUE
                ) {
                    value.toInt()
                } else {
                    value
                }
            }
            else -> value
        }
    }
}
