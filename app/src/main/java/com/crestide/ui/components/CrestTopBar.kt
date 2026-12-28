package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

/*
 * The top bar's three-dot trigger opens the categories menu from
 * CascadingMenu/CascadingMenuData. Menu entries dispatch only to callbacks
 * backed by capabilities that already exist in MainActivity (top-bar actions,
 * the command registry, or existing view state); entries without such a
 * capability stay disabled placeholders in CascadingMenuData.
 */

/** Vertical drag distance on the top bar that opens the quick controls panel. */
private val QuickControlsDragThreshold = 24.dp

@Composable
fun CrestTopBar(
    projectName: String = "Crest Project",
    onMenuClick: () -> Unit = {},
    onSaveClick: () -> Unit = {},
    onRunClick: () -> Unit = {},
    onUndoClick: () -> Unit = {},
    onRedoClick: () -> Unit = {},
    // False while a terminal tab is the focused pane's active surface:
    // editor Undo/Redo do not apply to a terminal, so both buttons (and
    // their cascading-menu entries below) stay disabled and dispatch nothing.
    undoRedoEnabled: Boolean = true,
    onSearchClick: () -> Unit = {},
    onExtensionsClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onOpenTerminalInTabClick: () -> Unit = {},
    onSettingsFileClick: () -> Unit = {},
    onSelectThemeClick: () -> Unit = {},
    onCommandPaletteClick: () -> Unit = {},
    onCommandClick: (commandId: String) -> Unit = {},
    onOpenSideBarView: (SideBarView) -> Unit = {},
    onOutlinePanelClick: () -> Unit = {},
    onQuickControlsOpen: () -> Unit = {}
) {
    val colors = LocalCrestColors.current

    Column(modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(colors.surfaceHeader)
                .pointerInput(QuickControlsDragThreshold) {
                    val thresholdPx = QuickControlsDragThreshold.toPx()
                    var dragDistance = 0f
                    detectVerticalDragGestures(
                        onVerticalDrag = { change, dragAmount ->
                            if (dragAmount > 0) dragDistance += dragAmount
                            change.consume()
                        },
                        onDragEnd = {
                            if (dragDistance > thresholdPx) onQuickControlsOpen()
                            dragDistance = 0f
                        },
                        onDragCancel = { dragDistance = 0f }
                    )
                }
                .padding(horizontal = 8.dp)
        ) {
            val totalWidth = maxWidth

            // =================================================================
            // 1. LEFT CONTROLS (Independently aligned to far left)
            // Uses CrestIcons: Menu, ArrowLeft, ArrowRight
            // =================================================================
            Row(
                modifier = Modifier.align(Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onMenuClick,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Menu,
                        contentDescription = "Open File Explorer",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                // Back navigation (Undo). Pressed feedback is manual: the highlight
                // hugs the icon via menuTriggerHighlight (same as the kebab trigger),
                // since the default ripple on this small transparent button is
                // effectively invisible. Highlighting the IconButton itself would
                // span its whole minimum-touch-target box and look like a big tile.
                val undoInteractionSource = remember { MutableInteractionSource() }
                val isUndoPressed by undoInteractionSource.collectIsPressedAsState()
                IconButton(
                    onClick = onUndoClick,
                    enabled = undoRedoEnabled,
                    interactionSource = undoInteractionSource,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.ArrowLeft,
                        contentDescription = "Navigate Back",
                        tint = if (!undoRedoEnabled) {
                            colors.textMuted
                        } else if (isUndoPressed) {
                            colors.textActive
                        } else {
                            colors.textPrimary
                        },
                        modifier = Modifier
                            .menuTriggerHighlight(isUndoPressed)
                            .size(17.dp)
                    )
                }

                Spacer(modifier = Modifier.width(2.dp))

                // Forward navigation (Redo)
                val redoInteractionSource = remember { MutableInteractionSource() }
                val isRedoPressed by redoInteractionSource.collectIsPressedAsState()
                IconButton(
                    onClick = onRedoClick,
                    enabled = undoRedoEnabled,
                    interactionSource = redoInteractionSource,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.ArrowRight,
                        contentDescription = "Navigate Forward",
                        tint = if (!undoRedoEnabled) {
                            colors.textMuted
                        } else if (isRedoPressed) {
                            colors.textActive
                        } else {
                            colors.textPrimary.copy(alpha = 0.75f)
                        },
                        modifier = Modifier
                            .menuTriggerHighlight(isRedoPressed)
                            .size(17.dp)
                    )
                }
            }

            // =================================================================
            // 2. CENTER: Mathematically Centered Command Center Search Bar
            // - Positioned at Alignment.Center relative to toolbar's full width
            // - Uses CrestIcons.Search and CrestIcons.ChevronDown
            // =================================================================
            val maxAvailableCenterWidth = (totalWidth - 208.dp).coerceAtLeast(120.dp)
            val searchWidth = (totalWidth * 0.52f)
                .coerceIn(160.dp, 560.dp)
                .coerceAtMost(maxAvailableCenterWidth)

            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(searchWidth)
                    .height(32.dp)
                    .background(
                        color = colors.topBarInputBg,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .border(
                        width = 1.5.dp,
                        color = colors.topBarInputBorder,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .clickable { onSearchClick() }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = CrestIcons.Search,
                    contentDescription = "Search",
                    tint = colors.textMuted,
                    modifier = Modifier.size(15.dp)
                )

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = projectName,
                    color = colors.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(4.dp))

                Icon(
                    imageVector = CrestIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.textMuted,
                    modifier = Modifier.size(15.dp)
                )
            }

            // =================================================================
            // 3. RIGHT CONTROLS (Independently aligned to far right)
            // Three-dot overflow menu using CrestIcons.KebabVertical
            // =================================================================
            Box(
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                CascadingMenu(
                    onAction = { action ->
                        when (action) {
                            CascadingMenuAction.Save -> onSaveClick()
                            CascadingMenuAction.Undo -> if (undoRedoEnabled) onUndoClick()
                            CascadingMenuAction.Redo -> if (undoRedoEnabled) onRedoClick()
                            CascadingMenuAction.Settings -> onSettingsClick()
                            CascadingMenuAction.SettingsFile -> onSettingsFileClick()
                            CascadingMenuAction.Extensions -> onExtensionsClick()
                            CascadingMenuAction.SelectTheme -> onSelectThemeClick()
                            CascadingMenuAction.CloseEditor ->
                                onCommandClick("workbench.action.closeActiveEditor")

                            CascadingMenuAction.ToggleLineComment ->
                                onCommandClick("editor.action.commentLine")

                            CascadingMenuAction.FindInProject ->
                                onOpenSideBarView(SideBarView.SEARCH)

                            CascadingMenuAction.SelectAll ->
                                onCommandClick("editor.action.selectAll")

                            CascadingMenuAction.ToggleLeftDock ->
                                onCommandClick("workbench.action.toggleSidebar")

                            CascadingMenuAction.ProjectPanel ->
                                onOpenSideBarView(SideBarView.EXPLORER)

                            CascadingMenuAction.OutlinePanel -> onOutlinePanelClick()
                            CascadingMenuAction.ToggleTerminalPanel ->
                                onCommandClick("workbench.action.terminal.toggleTerminal")

                            CascadingMenuAction.GitPanel ->
                                onOpenSideBarView(SideBarView.SOURCE_CONTROL)

                            CascadingMenuAction.CommandPalette -> onCommandPaletteClick()
                            CascadingMenuAction.GoToFile -> onSearchClick()
                            CascadingMenuAction.GoToLine ->
                                onCommandClick("editor.action.gotoLine")

                            CascadingMenuAction.OpenTerminalInTab -> onOpenTerminalInTabClick()
                        }
                    }
                ) { isOpen, onToggle ->
                    IconButton(
                        onClick = onToggle,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = CrestIcons.KebabVertical,
                            contentDescription = "More Actions",
                            tint = if (isOpen) colors.textActive else colors.textPrimary,
                            modifier = Modifier
                                .menuTriggerHighlight(isOpen)
                                .size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
