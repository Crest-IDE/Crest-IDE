package com.crestide.core.extensions.marketplace

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.RegistryCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionRegistryParserTest {

    private val parser = ExtensionRegistryParser()

    private fun entryJson(
        id: String = "acme.hello",
        sha: String = "a".repeat(64),
        caps: String = "[\"commands\"]",
        downloadUrl: String? = null,
        version: String = "1.2.0",
        yanked: Boolean = false,
        extraTopLevel: String = ""
    ): String {
        val url = downloadUrl
            ?: "https://github.com/acme/crest-hello/releases/download/v$version/acme.hello-$version.cpm"
        return """
        {
          "registrySchemaVersion": 1,
          "id": "$id",
          "name": "Hello",
          "publisher": "acme",
          "description": "Says hello",
          "category": "extension",
          "tags": ["hello", "demo"],
          "license": "MIT",
          "repository": "https://github.com/acme/crest-hello",
          "homepage": "https://example.com/hello",
          $extraTopLevel
          "latestVersion": {
            "version": "$version",
            "publishedAt": "2026-01-01T00:00:00Z",
            "downloadUrl": "$url",
            "sha256": "$sha",
            "sizeBytes": 12345,
            "manifestSchemaVersion": 1,
            "capabilities": $caps,
            "minCrestVersion": "0.2.0",
            "maxCrestVersion": null,
            "changelogUrl": "https://github.com/acme/crest-hello/releases/tag/v$version",
            "yanked": $yanked
          }
        }
        """.trimIndent()
    }

    private fun indexJson(vararg entries: String): String =
        """{"registrySchemaVersion":1,"generatedAt":"2026-01-02T00:00:00Z","extensions":[${entries.joinToString(",")}],"yanked":["old.ext@0.1.0"]}"""

    @Test
    fun `valid index parses entries and yanked refs`() {
        val parsed = parser.parseIndex(indexJson(entryJson())).getOrThrow()
        assertEquals("2026-01-02T00:00:00Z", parsed.generatedAt)
        assertEquals(setOf("old.ext@0.1.0"), parsed.yankedRefs)
        assertEquals(1, parsed.extensions.size)
        val entry = parsed.extensions.single()
        assertEquals("acme.hello", entry.id)
        assertEquals(RegistryCategory.EXTENSION, entry.category)
        assertEquals(listOf("hello", "demo"), entry.tags)
        assertEquals("https://example.com/hello", entry.homepage)
        assertEquals("1.2.0", entry.latestVersion.version)
        assertEquals(12345L, entry.latestVersion.sizeBytes)
        assertEquals(listOf(ExtensionCapability.COMMANDS), entry.latestVersion.capabilities)
        assertEquals("0.2.0", entry.latestVersion.minCrestVersion)
        assertEquals(null, entry.latestVersion.maxCrestVersion)
    }

    @Test
    fun `missing optional metadata parses as nulls`() {
        val json = indexJson(entryJson()).replace(""""homepage": "https://example.com/hello",""", "")
        val parsed = parser.parseIndex(json).getOrThrow()
        assertEquals(null, parsed.extensions.single().homepage)
    }

    @Test
    fun `malformed json and wrong schema version fail`() {
        assertTrue(parser.parseIndex("{not json").isFailure)
        assertTrue(
            parser.parseIndex("""{"registrySchemaVersion":2,"extensions":[]}""").isFailure
        )
        assertTrue(parser.parseIndex("""{"registrySchemaVersion":1}""").isFailure)
    }

    @Test
    fun `invalid entries are skipped while valid siblings parse`() {
        val parsed = parser.parseIndex(
            indexJson(
                entryJson(id = "acme.badsha", sha = "XYZ"),
                entryJson(id = "acme.badcap", caps = "[\"root:all\"]"),
                entryJson(id = "acme.yanked", yanked = true),
                entryJson(
                    id = "acme.wrongrepo",
                    downloadUrl = "https://github.com/other/repo/releases/download/v1.2.0/x.cpm"
                ),
                entryJson()
            )
        ).getOrThrow()
        assertEquals(listOf("acme.hello"), parsed.extensions.map { it.id })
    }

    @Test
    fun `case-insensitive duplicate ids keep first only`() {
        val parsed = parser.parseIndex(
            indexJson(entryJson(id = "Acme.Hello"), entryJson(id = "acme.hello"))
        ).getOrThrow()
        assertEquals(listOf("Acme.Hello"), parsed.extensions.map { it.id })
    }

    @Test
    fun `empty registry parses to empty list`() {
        val parsed = parser.parseIndex(
            """{"registrySchemaVersion":1,"generatedAt":"2026-01-02T00:00:00Z","extensions":[],"yanked":[]}"""
        ).getOrThrow()
        assertTrue(parsed.extensions.isEmpty())
        assertTrue(parsed.yankedRefs.isEmpty())
    }

    @Test
    fun `redirect targets must stay on the pinned https host`() {
        val base = java.net.URL(ExtensionRegistryClient.INDEX_URL)
        val ok = ExtensionRegistryClient.validateRedirectTarget(base, "/Extensions-Registry/registry.json")
        assertEquals("crest-ide.github.io", ok.host)
        assertTrue(
            runCatching {
                ExtensionRegistryClient.validateRedirectTarget(base, "https://evil.example/x")
            }.isFailure
        )
        assertTrue(
            runCatching {
                ExtensionRegistryClient.validateRedirectTarget(base, "http://crest-ide.github.io/x")
            }.isFailure
        )
        assertTrue(
            runCatching {
                ExtensionRegistryClient.validateRedirectTarget(base, "https://user@crest-ide.github.io/x")
            }.isFailure
        )
    }
}
