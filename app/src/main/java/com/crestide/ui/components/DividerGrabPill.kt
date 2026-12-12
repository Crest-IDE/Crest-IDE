package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Center grab pill drawn on a split divider (touch affordance).
 *
 * Visual only — callers keep owning all gesture handling on their surrounding
 * sash slot / splitter strip. Used by the editor sash (both orientations,
 * [vertical] = side-by-side panes) and the terminal panel splitter.
 */
@Composable
fun DividerGrabPill(
    color: Color,
    vertical: Boolean = false,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .then(
                if (vertical) Modifier.width(3.dp).height(36.dp)
                else Modifier.width(36.dp).height(3.dp)
            )
            .background(color, RoundedCornerShape(1.5.dp))
    )
}
