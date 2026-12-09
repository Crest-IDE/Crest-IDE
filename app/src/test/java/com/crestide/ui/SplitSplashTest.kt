package com.crestide.ui

import com.crestide.buildSplashPreviewLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitSplashTest {

    @Test
    fun `null or empty content produces no placeholder lines`() {
        assertTrue(buildSplashPreviewLines(null).isEmpty())
        assertTrue(buildSplashPreviewLines("").isEmpty())
    }

    @Test
    fun `preview keeps blank lines so the ghost matches the editor shape`() {
        val lines = buildSplashPreviewLines("fun main() {\n\n    println(1)\n}\n")

        assertEquals(listOf("fun main() {", "", "    println(1)", "}"), lines)
    }

    @Test
    fun `preview is capped to a screenful`() {
        val content = (1..500).joinToString("\n") { "line $it" }

        assertEquals(24, buildSplashPreviewLines(content).size)
        assertEquals(5, buildSplashPreviewLines(content, maxLines = 5).size)
    }

    @Test
    fun `very long lines are clipped`() {
        val line = buildSplashPreviewLines("x".repeat(400)).single()

        assertEquals(160, line.length)
    }

    @Test
    fun `a single empty line yields nothing to draw`() {
        assertTrue(buildSplashPreviewLines("\n").isEmpty())
    }
}
