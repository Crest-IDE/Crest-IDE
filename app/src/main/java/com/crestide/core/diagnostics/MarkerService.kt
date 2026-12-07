package com.crestide.core.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class MarkerSeverity(val value: Int) {
    HINT(1),
    INFO(2),
    WARNING(4),
    ERROR(8);

    companion object {
        fun fromValue(value: Int): MarkerSeverity =
            entries.firstOrNull { it.value == value } ?: ERROR

        fun fromLspSeverity(lspSeverity: Int): MarkerSeverity = when (lspSeverity) {
            1 -> ERROR
            2 -> WARNING
            3 -> INFO
            4 -> HINT
            else -> ERROR
        }
    }
}

data class MarkerData(
    val severity: MarkerSeverity,
    val message: String,
    val startLineNumber: Int,
    val startColumn: Int,
    val endLineNumber: Int,
    val endColumn: Int,
    val source: String = "",
    val code: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("severity", severity.value)
        put("message", message)
        put("startLineNumber", startLineNumber)
        put("startColumn", startColumn)
        put("endLineNumber", endLineNumber)
        put("endColumn", endColumn)
        if (source.isNotEmpty()) put("source", source)
        if (code.isNotEmpty()) put("code", code)
    }

    companion object {
        fun fromJson(obj: JSONObject): MarkerData {
            val startLine = obj.optInt("startLineNumber", 1).coerceAtLeast(1)
            val startCol = obj.optInt("startColumn", 1).coerceAtLeast(1)
            val endLine = obj.optInt("endLineNumber", startLine).coerceAtLeast(startLine)
            val endCol = obj.optInt("endColumn", startCol + 1).coerceAtLeast(1)
            return MarkerData(
                severity = MarkerSeverity.fromValue(obj.optInt("severity", MarkerSeverity.ERROR.value)),
                message = obj.optString("message", ""),
                startLineNumber = startLine,
                startColumn = startCol,
                endLineNumber = endLine,
                endColumn = endCol,
                source = obj.optString("source", ""),
                code = obj.optString("code", "")
            )
        }
    }
}

/**
 * Central owner-scoped marker store modeled after VS Code's `MarkerService`.
 * Aggregates diagnostics from multiple independent owners (extensions/LSPs) per resource URI.
 */
class MarkerService {
    private val dataByOwner = ConcurrentHashMap<String, ConcurrentHashMap<String, List<MarkerData>>>()
    private val listeners = CopyOnWriteArrayList<(Set<String>) -> Unit>()

    fun addListener(listener: (Set<String>) -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    fun changeOne(owner: String, uri: String, markers: List<MarkerData>) {
        val normUri = normalizeUri(uri)
        if (normUri.isEmpty()) return
        val ownerMap = dataByOwner.computeIfAbsent(owner) { ConcurrentHashMap() }
        if (markers.isEmpty()) {
            val removed = ownerMap.remove(normUri)
            if (ownerMap.isEmpty()) {
                dataByOwner.remove(owner, ownerMap)
            }
            if (removed != null) {
                notifyListeners(setOf(normUri))
            }
        } else {
            ownerMap[normUri] = markers.toList()
            notifyListeners(setOf(normUri))
        }
    }

    fun changeMany(owner: String, entries: List<Pair<String, List<MarkerData>>>) {
        if (entries.isEmpty()) return
        val changedUris = linkedSetOf<String>()
        val ownerMap = dataByOwner.computeIfAbsent(owner) { ConcurrentHashMap() }
        for ((uri, markers) in entries) {
            val normUri = normalizeUri(uri)
            if (normUri.isEmpty()) continue
            if (markers.isEmpty()) {
                if (ownerMap.remove(normUri) != null) {
                    changedUris.add(normUri)
                }
            } else {
                ownerMap[normUri] = markers.toList()
                changedUris.add(normUri)
            }
        }
        if (ownerMap.isEmpty()) {
            dataByOwner.remove(owner, ownerMap)
        }
        if (changedUris.isNotEmpty()) {
            notifyListeners(changedUris)
        }
    }

    fun clearOwner(owner: String) {
        val removed = dataByOwner.remove(owner) ?: return
        val changedUris = removed.keys.toSet()
        if (changedUris.isNotEmpty()) {
            notifyListeners(changedUris)
        }
    }

    fun clearOwnersByPrefix(prefix: String) {
        val matchingOwners = dataByOwner.keys.filter { it.startsWith(prefix) }
        if (matchingOwners.isEmpty()) return
        val changedUris = linkedSetOf<String>()
        for (owner in matchingOwners) {
            dataByOwner.remove(owner)?.keys?.let { changedUris.addAll(it) }
        }
        if (changedUris.isNotEmpty()) {
            notifyListeners(changedUris)
        }
    }

    fun read(uri: String? = null, owner: String? = null): List<MarkerData> {
        val normUri = uri?.let { normalizeUri(it) }
        val result = mutableListOf<MarkerData>()
        if (owner != null) {
            val ownerMap = dataByOwner[owner] ?: return emptyList()
            if (normUri != null) {
                result.addAll(ownerMap[normUri].orEmpty())
            } else {
                ownerMap.values.forEach { result.addAll(it) }
            }
            return result
        }
        for (ownerMap in dataByOwner.values) {
            if (normUri != null) {
                result.addAll(ownerMap[normUri].orEmpty())
            } else {
                ownerMap.values.forEach { result.addAll(it) }
            }
        }
        return result
    }

    fun readJsonForUri(uri: String): JSONArray {
        val arr = JSONArray()
        read(uri = uri).forEach { arr.put(it.toJson()) }
        return arr
    }

    private fun notifyListeners(uris: Set<String>) {
        listeners.forEach { listener ->
            runCatching { listener(uris) }
        }
    }

    companion object {
        fun normalizeUri(uri: String): String {
            var normalized = uri.trim()
            if (normalized.startsWith("file://")) {
                normalized = normalized.removePrefix("file://")
            }
            if (normalized.startsWith("/data/user/0/")) {
                normalized = normalized.replaceFirst("/data/user/0/", "/data/data/")
            }
            return normalized
        }
    }
}
