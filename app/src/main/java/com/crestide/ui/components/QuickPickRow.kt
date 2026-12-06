package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.commands.QuickPickEntry
import com.crestide.core.commands.QuickPickIcon
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

@Composable
internal fun QuickPickHeaderRow(title: String) {
    val colors = LocalCrestColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = colors.accentBlue,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.width(8.dp))
        HorizontalDivider(
            color = colors.sectionHeaderBg,
            modifier = Modifier.weight(1f),
            thickness = 1.dp
        )
    }
}

@Composable
internal fun QuickPickItemRow(
    entry: QuickPickEntry.Item,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalCrestColors.current
    val selectedText = if (colors.isDark) colors.textActive else Color.White

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(
                if (isSelected) colors.selectionBg else Color.Transparent,
                RoundedCornerShape(3.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (entry.icon) {
            QuickPickIcon.FILE -> {
                val iconData = getFileIcon(entry.label)
                Icon(
                    imageVector = iconData.first,
                    contentDescription = null,
                    tint = iconData.second,
                    modifier = Modifier
                        .size(16.dp)
                        .padding(end = 6.dp)
                )
            }
            QuickPickIcon.COMMAND -> {
                Icon(
                    imageVector = CrestIcons.Code,
                    contentDescription = null,
                    tint = if (isSelected) selectedText else colors.textSecondary,
                    modifier = Modifier
                        .size(15.dp)
                        .padding(end = 6.dp)
                )
            }
            QuickPickIcon.GOTO_LINE -> {
                Text(
                    text = "#",
                    color = colors.accentBlue,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
            QuickPickIcon.VIEW -> {
                Icon(
                    imageVector = CrestIcons.Split,
                    contentDescription = null,
                    tint = if (isSelected) selectedText else colors.textSecondary,
                    modifier = Modifier
                        .size(15.dp)
                        .padding(end = 6.dp)
                )
            }
            QuickPickIcon.HELP -> {
                Icon(
                    imageVector = CrestIcons.CircleHelp,
                    contentDescription = null,
                    tint = if (isSelected) selectedText else colors.textSecondary,
                    modifier = Modifier
                        .size(15.dp)
                        .padding(end = 6.dp)
                )
            }
        }

        val labelText = formatHighlightedText(
            text = entry.label,
            matchIndices = entry.labelMatchIndices,
            isSelected = isSelected,
            baseColor = if (isSelected) selectedText else colors.textPrimary,
            highlightColor = colors.accentBlue
        )

        Text(
            text = labelText,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        entry.description?.let { desc ->
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = desc,
                color = if (isSelected) selectedText.copy(alpha = 0.8f) else colors.textMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        if (entry.isModified) {
            Text(
                text = "●",
                color = colors.accentOrange,
                fontSize = 11.sp,
                modifier = Modifier.padding(end = 6.dp)
            )
        }

        entry.shortcut?.let { shortcut ->
            Text(
                text = shortcut,
                color = if (isSelected) selectedText else colors.textSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

private fun formatHighlightedText(
    text: String,
    matchIndices: List<Int>,
    isSelected: Boolean,
    baseColor: Color,
    highlightColor: Color
): AnnotatedString {
    val baseWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal
    if (matchIndices.isEmpty()) {
        return buildAnnotatedString {
            withStyle(SpanStyle(color = baseColor, fontWeight = baseWeight)) { append(text) }
        }
    }

    val matchSet = matchIndices.toSet()
    return buildAnnotatedString {
        for (i in text.indices) {
            if (matchSet.contains(i)) {
                withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.Bold)) {
                    append(text[i])
                }
            } else {
                withStyle(SpanStyle(color = baseColor, fontWeight = baseWeight)) {
                    append(text[i])
                }
            }
        }
    }
}
