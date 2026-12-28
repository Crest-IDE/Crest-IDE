package com.crestide.ui.components.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

/**
 * Shared icon container size for every extension card (installed and
 * marketplace alike), so container and artwork can never drift apart.
 */
internal val ExtensionIconSize = 52.dp

/** Small pill badge used for Installed/category/tag labels and capability chips. */
@Composable
internal fun ExtensionBadge(
    label: String,
    modifier: Modifier = Modifier,
    dangerous: Boolean = false
) {
    val colors = LocalCrestColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(3.dp))
            .background(
                if (dangerous) colors.accentRed.copy(alpha = 0.12f)
                else colors.inputBg.copy(alpha = 0.75f)
            )
            .border(
                1.dp,
                if (dangerous) colors.accentRed.copy(alpha = 0.55f)
                else colors.border.copy(alpha = 0.6f),
                RoundedCornerShape(3.dp)
            )
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (dangerous) {
                Icon(
                    imageVector = CrestIcons.Warning,
                    contentDescription = "Powerful capability",
                    tint = colors.accentRed,
                    modifier = Modifier.size(10.dp)
                )
            }
            Text(
                text = label,
                color = if (dangerous) colors.accentRed else colors.textSecondary,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/** Fixed-size icon chrome shared by bitmap artwork, fallback glyphs and initials. */
@Composable
internal fun ExtensionIconBox(
    modifier: Modifier = Modifier,
    size: Dp = ExtensionIconSize,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = LocalCrestColors.current
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.inputBg)
            .border(1.dp, colors.border.copy(alpha = 0.7f), RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
        content = content
    )
}

/** Initial-letter avatar for listings without artwork (registry v1 has no remote icons). */
@Composable
internal fun ExtensionInitialIcon(
    name: String,
    size: Dp = ExtensionIconSize,
    fontSize: androidx.compose.ui.unit.TextUnit = 28.sp
) {
    val colors = LocalCrestColors.current
    ExtensionIconBox(size = size) {
        Text(
            text = name.trim().firstOrNull()?.uppercase() ?: "?",
            color = colors.accentPrimary,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold
        )
    }
}

internal enum class ExtensionActionTone { PRIMARY, NEUTRAL, DESTRUCTIVE }

/** Compact 24dp outlined action button shared by all extension card actions. */
@Composable
internal fun ExtensionActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: ExtensionActionTone = ExtensionActionTone.PRIMARY
) {
    val colors = LocalCrestColors.current
    val borderColor = when {
        tone == ExtensionActionTone.DESTRUCTIVE -> colors.accentRed
        enabled && tone == ExtensionActionTone.PRIMARY -> colors.accentPrimary
        else -> colors.border
    }
    val contentColor = when {
        tone == ExtensionActionTone.DESTRUCTIVE -> colors.accentRed
        enabled && tone == ExtensionActionTone.PRIMARY -> colors.accentPrimary
        enabled -> colors.textPrimary
        else -> colors.textMuted
    }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(24.dp),
        shape = RoundedCornerShape(4.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            contentColor = contentColor
        ),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Extension description shared by installed and marketplace cards.
 * Installed cards pass [maxLines] = 1 for density; marketplace cards keep the
 * default of 2 lines for readability.
 */
@Composable
internal fun ExtensionDescription(
    description: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 2
) {
    val colors = LocalCrestColors.current
    Text(
        text = description.ifBlank { "No description provided." },
        color = colors.textPrimary.copy(alpha = 0.85f),
        fontSize = 12.sp,
        lineHeight = 16.sp,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

/** Publisher • id metadata row shared by both cards (trailing badges stay at call sites). */
@Composable
internal fun ExtensionPublisherRow(
    publisher: String,
    id: String,
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = publisher,
            color = colors.textSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "•",
            color = colors.textMuted,
            fontSize = 10.sp
        )
        Text(
            text = id,
            color = colors.textMuted,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}
