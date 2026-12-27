package com.crestide.core.extensions.marketplace

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ParsedRegistryIndex
import com.crestide.core.extensions.model.RegistryCategory
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.core.extensions.model.RegistryVersion
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

/**
 * Parses and validates the registry index (`registry.json`) produced by the
 * Extensions-Registry builder. Mirrors the registry's own JSON Schema
 * semantics client-side (defense in depth against a compromised/malformed
 * index):
 *
 * - Whole-document failures (not JSON, wrong `registrySchemaVersion`,
 *   non-array `extensions`) reject the index.
 * - Invalid individual entries are skipped (never rendered), including
 *   entries with bad IDs, non-SemVer versions, malformed SHA-256/sizes,
 *   unknown categories/capabilities, yanked latest versions, case-insensitive
 *   duplicate IDs, or download URLs that don't match the declared
 *   `https://github.com/<owner>/<repo>/releases/download/v<version>/<file>.cpm`
 *   form for the declared repository.
 *
 * Remote text is treated purely as display data.
 */
class ExtensionRegistryParser {

    fun parseIndex(jsonText: String): Result<ParsedRegistryIndex> = runCatching {
        val root = JSONObject(jsonText)
        val schemaVersion = root.optInt("registrySchemaVersion", -1)
        require(schemaVersion == SUPPORTED_SCHEMA_VERSION) {
            "Unsupported registrySchemaVersion: $schemaVersion"
        }
        val rawExtensions = root.optJSONArray("extensions")
            ?: throw IllegalArgumentException("Registry index is missing 'extensions'")

        val extensions = mutableListOf<RegistryExtension>()
        val seenIds = HashSet<String>()
        for (i in 0 until rawExtensions.length()) {
            val entry = parseEntry(rawExtensions.optJSONObject(i) ?: continue) ?: continue
            if (!seenIds.add(entry.id.lowercase(java.util.Locale.ROOT))) continue
            extensions += entry
        }

        val yankedRefs = HashSet<String>()
        val rawYanked = root.optJSONArray("yanked")
        if (rawYanked != null) {
            for (i in 0 until rawYanked.length()) {
                val ref = rawYanked.optString(i).trim()
                if (ref.isNotEmpty()) yankedRefs += ref
            }
        }

        ParsedRegistryIndex(
            generatedAt = root.optString("generatedAt").trim().takeIf { it.isNotEmpty() },
            extensions = extensions,
            yankedRefs = yankedRefs
        )
    }

    private fun parseEntry(root: JSONObject): RegistryExtension? {
        val id = root.optString("id").trim()
        if (!isValidId(id)) return null
        val name = root.optString("name").trim()
        if (name.isEmpty()) return null
        val category = RegistryCategory.fromValue(root.optString("category")) ?: return null
        val repository = root.optString("repository").trim()
        val repoOwnerRepo = parseGithubOwnerRepo(repository) ?: return null
        val latest = parseLatestVersion(root.optJSONObject("latestVersion") ?: return null, repoOwnerRepo)
            ?: return null

        return RegistryExtension(
            id = id,
            name = name,
            publisher = root.optString("publisher").trim(),
            description = root.optString("description").trim(),
            category = category,
            tags = parseStringList(root.optJSONArray("tags")),
            license = root.optString("license").trim(),
            repository = repository,
            homepage = httpsUrlOrNull(root.optString("homepage")),
            latestVersion = latest
        )
    }

