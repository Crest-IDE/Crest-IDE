package com.crestide.ui.components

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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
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
 * Shared VS Code-style top-anchored QuickPick shell (`IQuickInputService` equivalent).
 * Reused by [CommandPalette], [ColorThemePickerDialog], and future pickers.
 */
@Composable
fun QuickPickShell(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    entries: List<QuickPickEntry>,
    emptyMessage: String,
    onDismiss: () -> Unit,
    initialSelectedIndex: Int = 0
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

    val currentHandleNavKey by rememberUpdatedState<(Int) -> Boolean> { keyCode ->
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (selectableItems.isNotEmpty()) {
                    selectedIndex = (selectedIndex + 1).coerceAtMost(selectableItems.lastIndex)
                }
                true
            }
            android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                if (selectableItems.isNotEmpty()) {
                    selectedIndex = (selectedIndex - 1).coerceAtLeast(0)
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

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        val dialogView = LocalView.current
        val dialogWindow = remember(dialogView) {
            generateSequence(dialogView) { it.parent as? android.view.View }
                .mapNotNull { (it as? DialogWindowProvider)?.window }
                .firstOrNull()
        }
        SideEffect { dialogWindow?.setDimAmount(0f) }

        DisposableEffect(dialogWindow) {
            val window = dialogWindow ?: return@DisposableEffect onDispose {}
            val originalCallback = window.callback
            window.callback = object : android.view.Window.Callback by originalCallback {
                override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                    if (event.action == android.view.KeyEvent.ACTION_DOWN &&
                        currentHandleNavKey(event.keyCode)
                    ) {
                        return true
                    }
                    return originalCallback.dispatchKeyEvent(event)
                }
            }
            onDispose {
                if (window.callback !== originalCallback) {
                    window.callback = originalCallback
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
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
                                        onClick = { entry.onExecute() }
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
