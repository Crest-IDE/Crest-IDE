package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.CrestAccentPrimary
import com.crestide.ui.theme.CrestAccentRed
import com.crestide.ui.theme.CrestBorder
import com.crestide.ui.theme.CrestSurface
import com.crestide.ui.theme.CrestTextActive
import com.crestide.ui.theme.CrestTextPrimary
import com.crestide.ui.theme.CrestTextSecondary

// =============================================================================
// ZED-INSPIRED MINIMALIST CONTEXT MENU TOKENS
// =============================================================================
private val MenuBackground = CrestSurface
private val MenuBorder = CrestBorder
private val MenuSeparator = CrestBorder.copy(alpha = 0.65f)
private val MenuHoverBg = Color.White.copy(alpha = 0.08f)
private val MenuDestructiveHoverBg = CrestAccentRed.copy(alpha = 0.14f)
private val MenuDisabledFg = CrestTextSecondary.copy(alpha = 0.5f)

/**
 * Zed-style minimalist Context Menu for Crest-IDE.
 * Features:
 * - Clean elevated surface with 1dp hairline border and 6dp radius
 * - Subtle translucent row highlight instead of heavy accent bars
 * - Compact row density (30dp) with muted 14dp stroke icons and monospace keybinds
 */
@Composable
fun ContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val menuShape = RoundedCornerShape(6.dp)

    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            surface = MenuBackground,
            surfaceVariant = MenuBackground,
            surfaceTint = Color.Transparent
        ),
        shapes = MaterialTheme.shapes.copy(
            extraSmall = menuShape
        )
    ) {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            offset = offset,
            modifier = modifier
                .widthIn(min = 172.dp, max = 264.dp)
                .heightIn(max = 320.dp)
                .background(MenuBackground, menuShape)
                .border(1.dp, MenuBorder, menuShape),
            content = content
        )
    }
}

/**
 * Individual Menu Item inside a Zed-style ContextMenu.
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
    enabled: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val itemShape = RoundedCornerShape(4.dp)
    val rowBg = when {
        !enabled || !isPressed -> Color.Transparent
        isDestructive -> MenuDestructiveHoverBg
        else -> MenuHoverBg
    }
    val textColor = when {
        !enabled -> MenuDisabledFg
        isDestructive -> CrestAccentRed
        isPressed -> CrestTextActive
        else -> CrestTextPrimary
    }
    val iconColor = when {
        !enabled -> MenuDisabledFg
        isDestructive -> CrestAccentRed
        isPressed -> CrestTextActive
        else -> CrestTextSecondary
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .height(30.dp)
            .clip(itemShape)
            .background(rowBg, itemShape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isChecked != null) {
            Box(
                modifier = Modifier.size(14.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isChecked) {
                    Icon(
                        imageVector = CrestIcons.Check,
                        contentDescription = null,
                        tint = CrestAccentPrimary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
        }

        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
        }

        Text(
            text = text,
            color = textColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        if (shortcut != null) {
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = shortcut,
                color = if (enabled) CrestTextSecondary.copy(alpha = 0.75f) else MenuDisabledFg,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }
    }
}

/**
 * Hairline 1dp divider for separating action groups in the menu.
 */
@Composable
fun ContextMenuSeparator(
    modifier: Modifier = Modifier
) {
    HorizontalDivider(
        color = MenuSeparator,
        thickness = 1.dp,
        modifier = modifier.padding(vertical = 3.dp)
    )
}
