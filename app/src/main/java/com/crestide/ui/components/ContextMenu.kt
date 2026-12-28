package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

/**
 * Highlights an icon tightly (Zed style: icon + compact padding) while its associated menu is open.
 */
@Composable
fun Modifier.menuTriggerHighlight(
    isOpen: Boolean,
    cornerRadius: Dp = 4.dp,
    padding: Dp = 3.dp
): Modifier {
    val colors = LocalCrestColors.current
    val shape = RoundedCornerShape(cornerRadius)
    return if (isOpen) {
        this
            .clip(shape)
            .background(colors.textPrimary.copy(alpha = 0.14f), shape)
            .padding(padding)
    } else {
        this.padding(padding)
    }
}

/**
 * Zed-style minimalist Context Menu for Crest-IDE.
 * Features:
 * - Clean elevated surface with 1dp hairline border and 6dp radius
 * - Subtle translucent row highlight instead of heavy accent bars
 * - Balanced mobile row density (38dp) with muted 16dp stroke icons and monospace keybinds
 */
@Composable
fun ContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    fixedWidth: Dp? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!expanded) return

    val colors = LocalCrestColors.current
    val density = LocalDensity.current
    val positionProvider = remember(offset, density) {
        ContextMenuPositionProvider(offset = offset, density = density)
    }
    val menuShape = RoundedCornerShape(6.dp)
    val widthModifier = if (fixedWidth != null) {
        Modifier.width(fixedWidth)
    } else {
        Modifier
            .widthIn(min = 216.dp, max = 296.dp)
            .width(IntrinsicSize.Max)
    }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true)
    ) {
        Column(
            modifier = modifier
                .then(widthModifier)
                .heightIn(max = 380.dp)
                .shadow(elevation = 8.dp, shape = menuShape, clip = false)
                .clip(menuShape)
                .background(colors.surface, menuShape)
                .border(1.dp, colors.buttonSecondaryBorder, menuShape)
                .padding(vertical = 6.dp)
                .verticalScroll(rememberScrollState()),
            content = content
        )
    }
}

internal class ContextMenuPositionProvider(
    private val offset: DpOffset,
    private val density: Density
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val marginPx = with(density) { 8.dp.roundToPx() }
        val offsetX = with(density) { offset.x.roundToPx() } *
            if (layoutDirection == LayoutDirection.Ltr) 1 else -1
        val offsetY = with(density) { offset.y.roundToPx() }

        val toRight = anchorBounds.left + offsetX
        val toLeft = anchorBounds.right - popupContentSize.width + offsetX
        val toDisplayRight = windowSize.width - popupContentSize.width - marginPx
        val toDisplayLeft = marginPx
        val xCandidates = if (layoutDirection == LayoutDirection.Ltr) {
            listOf(toRight, toLeft, toDisplayRight, toDisplayLeft)
        } else {
            listOf(toLeft, toRight, toDisplayLeft, toDisplayRight)
        }
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = xCandidates.firstOrNull { candidate ->
            candidate >= marginPx && candidate + popupContentSize.width <= windowSize.width - marginPx
        } ?: toRight.coerceIn(marginPx, maxX)

        val toBottom = maxOf(anchorBounds.bottom + offsetY, marginPx)
        val toTop = anchorBounds.top - popupContentSize.height + offsetY
        val toCenter = anchorBounds.top - popupContentSize.height / 2 + offsetY
        val toDisplayBottom = windowSize.height - popupContentSize.height - marginPx
        val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        val y = listOf(toBottom, toTop, toCenter, toDisplayBottom).firstOrNull { candidate ->
            candidate >= marginPx && candidate + popupContentSize.height <= windowSize.height - marginPx
        } ?: toBottom.coerceIn(marginPx, maxY)

        return IntOffset(x, y)
    }
}

/**
 * Check tick for a checked menu item. Always occupies the same 16dp slot so
 * ticks stay aligned whether or not the current row is the checked one.
 */
@Composable
private fun ContextMenuCheckIndicator(isChecked: Boolean) {
    val colors = LocalCrestColors.current
    Box(
        modifier = Modifier.size(16.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isChecked) {
            Icon(
                imageVector = CrestIcons.Check,
                contentDescription = null,
                tint = colors.accentPrimary,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

/**
 * Individual Menu Item inside a Zed-style ContextMenu.
 *
 * By default the check tick (when [isChecked] is non-null) sits on the leading
 * (left) side. Set [showCheckOnRight] to move it to the trailing (right) side
 * instead — used by the settings enum dropdown so option labels start flush-left.
 */
@Composable
fun ContextMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shortcut: String? = null,
    icon: ImageVector? = null,
    isDestructive: Boolean = false,
    isChecked: Boolean? = null,
    enabled: Boolean = true,
    showCheckOnRight: Boolean = false,
    trailingIcon: ImageVector? = null,
    isHighlighted: Boolean = false,
    rowHeight: Dp = 38.dp,
    horizontalPadding: Dp = 10.dp,
    iconSpacing: Dp = 10.dp,
    trailingSpacing: Dp = 14.dp,
    lineHeight: TextUnit = TextUnit.Unspecified
) {
    val colors = LocalCrestColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val itemShape = RoundedCornerShape(4.dp)
    val disabledFg = colors.textSecondary.copy(alpha = 0.5f)
    val rowBg = when {
        !enabled -> Color.Transparent
        isHighlighted -> colors.textActive.copy(alpha = 0.14f)
        !isPressed -> Color.Transparent
        isDestructive -> colors.accentRed.copy(alpha = 0.14f)
        else -> colors.textActive.copy(alpha = 0.08f)
    }
    val textColor = when {
        !enabled -> disabledFg
        isDestructive -> colors.accentRed
        isHighlighted -> colors.textActive
        isPressed -> colors.textActive
        else -> colors.textPrimary
    }
    val iconColor = when {
        !enabled -> disabledFg
        isDestructive -> colors.accentRed
        isHighlighted -> colors.textActive
        isPressed -> colors.textActive
        else -> colors.textSecondary
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 5.dp)
            .heightIn(min = rowHeight)
            .clip(itemShape)
            .background(rowBg, itemShape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isChecked != null && !showCheckOnRight) {
            ContextMenuCheckIndicator(isChecked)
            Spacer(modifier = Modifier.width(iconSpacing))
        }

        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(iconSpacing))
        }

        Text(
            text = text,
            color = textColor,
            fontSize = 13.5.sp,
            lineHeight = lineHeight,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        if (shortcut != null) {
            Spacer(modifier = Modifier.width(trailingSpacing))
            Text(
                text = shortcut,
                color = if (enabled) colors.textSecondary.copy(alpha = 0.75f) else disabledFg,
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }

        if (isChecked != null && showCheckOnRight) {
            Spacer(modifier = Modifier.width(trailingSpacing))
            ContextMenuCheckIndicator(isChecked)
        }

        if (trailingIcon != null) {
            Spacer(modifier = Modifier.width(trailingSpacing))
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = when {
                    !enabled -> disabledFg
                    isHighlighted -> colors.textActive
                    else -> colors.textSecondary
                },
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * Hairline 1dp divider for separating action groups in the menu.
 */
@Composable
fun ContextMenuSeparator(
    modifier: Modifier = Modifier,
    verticalPadding: Dp = 4.dp
) {
    val colors = LocalCrestColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = verticalPadding)
            .height(1.dp)
            .background(colors.border.copy(alpha = 0.75f))
    )
}
