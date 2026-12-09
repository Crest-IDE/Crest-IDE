package com.crestide.ui

import com.crestide.ui.components.ThemePreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePreviewTest {

    @Test
    fun `preview changes the rendered theme without committing`() {
        val state = ThemePreview(originalThemeId = "vs-dark")
            .preview("vs")

        assertEquals("vs", state.previewedThemeId)
        assertEquals(null, state.committedThemeId)
        assertTrue(state.isDirty)
        // Dismissing rolls back to the theme that was committed on open.
        assertEquals("vs-dark", state.settledThemeId())
    }

    @Test
    fun `commit keeps the previewed theme and wins over rollback`() {
        val state = ThemePreview(originalThemeId = "vs-dark")
            .preview("hc-black")
            .commit("hc-black")

        assertEquals("hc-black", state.settledThemeId())
        assertEquals("hc-black", state.previewedThemeId)
        assertEquals("hc-black", state.committedThemeId)
    }

    @Test
    fun `previewing the original theme clears the dirty flag`() {
        val state = ThemePreview(originalThemeId = "vs-dark")
            .preview("vs")
            .preview("vs-dark")

        assertFalse(state.isDirty)
        assertEquals("vs-dark", state.settledThemeId())
    }

    @Test
    fun `previewing the same theme twice is a no-op`() {
        val first = ThemePreview(originalThemeId = "vs-dark").preview("vs")
        assertEquals(first, first.preview("vs"))
    }

    @Test
    fun `commit without preview commits the theme`() {
        val state = ThemePreview(originalThemeId = "vs-dark").commit("vs")

        assertEquals("vs", state.settledThemeId())
        assertEquals("vs", state.previewedThemeId)
    }
}
