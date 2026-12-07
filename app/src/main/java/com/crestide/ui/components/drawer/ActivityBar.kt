package com.crestide.ui.components.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.SideBarView
import com.crestide.ui.theme.LocalCrestColors

/**
 * Individual Activity Bar Icon with Left Indicator Line.
 */
@Composable
fun ActivityBarItem(
    icon: ImageVector,
    contentDescription: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        // Iconic VS Code 2dp vertical active indicator on the far left edge
        if (isSelected) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(24.dp)
                    .background(colors.textActive)
                    .align(Alignment.CenterStart)
            )
        }

        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isSelected) colors.textActive else colors.textSecondary,
            modifier = Modifier.size(22.dp)
        )
    }
}

/**
 * VS Code Activity Bar (48dp dock on left side).
 */
@Composable
fun ActivityBar(
    activeView: SideBarView,
    onViewSelect: (SideBarView) -> Unit,
    onExtensionsClick: () -> Unit,
    onTerminalClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current

    Column(
        modifier = modifier
            .width(48.dp)
            .fillMaxHeight()
            .background(colors.activityBarBg)
            .border(
                width = 1.dp,
                color = colors.sideBarBorder,
                shape = RectangleShape
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(4.dp))

        // Explorer Item
        ActivityBarItem(
            icon = CrestIcons.Files,
            contentDescription = "Explorer",
            isSelected = activeView == SideBarView.EXPLORER,
            onClick = { onViewSelect(SideBarView.EXPLORER) }
        )

        // Search Item
        ActivityBarItem(
            icon = CrestIcons.Search,
            contentDescription = "Search",
            isSelected = activeView == SideBarView.SEARCH,
            onClick = { onViewSelect(SideBarView.SEARCH) }
        )

        // Source Control (Git) Item
        ActivityBarItem(
            icon = CrestIcons.SourceControl,
            contentDescription = "Source Control",
            isSelected = activeView == SideBarView.SOURCE_CONTROL,
            onClick = { onViewSelect(SideBarView.SOURCE_CONTROL) }
        )

        // Extensions Manager
        ActivityBarItem(
            icon = CrestIcons.Blocks,
            contentDescription = "Extensions",
            isSelected = false,
            onClick = onExtensionsClick
        )

        // Terminal Launcher
        ActivityBarItem(
            icon = CrestIcons.TerminalAlt,
            contentDescription = "Terminal",
            isSelected = false,
            onClick = onTerminalClick
        )

        Spacer(modifier = Modifier.weight(1f))

        // Settings (Gear) at bottom
        ActivityBarItem(
            icon = CrestIcons.SettingsGear,
            contentDescription = "Settings",
            isSelected = false,
            onClick = onSettingsClick
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}
