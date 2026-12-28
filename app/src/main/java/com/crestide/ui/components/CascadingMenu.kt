package com.crestide.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors
import kotlin.math.roundToInt

/** Screen-edge clearance for both surfaces, inside the system/IME insets. */
private val MenuMargin = 8.dp

/** Visual gap between the parent menu surface and the submenu surface. */
private val MenuGap = 10.dp

/** Horizontal reveal of the parent surface under an overlapping mobile submenu. */
private val MobileParentPeek = 10.dp

/** Below the selected row, the submenu opens there only if it gets at least this height. */
private val MobileStackedMinSubmenuHeight = 180.dp

/** When the screen is tight, an overlapping submenu still keeps at least this much usable height. */
private val MobileMinSubmenuHeight = 128.dp

/**
 * Minimum readable width for placing the submenu to the left of the main menu on narrow
 * windows, where the wider desktop side-by-side layout (216dp) does not fit.
 */
private val MobileSideMinSubmenuWidth = 144.dp

private val MainMenuWidth = 232.dp
private val SubmenuPreferredWidth = 280.dp

/** A submenu this wide still fits beside the parent, so the desktop side-by-side layout is used. */
private val SideBySideMinSubmenuWidth = 216.dp

/** Main-menu metrics, mirrored from the compact [ContextMenuItem] rows, used until measured row bounds arrive. */
private val MainMenuVerticalPadding = 4.dp
private val MainMenuRowHeight = 34.dp

private const val DimFadeMillis = 100
private const val SubmenuAppearMillis = 90

/** Triggers are placed below this many pixels of the anchor's lower edge. */
private const val SubmenuAppearOffsetDp = 6

/**
 * A ⋮-triggered cascading menu: a main category menu plus an independent submenu layer.
 *
 * Both surfaces live in a single non-focusable, full-window overlay [Popup]. Keeping one
 * overlay that never takes window focus means the editor WebView and IME keep their focus
 * (no keyboard flash when the menu opens or closes), and there is no second focusable window
 * competing with the first. All placement happens in the overlay's own coordinate space.
 *
 * - Wide windows: the submenu opens beside the parent, preferring the right side and flipping
 *   to the left when the right side lacks room.
 * - Narrow windows: the submenu is a distinct floating card offset over a dimmed parent, and
 *   never covers the parent completely.
 *
 * Submenu entries backed by an existing Crest capability ([CascadingMenuEntry.Item.action]
 * non-null) dispatch via [onAction] and close the menu; all other entries render as
 * disabled placeholders and dispatch nothing. The caller supplies the trigger UI via
 * [trigger] and maps actions to existing callbacks via [onAction].
 */
@Composable
fun CascadingMenu(
    modifier: Modifier = Modifier,
    onAction: (CascadingMenuAction) -> Unit = {},
    trigger: @Composable (isOpen: Boolean, onToggle: () -> Unit) -> Unit
) {
    var showMain by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf<CascadingMenuCategory?>(null) }
    var triggerBounds by remember { mutableStateOf<Rect?>(null) }
    val rowBoundsByCategory = remember { mutableStateMapOf<CascadingMenuCategory, Rect>() }

    fun closeSubmenu() {
        selectedCategory = null
    }

    fun closeAll() {
        showMain = false
        selectedCategory = null
        rowBoundsByCategory.clear()
    }

    // Back closes the submenu first, then the main menu. This handler lives in the activity
    // composition because the non-focusable overlay Popup does not receive back events itself.
    BackHandler(enabled = showMain) {
        if (selectedCategory != null) closeSubmenu() else closeAll()
    }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing
    val insets = EdgeInsetsPx(
        left = safeDrawing.getLeft(density, layoutDirection),
        top = safeDrawing.getTop(density),
        right = safeDrawing.getRight(density, layoutDirection),
        bottom = safeDrawing.getBottom(density)
    )

    Box(modifier = modifier) {
        Box(
            modifier = Modifier.onGloballyPositioned { coordinates ->
                triggerBounds = coordinates.boundsInWindow()
            }
        ) {
            trigger(showMain) {
                if (showMain) closeAll() else showMain = true
            }
        }

        val anchor = triggerBounds
        if (showMain && anchor != null) {
            CascadingMenuOverlay(
                triggerBounds = anchor,
                selectedCategory = selectedCategory,
                selectedRowBounds = selectedCategory?.let { rowBoundsByCategory[it] },
                insets = insets,
                onCloseAll = ::closeAll,
                onCloseSubmenu = ::closeSubmenu,
                onActionClick = { action ->
                    onAction(action)
                    closeAll()
                },
                onCategoryClick = { selectedCategory = it },
                onRowPositioned = { category, bounds ->
                    if (rowBoundsByCategory[category] != bounds) {
                        rowBoundsByCategory[category] = bounds
                    }
                }
            )
        }
    }
}

