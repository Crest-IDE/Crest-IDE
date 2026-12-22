package com.crestide.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitConfirmationTest {

    private var now = 1_000L
    private val confirmation = ExitConfirmation { now }

    @Test
    fun `the first back press warns instead of exiting`() {
        assertFalse(confirmation.onBackPress())
    }

    @Test
    fun `a second press within the window exits`() {
        assertFalse(confirmation.onBackPress())
        now += 1_000L
        assertTrue(confirmation.onBackPress())
    }

    @Test
    fun `a second press exactly at the deadline still exits`() {
        assertFalse(confirmation.onBackPress())
        now += ExitConfirmation.DEFAULT_TIMEOUT_MS
        assertTrue(confirmation.onBackPress())
    }

    @Test
    fun `a press after the window only warns again`() {
        assertFalse(confirmation.onBackPress())
        now += ExitConfirmation.DEFAULT_TIMEOUT_MS + 1
        assertFalse(confirmation.onBackPress())
        // The late press started a fresh window, so the next quick press exits.
        now += 500L
        assertTrue(confirmation.onBackPress())
    }

    @Test
    fun `exiting clears the state so the next press warns again`() {
        assertFalse(confirmation.onBackPress())
        now += 200L
        assertTrue(confirmation.onBackPress())
        assertFalse(confirmation.onBackPress())
    }

}
