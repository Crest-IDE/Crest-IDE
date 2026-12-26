package com.crestide.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

/**
 * Actions in the top bar's three-dot overflow menu, in display order.
 *
 * This is the ONLY overflow menu that offers "Open Terminal in Tab" (it
 * creates a new independent terminal tab/session in the active editor
 * pane); the split terminal's own header deliberately has no ellipsis
 * button. The menu composable renders every entry below, and its `when`
 * dispatch is exhaustive — a new entry cannot be added without being
 * rendered and wired here.
 */
internal enum class TopBarOverflowAction(val label: String) {
    Save("Save"),
    Extensions("Extensions"),
    OpenTerminalInTab("Open Terminal in Tab"),
    Settings("Settings")
}

/** Vertical drag distance needed to open (down) or close (up) the quick controls sheet. */
private val QuickControlsDragThreshold = 24.dp

/** Slide/fade duration for revealing and hiding the quick controls sheet. */
private const val QuickControlsAnimationMillis = 180

/** Entries shown in the quick controls sheet (MVP: visual only, unwired). */
private val QuickControls: List<Pair<String, ImageVector>> = listOf(
    "Terminal" to CrestIcons.Terminal,
    "Split" to CrestIcons.Split,
    "Save" to CrestIcons.Save,
    "Explorer" to CrestIcons.FileTree,
    "Search" to CrestIcons.Search,
    "Run" to CrestIcons.PlayFilled
)

@Composable
fun CrestTopBar(
    projectName: String = "Crest Project",
    onMenuClick: () -> Unit = {},
    onSaveClick: () -> Unit = {},
    onRunClick: () -> Unit = {},
    onUndoClick: () -> Unit = {},
    onRedoClick: () -> Unit = {},
    onSearchClick: () -> Unit = {},
    onExtensionsClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onOpenTerminalInTabClick: () -> Unit = {}
) {
    val colors = LocalCrestColors.current
    var quickControlsExpanded by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = quickControlsExpanded) {
        quickControlsExpanded = false
    }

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
                            if (dragDistance > thresholdPx) quickControlsExpanded = true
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

                // Back navigation (Undo)
                IconButton(
                    onClick = onUndoClick,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.ArrowLeft,
                        contentDescription = "Navigate Back",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }

                Spacer(modifier = Modifier.width(2.dp))

                // Forward navigation (Redo)
                IconButton(
                    onClick = onRedoClick,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.ArrowRight,
                        contentDescription = "Navigate Forward",
                        tint = colors.textPrimary.copy(alpha = 0.75f),
                        modifier = Modifier.size(17.dp)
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
                var showMenu by remember { mutableStateOf(false) }

                IconButton(
                    onClick = { showMenu = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.KebabVertical,
                        contentDescription = "More Actions",
                        tint = if (showMenu) colors.textActive else colors.textPrimary,
                        modifier = Modifier
                            .menuTriggerHighlight(showMenu)
                            .size(18.dp)
                    )
                }

                ContextMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false }
                ) {
                    TopBarOverflowAction.entries.forEach { action ->
                        if (action == TopBarOverflowAction.Settings) {
                            ContextMenuSeparator()
                        }
                        ContextMenuItem(
                            text = action.label,
                            icon = when (action) {
                                TopBarOverflowAction.Save -> CrestIcons.Save
                                TopBarOverflowAction.Extensions -> CrestIcons.Blocks
                                TopBarOverflowAction.OpenTerminalInTab -> CrestIcons.Terminal
                                TopBarOverflowAction.Settings -> CrestIcons.SettingsGear
                            },
                            onClick = {
                                showMenu = false
                                when (action) {
                                    TopBarOverflowAction.Save -> onSaveClick()
                                    TopBarOverflowAction.Extensions -> onExtensionsClick()
                                    TopBarOverflowAction.OpenTerminalInTab -> onOpenTerminalInTabClick()
                                    TopBarOverflowAction.Settings -> onSettingsClick()
                                }
                            }
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = quickControlsExpanded,
            enter = expandVertically(animationSpec = tween(QuickControlsAnimationMillis)) +
                fadeIn(animationSpec = tween(QuickControlsAnimationMillis)),
            exit = shrinkVertically(animationSpec = tween(QuickControlsAnimationMillis)) +
                fadeOut(animationSpec = tween(QuickControlsAnimationMillis))
        ) {
            QuickControlsSheet(onDismiss = { quickControlsExpanded = false })
        }
    }
}

/**
 * Slide-down quick controls panel revealed by swiping the top bar downward.
 * Swiping the panel upward (or tapping the handle / pressing back) dismisses it.
 * MVP: controls are visual placeholders and are not wired to actions yet.
 */
@Composable
private fun QuickControlsSheet(onDismiss: () -> Unit) {
    val colors = LocalCrestColors.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceHeader)
            .pointerInput(QuickControlsDragThreshold) {
                val thresholdPx = QuickControlsDragThreshold.toPx()
                var dragDistance = 0f
                detectVerticalDragGestures(
                    onVerticalDrag = { change, dragAmount ->
                        if (dragAmount < 0) dragDistance -= dragAmount
                        change.consume()
                    },
                    onDragEnd = {
                        if (dragDistance > thresholdPx) onDismiss()
                        dragDistance = 0f
                    },
                    onDragCancel = { dragDistance = 0f }
                )
            }
            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
    ) {
        // Drag handle — tap to dismiss.
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 2.dp, bottom = 8.dp)
                .size(width = 32.dp, height = 4.dp)
                .background(colors.textMuted.copy(alpha = 0.55f), CircleShape)
                .clickable(onClick = onDismiss)
        )

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            QuickControls.chunked(3).forEach { rowControls ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    rowControls.forEach { (label, icon) ->
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .height(58.dp)
                                .background(colors.background, RoundedCornerShape(6.dp)),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = colors.textPrimary,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = label,
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
