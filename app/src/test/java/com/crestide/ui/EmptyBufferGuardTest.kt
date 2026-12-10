package com.crestide.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmptyBufferGuardTest {

    @Test
    fun `an empty buffer for a file with content is not an edit`() {
        assertTrue(
            EmptyBufferGuard.isStaleEmpty(
                content = "",
                tabModified = false,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
    }

    @Test
    fun `an empty buffer for a file with content on disk is not an edit`() {
        assertTrue(
            EmptyBufferGuard.isStaleEmpty(
                content = "",
                tabModified = false,
                canonicalContent = null,
                onDiskLength = 12L
            )
        )
    }

    @Test
    fun `a user who emptied a modified file may really save empty`() {
        assertFalse(
            EmptyBufferGuard.isStaleEmpty(
                content = "",
                tabModified = true,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
    }

    @Test
    fun `an actually empty file is a valid empty buffer`() {
        assertFalse(
            EmptyBufferGuard.isStaleEmpty(
                content = "",
                tabModified = false,
                canonicalContent = "",
                onDiskLength = 0L
            )
        )
        assertFalse(
            EmptyBufferGuard.isStaleEmpty(
                content = "",
                tabModified = false,
                canonicalContent = null,
                onDiskLength = null
            )
        )
    }

    @Test
    fun `real content is never stale`() {
        assertFalse(
            EmptyBufferGuard.isStaleEmpty(
                content = "x",
                tabModified = false,
                canonicalContent = "y",
                onDiskLength = 1L
            )
        )
    }

    // --- isUntrustedReport: origin/readiness gate ---------------------------------
    // A surface may only report edits for a path it is ready and currently
    // displaying. This is what separates a real edit (including emptying a
    // file) from a booting surface's initial empty buffer and from the empty
    // buffer left behind by a tab-icon close.

    @Test
    fun `an unready surface report is never an edit`() {
        assertTrue(
            EmptyBufferGuard.isUntrustedReport(
                content = "",
                surfaceReady = false,
                surfaceShowsPath = false,
                tabModified = false,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
        // Even non-empty content from a surface that never became ready is
        // not attributable to this path.
        assertTrue(
            EmptyBufferGuard.isUntrustedReport(
                content = "partial",
                surfaceReady = false,
                surfaceShowsPath = true,
                tabModified = false,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
    }

    @Test
    fun `a just-closed surface report is rejected even if the tab looks modified`() {
        // After closeFile the JS buffer is empty; that emptying can flip the
        // modified flag, which the stale-empty rule alone would trust as a
        // user deleting everything. The showing gate must win.
        assertTrue(
            EmptyBufferGuard.isUntrustedReport(
                content = "",
                surfaceReady = true,
                surfaceShowsPath = false,
                tabModified = true,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
    }

    @Test
    fun `content from a surface showing another file is rejected for this path`() {
        assertTrue(
            EmptyBufferGuard.isUntrustedReport(
                content = "other file content",
                surfaceReady = true,
                surfaceShowsPath = false,
                tabModified = false,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
    }

    @Test
    fun `a ready showing surface may legitimately report empty`() {
        // User deleted everything in a modified tab.
        assertFalse(
            EmptyBufferGuard.isUntrustedReport(
                content = "",
                surfaceReady = true,
                surfaceShowsPath = true,
                tabModified = true,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
        // A genuinely empty file, unmodified.
        assertFalse(
            EmptyBufferGuard.isUntrustedReport(
                content = "",
                surfaceReady = true,
                surfaceShowsPath = true,
                tabModified = false,
                canonicalContent = "",
                onDiskLength = 0L
            )
        )
    }

    @Test
    fun `a ready showing surface reporting real edits is trusted`() {
        assertFalse(
            EmptyBufferGuard.isUntrustedReport(
                content = "edited",
                surfaceReady = true,
                surfaceShowsPath = true,
                tabModified = true,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
    }

    @Test
    fun `a ready showing surface answering empty for a file with content is still stale`() {
        assertTrue(
            EmptyBufferGuard.isUntrustedReport(
                content = "",
                surfaceReady = true,
                surfaceShowsPath = true,
                tabModified = false,
                canonicalContent = "fun main() {}",
                onDiskLength = 12L
            )
        )
    }
}