private data class EdgeInsetsPx(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

private enum class SubmenuSide { Right, Left }

/** Places the full-window overlay at the parent window's origin so its coordinates match. */
private object WindowOriginPositionProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset = IntOffset.Zero
}

@Composable
private fun CascadingMenuOverlay(
    triggerBounds: Rect,
    selectedCategory: CascadingMenuCategory?,
    selectedRowBounds: Rect?,
    insets: EdgeInsetsPx,
    onCloseAll: () -> Unit,
    onCloseSubmenu: () -> Unit,
    onActionClick: (CascadingMenuAction) -> Unit,
    onCategoryClick: (CascadingMenuCategory) -> Unit,
    onRowPositioned: (CascadingMenuCategory, Rect) -> Unit
) {
    val density = LocalDensity.current
    val scrimInteraction = remember { MutableInteractionSource() }

    Popup(
        popupPositionProvider = WindowOriginPositionProvider,
        onDismissRequest = onCloseAll,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            clippingEnabled = false
        )
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val windowWidth = constraints.maxWidth
            val windowHeight = constraints.maxHeight

            val marginPx = with(density) { MenuMargin.roundToPx() }
            val gapPx = with(density) { MenuGap.roundToPx() }
            val peekPx = with(density) { MobileParentPeek.roundToPx() }
            val mainWidthTargetPx = with(density) { MainMenuWidth.roundToPx() }
            val submenuPreferredWidthPx = with(density) { SubmenuPreferredWidth.roundToPx() }
            val minSideBySideWidthPx = with(density) { SideBySideMinSubmenuWidth.roundToPx() }
            val stackedMinSubmenuHeightPx = with(density) { MobileStackedMinSubmenuHeight.roundToPx() }
            val minSubmenuHeightPx = with(density) { MobileMinSubmenuHeight.roundToPx() }
            val minSideSubmenuWidthPx = with(density) { MobileSideMinSubmenuWidth.roundToPx() }
            val mainPaddingPx = with(density) { MainMenuVerticalPadding.roundToPx() }
            val rowHeightPx = with(density) { MainMenuRowHeight.roundToPx() }

            val content = IntRect(
                left = insets.left + marginPx,
                top = insets.top + marginPx,
                right = (windowWidth - insets.right - marginPx).coerceAtLeast(insets.left + marginPx),
                bottom = (windowHeight - insets.bottom - marginPx).coerceAtLeast(insets.top + marginPx)
            )
            if (content.width <= 0 || content.height <= 0) return@BoxWithConstraints

            // Anchored to the existing ⋮ trigger: below it, right edges aligned, clamped inward.
            val mainWidthPx = minOf(mainWidthTargetPx, content.width)
            val mainX = (triggerBounds.right.roundToInt() - mainWidthPx).coerceIn(
                content.left,
                maxOf(content.left, content.right - mainWidthPx)
            )
            val mainY = triggerBounds.bottom.roundToInt().coerceIn(content.top, content.bottom)

            val sideBySide = sideBySideSide(
                content = content,
                mainLeft = mainX,
                mainWidth = mainWidthPx,
                gap = gapPx,
                minSubmenuWidth = minSideBySideWidthPx
            ) != null
            val dimProgress by animateFloatAsState(
                targetValue = if (!sideBySide && selectedCategory != null) 1f else 0f,
                animationSpec = tween(DimFadeMillis),
                label = "cascadingMenuParentDim"
            )

            Box(modifier = Modifier.fillMaxSize()) {
                // Transparent full-window scrim: outside taps dismiss the whole menu and never
                // reach the editor, drawers or toolbar underneath.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = scrimInteraction,
                            indication = null,
                            onClick = onCloseAll
                        )
                )

                Layout(
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        MainMenuCard(
                            selectedCategory = selectedCategory,
                            dimProgress = dimProgress,
                            onCategoryClick = onCategoryClick,
                            onCategoryRowPositioned = onRowPositioned
                        )
                        val category = selectedCategory
                        if (category != null) {
                            key(category) {
                                AppearingSubmenuCard(
                                    category = category,
                                    onBack = onCloseSubmenu,
                                    onItemClick = onActionClick
                                )
                            }
                        }
                    }
                ) { measurables, layoutConstraints ->
                    val rootWidth = layoutConstraints.maxWidth
                    val rootHeight = layoutConstraints.maxHeight
                    val mainMeasurable = measurables.getOrNull(0)
                        ?: return@Layout layout(rootWidth, rootHeight) {}

                    val mainMaxHeight = (content.bottom - mainY).coerceAtLeast(0)
                    val mainPlaceable = mainMeasurable.measure(
                        Constraints(
                            minWidth = mainWidthPx,
                            maxWidth = mainWidthPx,
                            minHeight = 0,
                            maxHeight = mainMaxHeight
                        )
                    )
                    val mainRect = IntRect(
                        left = mainX,
                        top = mainY,
                        right = mainX + mainPlaceable.width,
                        bottom = mainY + mainPlaceable.height
                    )

                    val submenuMeasurable = measurables.getOrNull(1)
                    var submenuLeft = 0
                    var submenuTop = 0
                    var submenuPlaceable: androidx.compose.ui.layout.Placeable? = null

                    if (submenuMeasurable != null && selectedCategory != null) {
                        val categoryIndex = selectedCategory.ordinal
                        val fallbackRowTop = mainRect.top + mainPaddingPx + categoryIndex * rowHeightPx
                        val rowTop = selectedRowBounds?.top?.roundToInt() ?: fallbackRowTop
                        val rowBottom = selectedRowBounds?.bottom?.roundToInt() ?: (fallbackRowTop + rowHeightPx)

                        val side = sideBySideSide(
                            content = content,
                            mainLeft = mainRect.left,
                            mainWidth = mainRect.width,
                            gap = gapPx,
                            minSubmenuWidth = minSideBySideWidthPx
                        )

                        if (side != null) {
                            // Desktop / large screen: own card beside the parent, never over it.
                            val sideSpace = besideSpace(content, mainRect.left, mainRect.width, gapPx, side)
                            val submenuWidth = minOf(submenuPreferredWidthPx, sideSpace).coerceAtLeast(0)
                            if (submenuWidth > 0) {
                                val placeable = submenuMeasurable.measure(
                                    Constraints(
                                        minWidth = submenuWidth,
                                        maxWidth = submenuWidth,
                                        minHeight = 0,
                                        maxHeight = content.height
                                    )
                                )
                                val maxY = maxOf(content.top, content.bottom - placeable.height)
                                val y = rowTop.coerceIn(content.top, maxY)
                                val rawX = when (side) {
                                    SubmenuSide.Right -> mainRect.right + gapPx
                                    SubmenuSide.Left -> mainRect.left - gapPx - placeable.width
                                }
                                val x = rawX.coerceIn(
                                    content.left,
                                    maxOf(content.left, content.right - placeable.width)
                                )
                                submenuPlaceable = placeable
                                submenuLeft = x
                                submenuTop = y
                            }
                        } else {
                            // Mobile / small screen: the submenu is anchored to the selected
                            // category row, never to the bottom edge of the main menu.
                            //   1. Directly below the selected row (10dp gap) when that space
                            //      gives the submenu a usable height.
                            //   2. Otherwise to the left of the main menu, top-aligned with
                            //      the selected row, if a readable width fits there.
                            //   3. Otherwise below the selected row, clamped so the submenu
                            //      keeps a minimum height; the parent top stays visible above
                            //      it and a right-hand strip of the parent peeks out beside it.
                            // Widths and heights are constrained to the content area and the
                            // submenu list scrolls internally when its height is capped. The
                            // side reveal shrinks on very narrow windows so the submenu still
                            // gets usable width while a sliver of the parent stays visible.
                            val effectivePeek = minOf(peekPx, content.width / 4)
                            val overlapWidth = minOf(
                                submenuPreferredWidthPx,
                                (content.width - effectivePeek).coerceAtLeast(0)
                            )
                            val belowRowTop = rowBottom + gapPx
                            val spaceBelowRow = (content.bottom - belowRowTop).coerceAtLeast(0)
                            val leftSpace = (mainRect.left - gapPx - content.left).coerceAtLeast(0)
                            // Latest top that still leaves the minimum usable submenu height.
                            val minHeightTop = maxOf(
                                content.top,
                                content.bottom - minSubmenuHeightPx
                            )

                            var submenuWidth = 0
                            var submenuMaxHeight = 0
                            var desiredLeft = 0
                            var desiredTop = content.top
                            when {
                                spaceBelowRow >= stackedMinSubmenuHeightPx -> {
                                    submenuWidth = overlapWidth
                                    submenuMaxHeight = spaceBelowRow
                                    desiredLeft = mainRect.right - effectivePeek - submenuWidth
                                    desiredTop = belowRowTop
                                }

                                leftSpace >= minSideSubmenuWidthPx -> {
                                    submenuWidth = minOf(submenuPreferredWidthPx, leftSpace)
                                    submenuMaxHeight = (content.bottom - rowTop).coerceAtLeast(0)
                                    desiredLeft = mainRect.left - gapPx - submenuWidth
                                    desiredTop = rowTop
                                }

                                else -> {
                                    submenuWidth = overlapWidth
                                    desiredTop = belowRowTop.coerceIn(content.top, minHeightTop)
                                    submenuMaxHeight = (content.bottom - desiredTop).coerceAtLeast(0)
                                    desiredLeft = mainRect.right - effectivePeek - submenuWidth
                                }
                            }

                            if (submenuWidth > 0 && submenuMaxHeight > 0) {
                                val placeable = submenuMeasurable.measure(
                                    Constraints(
                                        minWidth = submenuWidth,
                                        maxWidth = submenuWidth,
                                        minHeight = 0,
                                        maxHeight = submenuMaxHeight
                                    )
                                )
                                // Aligned with the selected row, shifted up only as far as
                                // needed to fit the measured height; clamped to the content.
                                val top = desiredTop.coerceIn(
                                    content.top,
                                    maxOf(content.top, content.bottom - placeable.height)
                                )
                                val x = desiredLeft.coerceIn(
                                    content.left,
                                    maxOf(content.left, content.right - placeable.width)
                                )
                                submenuPlaceable = placeable
                                submenuLeft = x
                                submenuTop = top
                            }
                        }
                    }

                    layout(rootWidth, rootHeight) {
                        mainPlaceable.place(mainRect.left, mainRect.top)
                        submenuPlaceable?.place(submenuLeft, submenuTop)
                    }
                }
            }
        }
    }
}

