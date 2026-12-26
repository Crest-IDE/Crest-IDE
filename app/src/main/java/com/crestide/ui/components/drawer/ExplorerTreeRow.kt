package com.crestide.ui.components.drawer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.model.FileTypeRegistry
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.FileTreeItem
import com.crestide.ui.components.menuTriggerHighlight
import com.crestide.ui.theme.LocalCrestColors
import java.io.File

@Composable
internal fun ExplorerFileRow(
    item: FileTreeItem,
    isExpanded: Boolean,
    isActive: Boolean,
    isCutPending: Boolean,
    activeIndentLevel: Int?,
    inlineOpState: InlineOpState?,
    isMenuOpen: Boolean,
    isMenuFromButton: Boolean,
    touchOffset: DpOffset,
    workspaceDir: File?,
    canPaste: Boolean,
    onTap: () -> Unit,
    onLongPress: (Offset) -> Unit,
    onMoreButtonClick: () -> Unit,
    onDismissMenu: () -> Unit,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalCrestColors.current
    val isFolder = item.isDirectory
    val activeRowText = if (colors.isDark) colors.textActive else Color.White

    // Immediate pressed feedback: a subtle translucent grey on touch-down that
    // fades back out over ~90ms on release/cancel. Active selection keeps priority.
    var isPressed by remember { mutableStateOf(false) }
    val rowBackground by animateColorAsState(
        targetValue = when {
            isActive -> colors.selectionBg
            isPressed -> colors.textSecondary.copy(alpha = 0.12f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = if (isPressed) 0 else 90),
        label = "explorerRowBackground"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .alpha(if (isCutPending) 0.5f else 1f)
            .background(rowBackground)
            .pointerInput(item.path, isExpanded, inlineOpState) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        try {
                            tryAwaitRelease()
                        } finally {
                            isPressed = false
                        }
                    },
                    onTap = { onTap() },
                    onLongPress = onLongPress
                )
            }
    ) {
        if (activeIndentLevel != null) {
            val guideX = (activeIndentLevel * 14 + 17).dp
            Box(
                modifier = Modifier
                    .padding(start = guideX)
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(colors.treeIndentGuide)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = (item.level * 14 + 8).dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(18.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isFolder) {
                    Icon(
                        imageVector = if (isExpanded) CrestIcons.ChevronDown else CrestIcons.ChevronRight,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                } else {
                    val iconData = FileTypeRegistry.getFileIcon(item.name)
                    Icon(
                        imageVector = iconData.first,
                        contentDescription = null,
                        tint = iconData.second,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = item.name,
                color = if (isActive) activeRowText else colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            Spacer(modifier = Modifier.width(4.dp))

            val isButtonMenuOpen = isMenuOpen && isMenuFromButton

            Box {
                IconButton(
                    onClick = onMoreButtonClick,
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.KebabVertical,
                        contentDescription = "More actions",
                        tint = when {
                            isButtonMenuOpen -> if (isActive) activeRowText else colors.textActive
                            isActive -> activeRowText.copy(alpha = 0.7f)
                            else -> colors.textSecondary.copy(alpha = 0.45f)
                        },
                        modifier = Modifier
                            .menuTriggerHighlight(isButtonMenuOpen)
                            .size(15.dp)
                    )
                }

                if (isButtonMenuOpen) {
                    ExplorerItemContextMenu(
                        item = item,
                        offset = DpOffset.Zero,
                        workspaceDir = workspaceDir,
                        canPaste = canPaste,
                        onDismiss = onDismissMenu,
                        onNewFile = onNewFile,
                        onNewFolder = onNewFolder,
                        onCut = onCut,
                        onCopy = onCopy,
                        onPaste = onPaste,
                        onRename = onRename,
                        onDelete = onDelete
                    )
                }
            }
        }

        if (isMenuOpen && !isMenuFromButton) {
            ExplorerItemContextMenu(
                item = item,
                offset = touchOffset,
                workspaceDir = workspaceDir,
                canPaste = canPaste,
                onDismiss = onDismissMenu,
                onNewFile = onNewFile,
                onNewFolder = onNewFolder,
                onCut = onCut,
                onCopy = onCopy,
                onPaste = onPaste,
                onRename = onRename,
                onDelete = onDelete
            )
        }
    }
}
