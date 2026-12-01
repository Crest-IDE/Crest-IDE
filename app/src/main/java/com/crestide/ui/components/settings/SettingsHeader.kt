package com.crestide.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.ContextMenuSeparator

/**
 * Top bar for the Settings screen with JSON mode shortcut and overflow actions.
 */
@Composable
internal fun SettingsTopBar(
    onClose: () -> Unit,
    onOpenJson: () -> Unit,
    onShowModifiedOnly: () -> Unit,
    onRequestResetAll: () -> Unit
) {
    var showTopMenu by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(SettingsTokens.HeaderBg)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.ArrowLeft,
                    contentDescription = "Back to Editor",
                    tint = SettingsTokens.Foreground,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            Text(
                text = "Settings",
                color = SettingsTokens.HeaderForeground,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )

            Spacer(modifier = Modifier.weight(1f))

            IconButton(
                onClick = onOpenJson,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.Code,
                    contentDescription = "Open Settings (JSON)",
                    tint = SettingsTokens.Foreground,
                    modifier = Modifier.size(18.dp)
                )
            }

            Box {
                IconButton(
                    onClick = { showTopMenu = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.KebabVertical,
                        contentDescription = "More Actions",
                        tint = SettingsTokens.Foreground,
                        modifier = Modifier.size(18.dp)
                    )
                }

                ContextMenu(
                    expanded = showTopMenu,
                    onDismissRequest = { showTopMenu = false }
                ) {
                    ContextMenuItem(
                        text = "Open Settings (JSON)",
                        icon = CrestIcons.Code,
                        onClick = {
                            showTopMenu = false
                            onOpenJson()
                        }
                    )
                    ContextMenuItem(
                        text = "Show Modified Only (@modified)",
                        icon = CrestIcons.Filter,
                        onClick = {
                            showTopMenu = false
                            onShowModifiedOnly()
                        }
                    )
                    ContextMenuSeparator()
                    ContextMenuItem(
                        text = "Reset All Settings",
                        icon = CrestIcons.RotateCcw,
                        isDestructive = true,
                        onClick = {
                            showTopMenu = false
                            onRequestResetAll()
                        }
                    )
                }
            }
        }
    }

    HorizontalDivider(color = SettingsTokens.RowDivider, thickness = 1.dp)
}

/**
 * Search bar with `@modified` filter menu and clear button.
 */
@Composable
internal fun SettingsSearchBar(
    searchQuery: String,
    onQueryChange: (String) -> Unit,
    onDismissKeyboard: () -> Unit
) {
    var isSearchFocused by remember { mutableStateOf(false) }
    var showSearchFilterMenu by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(SettingsTokens.InputBg, RoundedCornerShape(2.dp))
                .border(
                    width = 1.dp,
                    color = if (isSearchFocused) SettingsTokens.FocusBorder else SettingsTokens.InputBorder,
                    shape = RoundedCornerShape(2.dp)
                )
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = CrestIcons.Search,
                contentDescription = null,
                tint = if (isSearchFocused) SettingsTokens.Foreground else SettingsTokens.Description,
                modifier = Modifier.size(16.dp)
            )

            Spacer(modifier = Modifier.width(6.dp))

            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Search settings",
                        color = SettingsTokens.Description,
                        fontSize = 13.sp
                    )
                }

                BasicTextField(
                    value = searchQuery,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isSearchFocused = it.isFocused },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = SettingsTokens.HeaderForeground,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif
                    ),
                    cursorBrush = SolidColor(SettingsTokens.FocusBorder),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onDismissKeyboard() })
                )
            }

            if (searchQuery.isNotEmpty()) {
                IconButton(
                    onClick = {
                        onQueryChange("")
                        onDismissKeyboard()
                    },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Close,
                        contentDescription = "Clear search",
                        tint = SettingsTokens.Description,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            Box {
                IconButton(
                    onClick = { showSearchFilterMenu = true },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Filter,
                        contentDescription = "Filter Settings",
                        tint = if (searchQuery.contains("@modified")) SettingsTokens.FocusBorder else SettingsTokens.Description,
                        modifier = Modifier.size(15.dp)
                    )
                }

                ContextMenu(
                    expanded = showSearchFilterMenu,
                    onDismissRequest = { showSearchFilterMenu = false }
                ) {
                    ContextMenuItem(
                        text = "Filter: @modified",
                        isChecked = searchQuery.contains("@modified"),
                        onClick = {
                            showSearchFilterMenu = false
                            onQueryChange(if (searchQuery.contains("@modified")) "" else "@modified")
                            onDismissKeyboard()
                        }
                    )
                    ContextMenuItem(
                        text = "Clear Filters",
                        isChecked = false,
                        enabled = searchQuery.isNotEmpty(),
                        onClick = {
                            showSearchFilterMenu = false
                            onQueryChange("")
                            onDismissKeyboard()
                        }
                    )
                }
            }
        }
    }

    HorizontalDivider(color = SettingsTokens.RowDivider, thickness = 1.dp)
}
