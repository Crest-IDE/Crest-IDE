package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.crestide.core.extensions.contributions.RegisteredTheme
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

private sealed interface ThemePickRow {
    data class Section(val title: String) : ThemePickRow
    data class Item(val theme: RegisteredTheme) : ThemePickRow
}

/**
 * VS Code-style top-anchored Color Theme QuickPick (`Preferences: Color Theme`).
 * Groups themes into dark, light, and high-contrast sections like VS Code's `InstalledThemesPicker`.
 */
@Composable
fun ColorThemePickerDialog(
    themes: List<RegisteredTheme>,
    activeThemeId: String,
    onSelectTheme: (RegisteredTheme) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalCrestColors.current
    var query by remember { mutableStateOf("") }

    val rows = remember(themes, query) {
        val q = query.trim()
        val filtered = if (q.isEmpty()) themes else themes.filter {
            it.label.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true)
        }
        val dark = filtered.filter { it.uiTheme.equals("dark", ignoreCase = true) || it.uiTheme.equals("vs-dark", ignoreCase = true) }
        val light = filtered.filter { it.uiTheme.equals("light", ignoreCase = true) || it.uiTheme.equals("vs", ignoreCase = true) }
        val hc = filtered.filter { it !in dark && it !in light }

        buildList {
            if (dark.isNotEmpty()) {
                add(ThemePickRow.Section("dark themes"))
                dark.forEach { add(ThemePickRow.Item(it)) }
            }
            if (light.isNotEmpty()) {
                add(ThemePickRow.Section("light themes"))
                light.forEach { add(ThemePickRow.Item(it)) }
            }
            if (hc.isNotEmpty()) {
                add(ThemePickRow.Section("high contrast themes"))
                hc.forEach { add(ThemePickRow.Item(it)) }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { dialogWindow?.setDimAmount(0f) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Transparent)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss() },
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth(0.92f)
                    .widthIn(max = 560.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { /* Consume click inside QuickPick */ }
                    .shadow(
                        elevation = 14.dp,
                        shape = RoundedCornerShape(6.dp),
                        spotColor = Color(0x80000000),
                        ambientColor = Color(0x80000000)
                    )
                    .background(colors.surface, RoundedCornerShape(6.dp))
                    .border(1.dp, colors.inputBorder, RoundedCornerShape(6.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.inputBg)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = CrestIcons.Search,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                text = "Select Color Theme...",
                                color = colors.textSecondary,
                                fontSize = 13.sp
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = colors.textActive, fontSize = 13.sp),
                            cursorBrush = SolidColor(colors.focusBorder),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colors.border)
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                ) {
                    items(rows) { row ->
                        when (row) {
                            is ThemePickRow.Section -> {
                                Text(
                                    text = row.title,
                                    color = colors.textMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                            is ThemePickRow.Item -> {
                                val theme = row.theme
                                val isActive = theme.id == activeThemeId
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (isActive) colors.selectionBg else colors.surface)
                                        .clickable {
                                            onSelectTheme(theme)
                                            onDismiss()
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = theme.label,
                                        color = if (isActive) colors.textActive else colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (theme.extensionId != null) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "extension",
                                            color = colors.textMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                    if (isActive) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(
                                            imageVector = CrestIcons.Check,
                                            contentDescription = "Active",
                                            tint = colors.accentBlue,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
