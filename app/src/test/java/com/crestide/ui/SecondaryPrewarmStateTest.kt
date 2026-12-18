package com.crestide.ui

import com.crestide.SecondaryPrewarmState
import org.junit.Assert.assertEquals
import org.junit.Test

class SecondaryPrewarmStateTest {

    @Test
    fun `a fresh surface starts booting and waits for the readiness signal`() {
        assertEquals(
            SecondaryPrewarmState.BOOTING,
            SecondaryPrewarmState.afterSurfaceCreated(alreadyReady = false)
        )
    }

    @Test
    fun `a surface parked again after a split keeps its readiness`() {
        // promote -> collapse -> park: the runtime is still booted, so demoting it to
        // BOOTING would make the next Split boot the editor from scratch again.
        assertEquals(
            SecondaryPrewarmState.READY,
            SecondaryPrewarmState.afterSurfaceCreated(alreadyReady = true)
        )
    }

    @Test
    fun `the watchdog demotes only a surface that never became ready`() {
        assertEquals(
            SecondaryPrewarmState.FAILED,
            SecondaryPrewarmState.afterWatchdog(SecondaryPrewarmState.BOOTING)
        )
        assertEquals(
            SecondaryPrewarmState.READY,
            SecondaryPrewarmState.afterWatchdog(SecondaryPrewarmState.READY)
        )
        assertEquals(
            SecondaryPrewarmState.IDLE,
            SecondaryPrewarmState.afterWatchdog(SecondaryPrewarmState.IDLE)
        )
    }

    @Test
    fun `a failed warm-up stays failed so Split falls back to lazy creation`() {
        assertEquals(
            SecondaryPrewarmState.FAILED,
            SecondaryPrewarmState.afterWatchdog(SecondaryPrewarmState.FAILED)
        )
    }

    @Test
    fun `prewarming is enabled by default when the setting is unset`() {
        // Absent setting must preserve the historical always-warm behaviour.
        assertEquals(true, SecondaryPrewarmState.isPrewarmEnabled(null))
        assertEquals(true, SecondaryPrewarmState.isPrewarmEnabled(SecondaryPrewarmState.DEFAULT_ENABLED))
    }

    @Test
    fun `an explicit false disables prewarming and an explicit true keeps it`() {
        assertEquals(false, SecondaryPrewarmState.isPrewarmEnabled(false))
        assertEquals(true, SecondaryPrewarmState.isPrewarmEnabled(true))
    }

    @Test
    fun `a malformed setting value falls back to the default`() {
        // Settings can arrive from a hand-edited file; anything but a boolean must not
        // accidentally disable the warm surface (or crash the toggle).
        assertEquals(true, SecondaryPrewarmState.isPrewarmEnabled("false"))
        assertEquals(true, SecondaryPrewarmState.isPrewarmEnabled(0))
    }
}
