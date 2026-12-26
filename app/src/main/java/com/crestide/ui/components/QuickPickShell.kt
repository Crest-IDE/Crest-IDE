package com.crestide.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.crestide.core.commands.QuickPickEntry
import com.crestide.ui.theme.LocalCrestColors

/**
 * Lightweight bridge so [TermuxExtraKeysToolbar] can route navigation keys
 * (UP, DOWN, ESC, TAB, ENTER) to whichever [QuickPickShell] is currently open.
 */
object QuickPickNavBridge {
    @Volatile
    var activeHandler: ((Int) -> Boolean)? = null

    fun dispatch(keyCode: Int): Boolean = activeHandler?.invoke(keyCode) == true
}

/**
 * Bottom chrome heights the picker must keep reachable.
 *
 * [EXTRA_KEYS_HEIGHT] mirrors [TermuxExtraKeysToolbar]: two 36dp key rows plus the
 * 0.5dp dividers (~73dp). [WORKBENCH_STATUS_BAR_HEIGHT] mirrors
 * [CrestStatusBar]. They live here (rather than being measured) because the picker
 * is an overlay above the workspace, not a sibling of those bars.
 */
private val EXTRA_KEYS_HEIGHT = 73.dp
private val WORKBENCH_STATUS_BAR_HEIGHT = 24.dp

/**
 * Shared VS Code-style top-anchored QuickPick shell (`IQuickInputService` equivalent).
 * Reused by [CommandPalette], [ColorThemePickerDialog], and future pickers.
 *
 * Pickers may pass [onPreviewItem] to preview the highlighted entry before it is
 * committed (the Color Theme picker uses this to recolor the IDE live, exactly
 * like VS Code). Every dismissal path routes through [onDismiss] so a caller can
 * undo its preview there.
 */