    private fun parseLatestVersion(
        root: JSONObject,
        repoOwnerRepo: Pair<String, String>
    ): RegistryVersion? {
        if (root.optBoolean("yanked", false)) return null
        val version = root.optString("version").trim()
        if (!SEMVER_REGEX.matches(version)) return null
        if (root.optInt("manifestSchemaVersion", -1) != 1) return null

        val publishedAt = root.optString("publishedAt").trim()
        if (!ISO_DATE_TIME_REGEX.matches(publishedAt)) return null

        val sha256 = root.optString("sha256").trim()
        if (!SHA256_REGEX.matches(sha256)) return null

        val sizeBytes = root.optLong("sizeBytes", -1)
        if (sizeBytes !in 1..MAX_PACKAGE_BYTES) return null

        val downloadUrl = root.optString("downloadUrl").trim()
        if (!isValidDownloadUrl(downloadUrl, version, repoOwnerRepo)) return null

        val capabilities = mutableListOf<ExtensionCapability>()
        val rawCaps = root.optJSONArray("capabilities") ?: JSONArray()
        for (i in 0 until rawCaps.length()) {
            val cap = ExtensionCapability.fromId(rawCaps.optString(i).trim()) ?: return null
            if (cap !in capabilities) capabilities += cap
        }

        val minCrestVersion = root.optString("minCrestVersion").trim().takeIf { it.isNotEmpty() }
        if (minCrestVersion != null && !SEMVER_REGEX.matches(minCrestVersion)) return null
        val maxCrestVersion = if (root.isNull("maxCrestVersion")) {
            null
        } else {
            root.optString("maxCrestVersion").trim().takeIf { it.isNotEmpty() }
        }
        if (maxCrestVersion != null && !SEMVER_REGEX.matches(maxCrestVersion)) return null

        return RegistryVersion(
            version = version,
            publishedAt = publishedAt,
            downloadUrl = downloadUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            manifestSchemaVersion = 1,
            capabilities = capabilities,
            minCrestVersion = minCrestVersion,
            maxCrestVersion = maxCrestVersion,
            changelogUrl = httpsUrlOrNull(root.optString("changelogUrl"))
        )
    }

    private fun parseStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val value = array.optString(i).trim()
                if (value.isNotEmpty()) add(value)
            }
        }
    }

    private fun isValidId(id: String): Boolean {
        if (!ID_REGEX.matches(id)) return false
        if (id.contains("..")) return false
        return id.split('.').all { it.isNotEmpty() }
    }

    /** Canonical `https://github.com/<owner>/<repo>` (no trailing slash/.git/query). */
    private fun parseGithubOwnerRepo(url: String): Pair<String, String>? {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return null
        if (parsed.protocol != "https" || parsed.host != "github.com") return null
        if (parsed.userInfo != null || parsed.port != -1 || parsed.query != null || parsed.ref != null) {
            return null
        }
        val parts = parsed.path.split("/").filter { it.isNotEmpty() }
        if (parts.size != 2) return null
        val (owner, repo) = parts
        if (!OWNER_REGEX.matches(owner) || repo.endsWith(".git") || repo in listOf(".", "..")) {
            return null
        }
        return owner.lowercase(java.util.Locale.ROOT) to repo.lowercase(java.util.Locale.ROOT)
    }

    private fun isValidDownloadUrl(url: String, version: String, repoOwnerRepo: Pair<String, String>): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        if (parsed.protocol != "https" || parsed.host != "github.com") return false
        if (parsed.userInfo != null || parsed.port != -1 || parsed.query != null || parsed.ref != null) {
            return false
        }
        val parts = parsed.path.split("/").filter { it.isNotEmpty() }
        // /<owner>/<repo>/releases/download/<tag>/<file>.cpm
        if (parts.size != 6 || parts[2] != "releases" || parts[3] != "download") return false
        if (parts[0].lowercase(java.util.Locale.ROOT) != repoOwnerRepo.first) return false
        if (parts[1].lowercase(java.util.Locale.ROOT) != repoOwnerRepo.second) return false
        if (parts[4] != "v$version") return false
        val fileName = parts[5]
        return fileName.endsWith(".cpm") && !fileName.contains("%") && !fileName.contains("..")
    }

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1
        const val MAX_PACKAGE_BYTES = 100L * 1024 * 1024

        private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")
        private val OWNER_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?$")
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val SEMVER_REGEX = Regex(
            """^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)""" +
                """(?:-((?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\.(?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?""" +
                """(?:\+([0-9a-zA-Z-]+(?:\.[0-9a-zA-Z-]+)*))?$"""
        )
        private val ISO_DATE_TIME_REGEX = Regex(
            """^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$"""
        )
    }
}

/** Returns the URL only if it is a credential-free https URL; else null. */
internal fun httpsUrlOrNull(raw: String?): String? {
    val value = raw?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
    val parsed = runCatching { URL(value) }.getOrNull() ?: return null
    if (parsed.protocol != "https" || parsed.host.isEmpty() || parsed.userInfo != null) return null
    return value
}
