package com.crestide.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.ContextMenuSeparator
import com.crestide.ui.components.SearchBar
import com.crestide.ui.components.menuTriggerHighlight
import com.crestide.ui.theme.LocalCrestColors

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
    val colors = LocalCrestColors.current
    var showTopMenu by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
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
                    tint = colors.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            Text(
                text = "Settings",
                color = colors.headerForeground,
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
                    tint = colors.textPrimary,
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
                        tint = if (showTopMenu) colors.textActive else colors.textPrimary,
                        modifier = Modifier
                            .menuTriggerHighlight(showTopMenu)
                            .size(18.dp)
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

    HorizontalDivider(color = colors.rowDivider, thickness = 1.dp)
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
    val colors = LocalCrestColors.current
    var showSearchFilterMenu by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        SearchBar(
            query = searchQuery,
            onQueryChange = onQueryChange,
            placeholder = "Search settings",
            onSearch = onDismissKeyboard,
            trailingActions = {
                Box {
                    IconButton(
                        onClick = { showSearchFilterMenu = true },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = CrestIcons.Filter,
                            contentDescription = "Filter Settings",
                            tint = when {
                                searchQuery.contains("@modified") -> colors.focusBorder
                                showSearchFilterMenu -> colors.textActive
                                else -> colors.textSecondary
                            },
                            modifier = Modifier
                                .menuTriggerHighlight(showSearchFilterMenu)
                                .size(15.dp)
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
        )
    }

    HorizontalDivider(color = colors.rowDivider, thickness = 1.dp)
}