@Composable
fun QuickPickShell(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    entries: List<QuickPickEntry>,
    emptyMessage: String,
    onDismiss: () -> Unit,
    initialSelectedIndex: Int = 0,
    /**
     * Optional live-preview hook used by the Color Theme picker. Called with the
     * currently highlighted item whenever the selection moves (keyboard or touch),
     * so a picker can apply its effect before the user commits.
     */
    onPreviewItem: ((QuickPickEntry.Item) -> Unit)? = null,
    /**
     * Whether the Termux extra keys toolbar is currently rendered below the picker.
     * The picker deliberately leaves that strip (plus the workbench status bar)
     * tappable instead of covering it, so the reserved height must follow the
     * `window.hideExtraKeys` setting instead of hardcoding the toolbar's height.
     */
    extraKeysVisible: Boolean = true,
    editorStatusBarVisible: Boolean = true
) {
    val colors = LocalCrestColors.current
    val focusRequester = remember { FocusRequester() }
    val selectableItems = remember(entries) { entries.filterIsInstance<QuickPickEntry.Item>() }
    var selectedIndex by remember(entries, initialSelectedIndex) {
        mutableStateOf(
            if (selectableItems.isEmpty()) 0
            else initialSelectedIndex.coerceIn(0, selectableItems.lastIndex)
        )
    }
    val listState = rememberLazyListState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val nestedScrollConnection = remember(keyboardController) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.Drag) {
                    keyboardController?.hide()
                }
                return Offset.Zero
            }
        }
    }

    val selectableItemsState by rememberUpdatedState(selectableItems)
    val onPreviewItemState by rememberUpdatedState(onPreviewItem)

    // Applies the live preview for whatever row is highlighted right now.
    fun notifyPreview() {
        val preview = onPreviewItemState ?: return
        selectableItemsState.getOrNull(selectedIndex)?.let(preview)
    }

    val currentHandleNavKey by rememberUpdatedState<(Int) -> Boolean> { keyCode ->
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (selectableItems.isNotEmpty()) {
                    selectedIndex = (selectedIndex + 1).coerceAtMost(selectableItems.lastIndex)
                    notifyPreview()
                }
                true
            }
            android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                if (selectableItems.isNotEmpty()) {
                    selectedIndex = (selectedIndex - 1).coerceAtLeast(0)
                    notifyPreview()
                }
                true
            }
            android.view.KeyEvent.KEYCODE_ENTER,
            android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                selectableItems.getOrNull(selectedIndex)?.onExecute?.invoke()
                true
            }
            android.view.KeyEvent.KEYCODE_ESCAPE -> {
                onDismiss()
                true
            }
            else -> false
        }
    }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.yield()
        focusRequester.requestFocus()
    }

    // VS Code previews the highlighted entry as soon as the picker appears (and
    // again whenever filtering changes which row is highlighted).
    LaunchedEffect(initialSelectedIndex, selectableItems) {
        if (selectableItems.isNotEmpty()) {
            onPreviewItem?.invoke(selectableItems[selectedIndex.coerceIn(0, selectableItems.lastIndex)])
        }
    }
    DisposableEffect(Unit) {
        val wrapper: (Int) -> Boolean = { keyCode -> currentHandleNavKey(keyCode) }
        QuickPickNavBridge.activeHandler = wrapper
        onDispose {
            if (QuickPickNavBridge.activeHandler === wrapper) {
                QuickPickNavBridge.activeHandler = null
            }
        }
    }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex in selectableItems.indices) {
            val visualIndex = entries.indexOf(selectableItems[selectedIndex])
            if (visualIndex >= 0) listState.animateScrollToItem(visualIndex)
        }
    }

    BackHandler(onBack = onDismiss)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(50f)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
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
                    ) { /* Consume click inside modal */ }
                    .shadow(
                        elevation = 14.dp,
                        shape = RoundedCornerShape(6.dp),
                        spotColor = Color(0x80000000),
                        ambientColor = Color(0x80000000)
                    )
                    .background(colors.surface, RoundedCornerShape(6.dp))
                    .border(1.dp, colors.inputBorder, RoundedCornerShape(6.dp))
            ) {
                SearchBar(
                    value = value,
                    onValueChange = {
                        onValueChange(it)
                        selectedIndex = 0
                    },
                    placeholder = placeholder,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    inputModifier = Modifier
                        .focusRequester(focusRequester)
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            currentHandleNavKey(event.nativeKeyEvent.keyCode)
                        },
                    leadingIcon = null,
                    showClearButton = false,
                    dismissKeyboardOnSearch = false,
                    onSearch = { selectableItems.getOrNull(selectedIndex)?.onExecute?.invoke() }
                )

                HorizontalDivider(color = colors.inputBorder, thickness = 1.dp)

                if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = emptyMessage,
                            color = colors.textSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .nestedScroll(nestedScrollConnection)
                            .padding(vertical = 4.dp, horizontal = 4.dp)
                    ) {
                        itemsIndexed(
                            items = entries,
                            key = { index, entry ->
                                when (entry) {
                                    is QuickPickEntry.Header -> "header_${entry.title}_$index"
                                    is QuickPickEntry.Item -> "item_${entry.id}_$index"
                                }
                            }
                        ) { _, entry ->
                            when (entry) {
                                is QuickPickEntry.Header -> QuickPickHeaderRow(entry.title)
                                is QuickPickEntry.Item -> {
                                    val isSelected = selectableItems.getOrNull(selectedIndex) == entry
                                    QuickPickItemRow(
                                        entry = entry,
                                        isSelected = isSelected,
                                        onClick = {
                                            // Highlight first so a committed preview is
                                            // also the theme the row applies.
                                            onPreviewItem?.invoke(entry)
                                            entry.onExecute()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // Leave the bottom bars touchable without dismissing: the workbench status
        // bar (24dp) and the extra keys toolbar (73dp), each reserved only when the
        // corresponding component is actually visible.
        Spacer(
            modifier = Modifier.height(
                (if (editorStatusBarVisible) WORKBENCH_STATUS_BAR_HEIGHT else 0.dp) +
                    (if (extraKeysVisible) EXTRA_KEYS_HEIGHT else 0.dp)
            )
        )
    }
}
