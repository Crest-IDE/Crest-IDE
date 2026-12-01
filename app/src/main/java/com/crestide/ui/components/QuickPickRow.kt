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

internal object QuickPickTokens {
    val Bg = Color(0xFF252526)
    val Border = Color(0xFF3C3C3C)
    val InputBoxBg = Color(0xFF313131)
    val FocusBorder = Color(0xFF007ACC)
    val SelectionBg = Color(0xFF04395E)
    val CategoryHeader = Color(0xFF3794FF)
    val TextPrimary = Color(0xFFCCCCCC)
    val TextActive = Color(0xFFFFFFFF)
    val ShortcutColor = Color(0xFF858585)
    val HighlightColor = Color(0xFF3794FF)
    val DescriptionColor = Color(0xFF969696)
    val DirtyDotColor = Color(0xFFE2C08D)
}

@Composable
internal fun QuickPickHeaderRow(title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = QuickPickTokens.CategoryHeader,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.width(8.dp))
        HorizontalDivider(
            color = Color(0x33808080),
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(
                if (isSelected) QuickPickTokens.SelectionBg else Color.Transparent,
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
                    tint = if (isSelected) QuickPickTokens.TextActive else QuickPickTokens.ShortcutColor,
                    modifier = Modifier
                        .size(15.dp)
                        .padding(end = 6.dp)
                )
            }
            QuickPickIcon.GOTO_LINE -> {
                Text(
                    text = "#",
                    color = QuickPickTokens.HighlightColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
            QuickPickIcon.VIEW -> {
                Icon(
                    imageVector = CrestIcons.Split,
                    contentDescription = null,
                    tint = if (isSelected) QuickPickTokens.TextActive else QuickPickTokens.ShortcutColor,
                    modifier = Modifier
                        .size(15.dp)
                        .padding(end = 6.dp)
                )
            }
            QuickPickIcon.HELP -> {
                Icon(
                    imageVector = CrestIcons.CircleHelp,
                    contentDescription = null,
                    tint = if (isSelected) QuickPickTokens.TextActive else QuickPickTokens.ShortcutColor,
                    modifier = Modifier
                        .size(15.dp)
                        .padding(end = 6.dp)
                )
            }
        }

        val labelText = formatHighlightedText(
            text = entry.label,
            matchIndices = entry.labelMatchIndices,
            isSelected = isSelected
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
                color = if (isSelected) QuickPickTokens.TextActive.copy(alpha = 0.8f) else QuickPickTokens.DescriptionColor,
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
                color = QuickPickTokens.DirtyDotColor,
                fontSize = 11.sp,
                modifier = Modifier.padding(end = 6.dp)
            )
        }

        entry.shortcut?.let { shortcut ->
            Text(
                text = shortcut,
                color = if (isSelected) QuickPickTokens.TextActive else QuickPickTokens.ShortcutColor,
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
    isSelected: Boolean
): AnnotatedString {
    val baseColor = if (isSelected) QuickPickTokens.TextActive else QuickPickTokens.TextPrimary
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
                withStyle(SpanStyle(color = QuickPickTokens.HighlightColor, fontWeight = FontWeight.Bold)) {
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
