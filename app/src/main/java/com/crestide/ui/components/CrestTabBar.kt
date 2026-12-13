package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.model.FileTypeRegistry
import com.crestide.icons.CrestIcons
import com.crestide.ui.TerminalTabPlan
import com.crestide.ui.theme.LocalCrestColors

data class CrestTabItem(
    val id: String,
    val title: String,
    val isModified: Boolean = false,
    val isOrphaned: Boolean = false
)

@Composable
fun CrestTabBar(
    tabs: List<CrestTabItem> = listOf(
        CrestTabItem("1", "index.html", true),
        CrestTabItem("2", "editor.js", false),
        CrestTabItem("3", "styles.css", false)
    ),
    activeTabId: String = "1",
    onTabSelect: (String) -> Unit = {},
    onTabClose: (String) -> Unit = {},
    onSplitClick: (() -> Unit)? = null,
    onCloseSplitClick: (() -> Unit)? = null,
    // VS Code dims tabs in the editor group that does not own focus instead of
    // outlining the group with an accent border.
    isFocused: Boolean = true
) {
    val colors = LocalCrestColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .background(colors.surfaceHeader),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
        tabs.forEach { tab ->
            val isActive = tab.id == activeTabId
            val bgColor = if (isActive) colors.tabActiveBg else colors.tabInactiveBg
            // VS Code marks the unfocused editor group by dimming its tabs rather
            // than drawing an accent border around the whole group.
            val focusAlpha = if (isFocused) 1f else 0.6f
            val textColor = (if (isActive) colors.textActive else colors.textSecondary)
                .copy(alpha = focusAlpha)

            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .background(bgColor)
                    .clickable { onTabSelect(tab.id) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // The synthesized terminal tab is identified by its sentinel id,
                // not by title (a file could also be named "Terminal").
                val (tabIcon, tabIconColor) = if (TerminalTabPlan.isTerminalTabId(tab.id)) {
                    CrestIcons.Terminal to FileTypeRegistry.ColorShell
                } else {
                    FileTypeRegistry.getFileIcon(tab.title)
                }
                Icon(
                    imageVector = tabIcon,
                    contentDescription = null,
                    tint = if (isActive) tabIconColor.copy(alpha = focusAlpha)
                    else tabIconColor.copy(alpha = 0.7f * focusAlpha),
                    modifier = Modifier.size(16.dp)
                )

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = tab.title,
                    color = if (tab.isOrphaned) colors.accentRed else textColor,
                    fontSize = 13.sp,
                    fontStyle = if (tab.isOrphaned) FontStyle.Italic else FontStyle.Normal,
                    textDecoration = if (tab.isOrphaned) TextDecoration.LineThrough else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // VS Code caps tab width (~160px by default) so many open tabs
                    // cannot squeeze the editor actions out of the split pane.
                    modifier = Modifier.widthIn(max = 104.dp)
                )

                Spacer(modifier = Modifier.width(6.dp))

                // Close / Dirty Action Button (VS Code style: cross turns into dot when unsaved)
                IconButton(
                    onClick = { onTabClose(tab.id) },
                    modifier = Modifier.size(20.dp)
                ) {
                    if (tab.isModified) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(colors.textActive.copy(alpha = focusAlpha))
                        )
                    } else {
                        Icon(
                            imageVector = CrestIcons.Close,
                            contentDescription = "Close Tab",
                            tint = colors.textSecondary.copy(alpha = focusAlpha),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // 1px `tab.border` separator, like VS Code's tab strip.
            Spacer(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(colors.tabBorder)
            )
        }
        }

        if (onSplitClick != null || onCloseSplitClick != null) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .background(colors.surfaceHeader)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (onSplitClick != null) {
                    IconButton(
                        onClick = onSplitClick,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = CrestIcons.Split,
                            contentDescription = "Split Editor",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                if (onCloseSplitClick != null) {
                    IconButton(
                        onClick = onCloseSplitClick,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = CrestIcons.Close,
                            contentDescription = "Close Split Pane",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}
