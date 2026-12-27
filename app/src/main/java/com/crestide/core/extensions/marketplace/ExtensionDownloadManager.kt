package com.crestide.core.extensions.marketplace

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads a registry `.cpm` package into app-private temporary storage.
 *
 * Security posture (mirrors the registry validator's download rules):
 * - First hop must be the declared `https://github.com/<owner>/<repo>/releases/download/v<version>/<file>.cpm`.
 * - Redirects are followed manually (max [MAX_REDIRECTS]); every hop must be
 *   HTTPS, credential-free, port 443, on `github.com` or GitHub's asset CDN hosts.
 * - Streaming aborts as soon as more than the expected size (hard-capped at
 *   [MAX_PACKAGE_BYTES]) has arrived; `Content-Length` is pre-checked when present.
 * - The `.part` file is deleted on every failure/cancellation path; a completed
 *   download is promoted by rename within the download directory, never into
 *   the installed-extensions directory.
 *
 * [connectionFactory] exists for tests (fake connections); production uses
 * plain [HttpURLConnection] like the codebase's existing download precedent.
 */
open class ExtensionDownloadManager(
    private val downloadDir: File,
    private val connectionFactory: (URL) -> HttpURLConnection = { url ->
        (url.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/octet-stream")
        }
    }
) {
    open suspend fun download(
        downloadUrl: String,
        expectedVersion: String,
        expectedRepository: String,
        expectedSizeBytes: Long,
        fileName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        val expectedOwnerRepo = parseGithubOwnerRepo(expectedRepository)
            ?: throw IOException("Invalid declared repository: $expectedRepository")
        validateInitialUrl(downloadUrl, expectedVersion, expectedOwnerRepo)

        downloadDir.mkdirs()
        val partFile = File(downloadDir, "$fileName.part")
        val finalFile = File(downloadDir, fileName)
        var connection: HttpURLConnection? = null
        try {
            var currentUrl = downloadUrl
            var redirectCount = 0
            var downloaded = 0L
            val cap = minOf(expectedSizeBytes, MAX_PACKAGE_BYTES)

            while (true) {
                coroutineContext.ensureActive()
                val url = URL(currentUrl)
                connection = connectionFactory(url)
                val code = connection.responseCode
                when (code) {
                    in 300..399 -> {
                        if (redirectCount >= MAX_REDIRECTS) {
                            throw IOException("Too many redirects downloading package")
                        }
                        if (redirectCount == 0 && url.host != "github.com") {
                            throw IOException("Unexpected initial download host: ${url.host}")
                        }
                        val location = connection.getHeaderField("Location")
                            ?: throw IOException("HTTP redirect without Location (code $code)")
                        currentUrl = validateRedirectTarget(URL(currentUrl), location).toString()
                        redirectCount++
                        connection.disconnect()
                        connection = null
                    }
                    in 200..299 -> {
                        val declared = connection.contentLengthLong
                        if (declared > cap) {
                            throw IOException("Package larger than expected ($declared > $cap bytes)")
                        }
                        downloaded = streamToPartFile(connection, partFile, cap, onProgress)
                        break
                    }
                    else -> throw IOException("Package download HTTP $code: ${connection.responseMessage}")
                }
            }
            if (downloaded != expectedSizeBytes) {
                throw IOException(
                    "Incomplete package download: expected $expectedSizeBytes bytes, received $downloaded"
                )
            }
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            finalFile
        } catch (cancelled: CancellationException) {
            partFile.delete()
            throw cancelled
        } catch (err: Exception) {
            partFile.delete()
            throw err
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun streamToPartFile(
        connection: HttpURLConnection,
        partFile: File,
        cap: Long,
        onProgress: (Long, Long) -> Unit
    ): Long {
        var total = 0L
        connection.inputStream.use { input ->
            partFile.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > cap) {
                        throw IOException("Package download exceeds expected size ($cap bytes)")
                    }
                    out.write(buffer, 0, read)
                    onProgress(total, cap)
                }
                out.flush()
            }
        }
        return total
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val MAX_REDIRECTS = 6
        const val MAX_PACKAGE_BYTES = 100L * 1024 * 1024
        private const val USER_AGENT = "CrestIDE-ExtensionRegistry/1.0"

        private val ALLOWED_REDIRECT_HOSTS = setOf(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com"
        )

        /** First-hop validation: exact declared repository release-asset URL for [expectedVersion]. */
        fun validateInitialUrl(urlText: String, expectedVersion: String, ownerRepo: Pair<String, String>) {
            val url = runCatching { URL(urlText) }.getOrThrow()
            require(url.protocol == "https") { "Package URL must use HTTPS" }
            require(url.host == "github.com") { "Package URL must be on github.com" }
            require(url.userInfo == null && (url.port == -1 || url.port == 443)) {
                "Package URL must not carry credentials or non-standard ports"
            }
            require(url.query == null && url.ref == null) { "Package URL must not carry query/fragment" }
            val parts = url.path.split("/").filter { it.isNotEmpty() }
            require(parts.size == 6 && parts[2] == "releases" && parts[3] == "download") {
                "Package URL is not a GitHub release download URL"
            }
            require(parts[0].lowercase(java.util.Locale.ROOT) == ownerRepo.first &&
                parts[1].lowercase(java.util.Locale.ROOT) == ownerRepo.second) {
                "Package URL repository does not match declared repository"
            }
            require(parts[4] == "v$expectedVersion") { "Package URL tag must be v$expectedVersion" }
            require(parts[5].endsWith(".cpm")) { "Package URL must point to a .cpm file" }
        }

        /** Later-hop validation: any allowlisted GitHub host over HTTPS, no credentials. */
        fun validateRedirectTarget(current: URL, location: String): URL {
            val target = URL(current, location)
            require(target.protocol == "https") { "Redirect must use HTTPS: $location" }
            require(target.host in ALLOWED_REDIRECT_HOSTS) {
                "Redirect to unexpected host: ${target.host}"
            }
            require(target.userInfo == null) { "Redirect must not carry credentials" }
            require(target.port == -1 || target.port == 443) { "Redirect port not allowed" }
            return target
        }

        fun parseGithubOwnerRepo(urlText: String): Pair<String, String>? {
            val parsed = runCatching { URL(urlText) }.getOrNull() ?: return null
            if (parsed.protocol != "https" || parsed.host != "github.com") return null
            if (parsed.userInfo != null || parsed.port != -1 || parsed.query != null || parsed.ref != null) {
                return null
            }
            val parts = parsed.path.split("/").filter { it.isNotEmpty() }
            if (parts.size != 2) return null
            val (owner, repo) = parts
            if (!Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?$").matches(owner)) return null
            if (repo.endsWith(".git") || repo in listOf(".", "..")) return null
            return owner.lowercase(java.util.Locale.ROOT) to repo.lowercase(java.util.Locale.ROOT)
        }
    }
}