/** Space available beside the parent card on [side], excluding the gap and content margins. */
private fun besideSpace(
    content: IntRect,
    mainLeft: Int,
    mainWidth: Int,
    gap: Int,
    side: SubmenuSide
): Int {
    val mainRight = mainLeft + mainWidth
    return when (side) {
        SubmenuSide.Right -> content.right - (mainRight + gap)
        SubmenuSide.Left -> (mainLeft - gap) - content.left
    }
}

/** Prefers the right side, flips to the left, and returns null when neither fits. */
private fun sideBySideSide(
    content: IntRect,
    mainLeft: Int,
    mainWidth: Int,
    gap: Int,
    minSubmenuWidth: Int
): SubmenuSide? {
    if (besideSpace(content, mainLeft, mainWidth, gap, SubmenuSide.Right) >= minSubmenuWidth) {
        return SubmenuSide.Right
    }
    if (besideSpace(content, mainLeft, mainWidth, gap, SubmenuSide.Left) >= minSubmenuWidth) {
        return SubmenuSide.Left
    }
    return null
}

/**
 * Main categories card. The selected category stays at full strength; while a mobile submenu
 * is open the card surface and the unselected labels dim so the parent recedes behind the
 * submenu without losing legibility.
 */
@Composable
private fun MainMenuCard(
    selectedCategory: CascadingMenuCategory?,
    dimProgress: Float,
    onCategoryClick: (CascadingMenuCategory) -> Unit,
    onCategoryRowPositioned: (CascadingMenuCategory, Rect) -> Unit
) {
    val colors = LocalCrestColors.current
    val shape = RoundedCornerShape(6.dp)
    val surfaceInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(elevation = 8.dp, shape = shape, clip = false)
            .clip(shape)
            .background(colors.surface, shape)
            .border(1.dp, colors.buttonSecondaryBorder, shape)
            .clickable(
                interactionSource = surfaceInteraction,
                indication = null,
                onClick = {}
            )
    ) {
        if (dimProgress > 0f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(colors.background.copy(alpha = 0.30f * dimProgress))
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = MainMenuVerticalPadding)
        ) {
            CascadingMenuCategory.entries.forEach { category ->
                val isSelected = category == selectedCategory
                val rowAlpha = if (isSelected) 1f else 1f - 0.42f * dimProgress
                ContextMenuItem(
                    text = category.label,
                    icon = category.icon,
                    trailingIcon = CrestIcons.ChevronRight,
                    isHighlighted = isSelected,
                    rowHeight = MainMenuRowHeight,
                    horizontalPadding = 8.dp,
                    iconSpacing = 8.dp,
                    trailingSpacing = 8.dp,
                    lineHeight = 17.sp,
                    onClick = { onCategoryClick(category) },
                    modifier = Modifier
                        .graphicsLayer { alpha = rowAlpha }
                        .onGloballyPositioned { coordinates ->
                            val position = coordinates.positionInRoot()
                            val width = coordinates.size.width
                            val height = coordinates.size.height
                            onCategoryRowPositioned(
                                category,
                                Rect(
                                    left = position.x,
                                    top = position.y,
                                    right = position.x + width,
                                    bottom = position.y + height
                                )
                            )
                        }
                )
            }
        }
    }
}

