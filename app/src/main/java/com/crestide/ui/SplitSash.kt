package com.crestide.ui

/**
 * Pure geometry for the split editor's sash (the draggable seam).
 *
 * Kept free of Compose/Android types so the resize behaviour can be unit-tested:
 * the reported "dragging the divider does not resize" bug was partly a *hit-area*
 * problem (modifier order, see MainActivity) and partly unclamped math here.
 */
object SplitSash {

    /** Smallest fraction of the axis a pane may keep, so a pane is never crushed. */
    const val MIN_FRACTION_FLOOR = 0.12f

    /**
     * Upper bound for [MIN_FRACTION_FLOOR]. On a phone a 25% pane is a couple of
     * lines of code, so the floor is allowed to grow — but never past 40%, or the
     * two panes could not meet in the middle any more.
     */
    const val MIN_FRACTION_CAP = 0.4f

    /**
     * Thickness of the sash's layout slot, in dp.
     *
     * The sash must own real layout space: an invisible strip *overlaid* on the
     * panes never receives touches, because the editor WebViews are real Android
     * views and swallow the events before Compose's pointer input sees them.
     */
    const val SASH_SIZE_DP = 12f

    /** Fraction the sash resets to on double-tap. */
    const val RESET_FRACTION = 0.5f

    /**
     * Height of the unfocused pane while it is collapsed to its tab bar and the
     * keyboard is open, in dp. Must match the fixed height inside CrestTabBar.
     */
    const val UNFOCUSED_TAB_BAR_ONLY_DP = 36f

    /** How a stacked (portrait) split divides its height between the panes. */
    enum class StackedAllocation {
        /** Both panes share the height by the sash's split fraction. */
        BY_SPLIT_FRACTION,

        /**
         * The focused lower pane takes all remaining height; the upper pane keeps
         * only its tab bar. Applies only while the keyboard is settled open.
         */
        FOCUSED_LOWER_EXPANDED,
    }

    /**
     * Pane allocation for a stacked split. Expansion is deliberately narrow —
     * stacked layout, lower pane focused, keyboard settled open — every other
     * case keeps the sash fraction, including the primary-pane-focused overlay
     * behind the keyboard and both side-by-side panes. The split fraction is
     * not an input: allocation never reads or writes it, so the ratio the sash
     * saved is restored untouched when the keyboard closes.
     */
    fun stackedAllocation(
        isSideBySide: Boolean,
        lowerPaneFocused: Boolean,
        keyboardSettledOpen: Boolean,
    ): StackedAllocation =
        if (!isSideBySide && lowerPaneFocused && keyboardSettledOpen) {
            StackedAllocation.FOCUSED_LOWER_EXPANDED
        } else {
            StackedAllocation.BY_SPLIT_FRACTION
        }

    /**
     * Inclusive fraction range the seam may be dragged into.
     *
     * [minPanePx] is the smallest pane size in pixels and [totalAxisPx] the full
     * length of the split axis (width when side by side, height when stacked).
     * Returns `null` while the area has not been measured yet: the seam must not
     * accept a drag before the axis is known, otherwise the first drag is scaled
     * by an axis of 1 px and the panes jump to a clamp extreme.
     */
    fun fractionBounds(totalAxisPx: Float, minPanePx: Float): ClosedFloatingPointRange<Float>? {
        if (totalAxisPx <= 0f) return null
        val min = (minPanePx / totalAxisPx).coerceIn(MIN_FRACTION_FLOOR, MIN_FRACTION_CAP)
        val max = (1f - min).coerceAtLeast(min)
        return min..max
    }

    /** New split fraction after dragging [dragPx] pixels along the axis. */
    fun applyDrag(
        currentFraction: Float,
        dragPx: Float,
        totalAxisPx: Float,
        bounds: ClosedFloatingPointRange<Float>
    ): Float {
        if (totalAxisPx <= 0f) return currentFraction.coerceIn(bounds)
        return (currentFraction + dragPx / totalAxisPx).coerceIn(bounds)
    }
}
