package com.crestide.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupPositionProvider
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors
import kotlin.math.roundToInt

/** Two minimum-width menus (216dp each, see [ContextMenu]) plus margins cannot sit side by side. */
private val SideBySideMinWidthDp = 440.dp
private val SubmenuFadeMillis = 120

/**
 * A ⋮-triggered cascading menu: a main category menu plus an independent submenu layer.
 *
 * The main menu stays open while a submenu is shown. On wide windows the submenu opens
 * beside the selected category (flipping to the other side when it does not fit);
 * when the window is too narrow for both, it opens over the main menu instead.
 *
 * UI-only: submenu entries come from [CascadingMenuData] as disabled placeholders and
 * dispatch nothing. The caller supplies only the trigger UI via [trigger].
 */
@Composable
fun CascadingMenu(
    modifier: Modifier = Modifier,
    trigger: @Composable (isOpen: Boolean, onToggle: () -> Unit) -> Unit
) {
    var showMain by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf<CascadingMenuCategory?>(null) }
    var selectedRowBounds by remember { mutableStateOf<Rect?>(null) }
    val rowBoundsByCategory = remember { mutableStateMapOf<CascadingMenuCategory, Rect>() }

    fun closeSubmenu() {
        selectedCategory = null
        selectedRowBounds = null
    }

    fun closeAll() {
        showMain = false
        closeSubmenu()
    }

    BackHandler(enabled = showMain && selectedCategory != null) {
        closeSubmenu()
    }

    val colors = LocalCrestColors.current
    val density = LocalDensity.current
    val useOverlap = LocalConfiguration.current.screenWidthDp.dp < SideBySideMinWidthDp

    Box(modifier = modifier) {
        trigger(showMain) {
            if (showMain) closeAll() else showMain = true
        }

        ContextMenu(
            expanded = showMain,
            onDismissRequest = { closeAll() }
        ) {
            CascadingMenuCategory.entries.forEach { category ->
                ContextMenuItem(
                    text = category.label,
                    icon = category.icon,
                    trailingIcon = CrestIcons.ChevronRight,
                    isHighlighted = selectedCategory == category,
                    modifier = Modifier.onGloballyPositioned { coordinates ->
                        rowBoundsByCategory[category] = coordinates.boundsInWindow()
                    },
                    onClick = {
                        selectedCategory = category
                        selectedRowBounds = rowBoundsByCategory[category]
                    }
                )
            }
        }

        selectedCategory?.let { category ->
            val besideProvider = remember(selectedRowBounds) {
                selectedRowBounds?.let { CascadingSubmenuPositionProvider(it, density) }
            }
            ContextMenu(
                expanded = showMain,
                onDismissRequest = { closeSubmenu() },
                positionProviderOverride = if (useOverlap) null else besideProvider
            ) {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn(animationSpec = tween(SubmenuFadeMillis))
                ) {
                    Column {
                        SubmenuHeader(
                            title = category.label,
                            onBack = { closeSubmenu() }
                        )
                        ContextMenuSeparator()
                        CascadingMenuData.entriesFor(category).forEach { entry ->
                            when (entry) {
                                is CascadingMenuEntry.Item -> ContextMenuItem(
                                    text = entry.label,
                                    icon = entry.icon,
                                    shortcut = entry.shortcut,
                                    enabled = entry.enabled,
                                    onClick = {}
                                )

                                CascadingMenuEntry.Separator -> ContextMenuSeparator()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubmenuHeader(
    title: String,
    onBack: () -> Unit
) {
    val colors = LocalCrestColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 5.dp)
            .height(38.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable { onBack() }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = CrestIcons.ArrowLeft,
            contentDescription = "Back",
            tint = colors.textSecondary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * Places the submenu beside [rowBounds]: preferred side first (right in LTR, left in RTL),
 * then the opposite side, then clamped inside the window with an 8dp margin.
 * Mirrors Zed's anchored submenu (top-aligned, 2dp overlap, snapped to window).
 */
private class CascadingSubmenuPositionProvider(
    private val rowBounds: Rect,
    private val density: Density
) : PopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val marginPx = with(density) { 8.dp.roundToPx() }
        val overlapPx = with(density) { 2.dp.roundToPx() }
        val rowLeft = rowBounds.left.roundToInt()
        val rowRight = rowBounds.right.roundToInt()
        val rowTop = rowBounds.top.roundToInt()

        val preferredX = if (layoutDirection == LayoutDirection.Ltr) {
            rowRight - overlapPx
        } else {
            rowLeft - popupContentSize.width + overlapPx
        }
        val flippedX = if (layoutDirection == LayoutDirection.Ltr) {
            rowLeft - popupContentSize.width + overlapPx
        } else {
            rowRight - overlapPx
        }
        fun fits(candidate: Int) =
            candidate >= marginPx &&
                candidate + popupContentSize.width <= windowSize.width - marginPx

        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = when {
            fits(preferredX) -> preferredX
            fits(flippedX) -> flippedX
            else -> preferredX.coerceIn(marginPx, maxX)
        }
        val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        val y = rowTop.coerceIn(marginPx, maxY)
        return IntOffset(x, y)
    }
}
