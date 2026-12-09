package com.crestide.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the split sash.
 *
 * The reported bug was "dragging the divider does not resize". Two causes are
 * covered here: the fraction range must not be computed from an unmeasured axis,
 * and dragging must move the fraction by the pixel delta of the axis only.
 */
class SplitSashTest {

    @Test
    fun `an unmeasured split area yields no draggable range`() {
        // IntSize.Zero (first composition) used to produce bounds from a 1 px axis,
        // so the very first drag was scaled by 1 and slammed into a clamp extreme.
        assertNull(SplitSash.fractionBounds(totalAxisPx = 0f, minPanePx = 300f))
        assertNull(SplitSash.fractionBounds(totalAxisPx = -5f, minPanePx = 300f))
    }

    @Test
    fun `bounds keep a minimum pane size on both sides`() {
        val bounds = SplitSash.fractionBounds(totalAxisPx = 1000f, minPanePx = 250f)
        assertNotNull(bounds)
        // 250 px of 1000 px -> 25% floor, and 75% ceiling for the other pane.
        assertEquals(0.25f, bounds!!.start, 0.0001f)
        assertEquals(0.75f, bounds.endInclusive, 0.0001f)
    }

    @Test
    fun `bounds never become inverted on a small screen`() {
        // A tiny axis used to make `1f - minFraction` land below `minFraction`,
        // which made `coerceIn` throw and the drag die on the first frame.
        val bounds = SplitSash.fractionBounds(totalAxisPx = 320f, minPanePx = 400f)!!
        assertTrue(bounds.start <= bounds.endInclusive)
        assertEquals(SplitSash.MIN_FRACTION_CAP, bounds.start, 0.0001f)
        assertEquals(1f - SplitSash.MIN_FRACTION_CAP, bounds.endInclusive, 0.0001f)
    }

    @Test
    fun `dragging follows the finger proportionally to the axis`() {
        val bounds = SplitSash.fractionBounds(totalAxisPx = 1000f, minPanePx = 100f)!!
        // 100 px to the right on a 1000 px axis moves the seam by 10%.
        assertEquals(
            0.6f,
            SplitSash.applyDrag(0.5f, dragPx = 100f, totalAxisPx = 1000f, bounds = bounds),
            0.0001f
        )
        // And back again.
        assertEquals(
            0.4f,
            SplitSash.applyDrag(0.5f, dragPx = -100f, totalAxisPx = 1000f, bounds = bounds),
            0.0001f
        )
    }

    @Test
    fun `dragging stops at the min pane size instead of collapsing a pane`() {
        val bounds = SplitSash.fractionBounds(totalAxisPx = 1000f, minPanePx = 250f)!!
        assertEquals(0.25f, SplitSash.applyDrag(0.5f, -900f, 1000f, bounds), 0.0001f)
        assertEquals(0.75f, SplitSash.applyDrag(0.5f, 900f, 1000f, bounds), 0.0001f)
    }

    @Test
    fun `an unmeasured axis leaves the fraction untouched`() {
        val bounds = SplitSash.fractionBounds(totalAxisPx = 1000f, minPanePx = 100f)!!
        assertEquals(0.5f, SplitSash.applyDrag(0.5f, 120f, totalAxisPx = 0f, bounds = bounds), 0.0001f)
    }

    @Test
    fun `the reset fraction is a real 50 50 split`() {
        assertEquals(SplitSash.RESET_FRACTION, 0.5f, 0f)
    }
}