@Composable
private fun AppearingSubmenuCard(
    category: CascadingMenuCategory,
    onBack: () -> Unit,
    onItemClick: (CascadingMenuAction) -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(SubmenuAppearMillis),
        label = "cascadingMenuSubmenuAppear"
    )
    SubmenuCard(
        category = category,
        onBack = onBack,
        onItemClick = onItemClick,
        modifier = Modifier.graphicsLayer {
            alpha = progress
            translationY = (1f - progress) * SubmenuAppearOffsetDp.dp.toPx()
        }
    )
}

/**
 * Submenu surface: a compact fixed header (back arrow + category name) over a scrollable
 * list of disabled placeholder entries. Kept visually distinct from the parent card through
 * its background, border, radius and higher elevation.
 */
@Composable
private fun SubmenuCard(
    category: CascadingMenuCategory,
    onBack: () -> Unit,
    onItemClick: (CascadingMenuAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current
    val shape = RoundedCornerShape(7.dp)
    val surfaceInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = 12.dp, shape = shape, clip = false)
            .clip(shape)
            .background(colors.surfaceHeader, shape)
            .border(1.dp, colors.textSecondary.copy(alpha = 0.5f), shape)
            .clickable(
                interactionSource = surfaceInteraction,
                indication = null,
                onClick = {}
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SubmenuHeader(title = category.label, onBack = onBack)
            ContextMenuSeparator(
                modifier = Modifier.padding(horizontal = 5.dp),
                verticalPadding = 2.dp
            )
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 4.dp)
            ) {
                CascadingMenuData.entriesFor(category).forEach { entry ->
                    when (entry) {
                        is CascadingMenuEntry.Item -> ContextMenuItem(
                            text = entry.label,
                            icon = entry.icon,
                            shortcut = entry.shortcut,
                            enabled = entry.enabled,
                            rowHeight = MainMenuRowHeight,
                            horizontalPadding = 8.dp,
                            iconSpacing = 8.dp,
                            trailingSpacing = 8.dp,
                            lineHeight = 17.sp,
                            onClick = { entry.action?.let(onItemClick) }
                        )

                        CascadingMenuEntry.Separator -> ContextMenuSeparator(
                            verticalPadding = 2.dp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubmenuHeader(
    title: String,
    onBack: () -> Unit
) {
    val colors = LocalCrestColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 5.dp, end = 5.dp, top = 4.dp)
            .height(32.dp)
            .clip(shape)
            .background(
                color = if (isPressed) colors.textActive.copy(alpha = 0.08f) else Color.Transparent,
                shape = shape
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onBack
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = CrestIcons.ArrowLeft,
            contentDescription = "Back to categories",
            tint = colors.textPrimary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
