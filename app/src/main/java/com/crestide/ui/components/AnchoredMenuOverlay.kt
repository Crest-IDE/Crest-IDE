package com.crestide.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.crestide.ui.theme.LocalCrestColors
import kotlin.math.roundToInt

/**
 * Same-window context menu anchored to [anchorBounds].
 *
 * This is the window-free counterpart of [ContextMenu]. It exists for menus whose
 * dismissal must not move window focus: a focusable `Popup` takes window focus and
 * hands it back on dismissal, which makes Android re-serve input to the focused
 * editor WebView (the "keyboard flashes open then closed" regression).
 *
 * Everything here stays inside the current activity window:
 * - a transparent, full-window scrim consumes every outside tap, so nothing
 *   underneath (editor WebView, drawer rows, drawer scrim) sees it;
 * - the menu is placed at the trigger bounds with the same position calculation
 *   used by [ContextMenu];
 * - Back is handled locally; the caller also decides how to handle hardware keys.
 *
 * No new window is created and no window focus changes.
 */
@Composable
fun AnchoredMenuOverlay(
    anchorBounds: Rect,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset.Zero,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalCrestColors.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val menuShape = RoundedCornerShape(6.dp)

    // The shared position provider works in integer window coordinates.
    val anchor = remember(anchorBounds) {
        IntRect(
            left = anchorBounds.left.roundToInt(),
            top = anchorBounds.top.roundToInt(),
            right = anchorBounds.right.roundToInt(),
            bottom = anchorBounds.bottom.roundToInt()
        )
    }
    val positionProvider = remember(offset, density) {
        ContextMenuPositionProvider(offset = offset, density = density)
    }

    BackHandler(onBack = onDismissRequest)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .zIndex(50f)
            // Full-window dismiss scrim. Being the parent of the menu, it receives
            // every touch that the menu itself does not consume. The menu consumes
            // its own taps, so an outside tap closes only the menu and never reaches
            // the editor, drawer rows or the drawer scrim underneath.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismissRequest() }
    ) {
        val rootWidth = constraints.maxWidth
        val rootHeight = constraints.maxHeight
        val initialRootSize = remember { IntSize(rootWidth, rootHeight) }

        // The anchor is captured in window coordinates when the menu opens. If the
        // window geometry changes while it is open, those coordinates no longer
        // describe the trigger, so close instead of placing from stale bounds.
        LaunchedEffect(rootWidth, rootHeight) {
            if (rootWidth != initialRootSize.width || rootHeight != initialRootSize.height) {
                onDismissRequest()
            }
        }

        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                Column(
                    modifier = Modifier
                        .widthIn(min = 216.dp, max = 296.dp)
                        .width(IntrinsicSize.Max)
                        .heightIn(max = 380.dp)
                        .shadow(elevation = 8.dp, shape = menuShape, clip = false)
                        .clip(menuShape)
                        .background(colors.surface, menuShape)
                        .border(1.dp, colors.buttonSecondaryBorder, menuShape)
                        // Consume taps on the menu's own surface (including its
                        // vertical padding) so they never fall through to the scrim.
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { }
                        .padding(vertical = 6.dp)
                        .verticalScroll(rememberScrollState()),
                    content = content
                )
            }
        ) { measurables, constraints ->
            val placeable = measurables.first().measure(
                constraints.copy(minWidth = 0, minHeight = 0)
            )
            val windowSize = IntSize(constraints.maxWidth, constraints.maxHeight)
            // Same placement math as the Popup-based ContextMenu:
            // below/right of the trigger first, then flip and clamp to screen bounds.
            val position = positionProvider.calculatePosition(
                anchorBounds = anchor,
                windowSize = windowSize,
                layoutDirection = layoutDirection,
                popupContentSize = IntSize(placeable.width, placeable.height)
            )
            layout(windowSize.width, windowSize.height) {
                placeable.place(position)
            }
        }
    }
}
