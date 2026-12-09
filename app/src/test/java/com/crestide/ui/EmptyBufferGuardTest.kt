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
}
