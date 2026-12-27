package com.crestide.core.extensions.marketplace

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTPS client for the static registry index on GitHub Pages
 * (`https://crest-ide.github.io/Extensions-Registry/registry.json`).
 *
 * Security posture: redirects are followed manually (max [MAX_REDIRECTS]),
 * every hop must stay on the pinned HTTPS host — no downgrade, no foreign
 * hosts, no credentials. The response body is capped at [MAX_INDEX_BYTES]
 * while streaming. Structure mirrors the codebase's existing
 * `HttpURLConnection` precedent (`RootfsManager`) with stricter redirect rules.
 */
open class ExtensionRegistryClient {

    /** Fetches and returns the raw index JSON text. Throws [IOException] on any failure. */
    open fun fetchIndexJson(): String {
        var currentUrl = INDEX_URL
        var redirectCount = 0
        while (true) {
            val url = URL(currentUrl)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = connection.responseCode
                when (code) {
                    in 300..399 -> {
                        if (redirectCount >= MAX_REDIRECTS) {
                            throw IOException("Too many redirects from registry")
                        }
                        val location = connection.getHeaderField("Location")
                            ?: throw IOException("HTTP redirect without Location (code $code)")
                        currentUrl = validateRedirectTarget(url, location).toString()
                        redirectCount++
                    }
                    in 200..299 -> return readCapped(connection)
                    else -> throw IOException("Registry HTTP $code: ${connection.responseMessage}")
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun readCapped(connection: HttpURLConnection): String {
        val declared = connection.contentLengthLong
        if (declared > MAX_INDEX_BYTES) {
            throw IOException("Registry index too large ($declared bytes)")
        }
        val out = java.io.ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > MAX_INDEX_BYTES) {
                    throw IOException("Registry index exceeds $MAX_INDEX_BYTES bytes")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toString("UTF-8")
    }

    companion object {
        const val INDEX_URL = "https://crest-ide.github.io/Extensions-Registry/registry.json"
        const val INDEX_HOST = "crest-ide.github.io"
        const val MAX_INDEX_BYTES = 5L * 1024 * 1024
        const val MAX_REDIRECTS = 5
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        private const val USER_AGENT = "CrestIDE-ExtensionRegistry/1.0"

        /**
         * Resolve a redirect Location against [current] and require it to stay
         * on the pinned HTTPS registry host. Pure function (unit-testable).
         */
        fun validateRedirectTarget(current: URL, location: String): URL {
            val target = URL(current, location)
            require(target.protocol == "https") { "Registry redirect must use HTTPS: $location" }
            require(target.host == INDEX_HOST) { "Registry redirect to unexpected host: ${target.host}" }
            require(target.userInfo == null) { "Registry redirect must not carry credentials" }
            require(target.port == -1 || target.port == 443) { "Registry redirect port not allowed" }
            return target
        }
    }
}
