package com.crestide.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

/** Height of the top bar itself (excluding the status-bar inset). */
private val TopBarHeight = 44.dp

/** Upward drag distance on the handle that dismisses the panel. */
private val HandleSwipeThreshold = 24.dp

private const val PanelEnterMillis = 120
private const val PanelExitMillis = 100
private const val ScrimFadeMillis = 80

/** Entries shown in the quick controls panel (MVP: visual only, unwired). */
private val QuickControls: List<Pair<String, ImageVector>> = listOf(
    "Terminal" to CrestIcons.Terminal,
    "Split" to CrestIcons.Split,
    "Save" to CrestIcons.Save,
    "Explorer" to CrestIcons.FileTree,
    "Search" to CrestIcons.Search,
    "Run" to CrestIcons.PlayFilled
)

/**
 * Root-level overlay hosting the Quick Controls panel.
 *
 * Rendered as a sibling above the workspace so opening it never reflows or resizes
 * the editor, terminal, keyboard or bottom bars. It is anchored immediately below
 * the top bar (status-bar inset + [TopBarHeight]); the top bar and status bar stay
 * undimmed. A dimmed scrim covers the tab bar / editor / terminal and dismisses on
 * outside tap; the panel swallows taps that land inside it.
 *
 * @param visible whether the panel is shown
 * @param onDismiss invoked on outside tap, handle tap, handle up-swipe and Back
 */
@Composable
fun QuickControlsPanel(
    visible: Boolean,
    onDismiss: () -> Unit
) {
    val colors = LocalCrestColors.current
    val density = LocalDensity.current
    val topOffset = with(density) { WindowInsets.statusBars.getTop(this).toDp() } + TopBarHeight

    Box(modifier = Modifier.fillMaxSize()) {
        // Dimmed scrim — starts below the top bar so the top bar and status bar
        // stay undimmed. Tapping here (outside the panel) dismisses.
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(animationSpec = tween(ScrimFadeMillis)),
            exit = fadeOut(animationSpec = tween(ScrimFadeMillis))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = topOffset)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .pointerInput(Unit) {
                        detectTapGestures { onDismiss() }
                    }
            )
        }

        // Panel — slides down from behind the top bar. Drawn after the scrim so it
        // sits on top; its own pointer handling prevents taps leaking to the scrim.
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topOffset),
            enter = slideInVertically(
                initialOffsetY = { -it },
                animationSpec = tween(PanelEnterMillis, easing = FastOutLinearInEasing)
            ) + fadeIn(animationSpec = tween(PanelEnterMillis, easing = FastOutLinearInEasing)),
            exit = slideOutVertically(
                targetOffsetY = { -it },
                animationSpec = tween(PanelExitMillis, easing = LinearOutSlowInEasing)
            ) + fadeOut(animationSpec = tween(PanelExitMillis, easing = LinearOutSlowInEasing))
        ) {
            Column(
                modifier = Modifier
                    // Swallow taps inside the panel so they never reach the scrim.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .fillMaxWidth()
                    .background(colors.surfaceHeader)
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            ) {
                // Drag handle — tap or up-swipe to dismiss. Gesture is scoped to the
                // handle only, so scrolling/tapping the body never dismisses.
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 8.dp, bottom = 8.dp)
                        .size(width = 40.dp, height = 4.dp)
                        .background(colors.textMuted.copy(alpha = 0.55f), CircleShape)
                        .pointerInput(Unit) {
                            val thresholdPx = HandleSwipeThreshold.toPx()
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
                        .clickable { onDismiss() }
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
    }
}
