package com.crestide.core.extensions.marketplace

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class ExtensionDownloadManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeConnection(
        url: URL,
        val code: Int,
        val body: ByteArray = byteArrayOf(),
        val headers: Map<String, String> = emptyMap(),
        val failAfter: Int = -1
    ) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = code
        override fun getHeaderField(name: String?): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        override fun getContentLengthLong(): Long = body.size.toLong()
        override fun getInputStream(): InputStream =
            if (failAfter >= 0) FailingInputStream(body, failAfter) else ByteArrayInputStream(body)
    }

    private class FailingInputStream(
        private val data: ByteArray,
        private val failAfter: Int
    ) : InputStream() {
        private var pos = 0
        override fun read(): Int {
            if (pos >= failAfter) throw IOException("interrupted")
            if (pos >= data.size) return -1
            return data[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= failAfter) throw IOException("interrupted")
            val n = minOf(len, data.size - pos, failAfter - pos)
            if (n <= 0) return -1
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }

    private val releaseUrl =
        "https://github.com/acme/crest-hello/releases/download/v1.0.0/acme.hello-1.0.0.cpm"
    private val repo = "https://github.com/acme/crest-hello"

    private fun manager(routes: Map<String, FakeConnection>, dir: File) =
        ExtensionDownloadManager(dir) { url ->
            routes[url.toString()] ?: error("unexpected url $url")
        }

    @Test
    fun `successful download writes file and reports progress`() = runBlocking {
        val dir = tempFolder.newFolder("dl")
        val body = "package-bytes".toByteArray()
        val mgr = manager(mapOf(releaseUrl to FakeConnection(URL(releaseUrl), 200, body)), dir)
        var lastProgress = 0L
        val file = mgr.download(releaseUrl, "1.0.0", repo, body.size.toLong(), "pkg.cpm") { done, _ ->
            lastProgress = done
        }
        assertArrayEquals(body, file.readBytes())
        assertEquals(body.size.toLong(), lastProgress)
        assertEquals(listOf("pkg.cpm"), dir.listFiles()!!.map { it.name })
    }

    @Test
    fun `http failure and interrupted download clean up`() = runBlocking {
        val dir = tempFolder.newFolder("dl")
        val notFound = manager(mapOf(releaseUrl to FakeConnection(URL(releaseUrl), 404)), dir)
        assertTrue(
            runCatching {
                notFound.download(releaseUrl, "1.0.0", repo, 10, "pkg.cpm")
            }.isFailure
        )

        val body = ByteArray(100) { 1 }
        val interrupted = manager(
            mapOf(releaseUrl to FakeConnection(URL(releaseUrl), 200, body, failAfter = 10)), dir
        )
        assertTrue(
            runCatching {
                interrupted.download(releaseUrl, "1.0.0", repo, body.size.toLong(), "pkg.cpm")
            }.isFailure
        )
        assertEquals(emptyList<String>(), dir.listFiles()!!.map { it.name })
    }

    @Test
    fun `redirects only to allowlisted hosts`() = runBlocking {
        val dir = tempFolder.newFolder("dl")
        val body = "ok".toByteArray()
        val cdn = "https://objects.githubusercontent.com/release/abc?sig=x"
        val routes = mapOf(
            releaseUrl to FakeConnection(
                URL(releaseUrl), 302, headers = mapOf("Location" to cdn)
            ),
            cdn to FakeConnection(URL(cdn), 200, body)
        )
        val file = manager(routes, dir).download(releaseUrl, "1.0.0", repo, body.size.toLong(), "pkg.cpm")
        assertArrayEquals(body, file.readBytes())

        val evilRoutes = mapOf(
            releaseUrl to FakeConnection(
                URL(releaseUrl), 302, headers = mapOf("Location" to "https://evil.example/x")
            )
        )
        assertTrue(
            runCatching {
                manager(evilRoutes, dir).download(releaseUrl, "1.0.0", repo, 2, "pkg2.cpm")
            }.isFailure
        )
        assertFalse(File(dir, "pkg2.cpm.part").exists())
    }

    @Test
    fun `oversized download aborts and cleans up`() = runBlocking {
        val dir = tempFolder.newFolder("dl")
        val body = ByteArray(100) { 2 }
        val mgr = manager(mapOf(releaseUrl to FakeConnection(URL(releaseUrl), 200, body)), dir)
        assertTrue(
            runCatching {
                mgr.download(releaseUrl, "1.0.0", repo, expectedSizeBytes = 10, fileName = "pkg.cpm")
            }.isFailure
        )
        assertEquals(emptyList<String>(), dir.listFiles()!!.map { it.name })
    }
}
