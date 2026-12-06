package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons

/**
 * Shared VS Code Classic visual tokens for all search & filter inputs in Crest IDE.
 */
object SearchBarDefaults {
    val InputBg = Color(0xFF313131)
    val InputBorder = Color(0xFF3C3C3C)
    val FocusBorder = Color(0xFF007ACC)
    val TextColor = Color(0xFFFFFFFF)
    val PlaceholderColor = Color(0xFF858585)
    val IconInactive = Color(0xFF858585)
    val IconActive = Color(0xFFCCCCCC)

    val Shape = RoundedCornerShape(2.dp)
    val Height = 34.dp
    val SearchIconSize = 16.dp
    val ClearButtonSize = 24.dp
    val ClearIconSize = 14.dp
    val TextSize = 13.sp
}

/**
 * Unified VS Code-styled search bar used across Settings, File Drawer Search,
 * Extensions, Command Palette, and future IDE search surfaces.
 */
@Composable
fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    leadingIcon: ImageVector? = CrestIcons.Search,
    showClearButton: Boolean = true,
    dismissKeyboardOnSearch: Boolean = true,
    onSearch: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null,
    trailingActions: (@Composable RowScope.() -> Unit)? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    SearchBarShell(
        isEmpty = query.isEmpty(),
        isFocused = isFocused,
        placeholder = placeholder,
        modifier = modifier,
        leadingIcon = leadingIcon,
        showClearButton = showClearButton,
        onClear = {
            // Keep focus & keyboard open so the user can immediately type a new query.
            if (onClear != null) onClear() else onQueryChange("")
        },
        trailingActions = trailingActions
    ) { fieldModifier ->
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = fieldModifier
                .then(inputModifier)
                .onFocusChanged { isFocused = it.isFocused },
            singleLine = true,
            textStyle = searchTextStyle(),
            cursorBrush = SolidColor(SearchBarDefaults.FocusBorder),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = searchKeyboardActions(onSearch, dismissKeyboardOnSearch, focusManager, keyboardController)
        )
    }
}

/**
 * [TextFieldValue] overload of [SearchBar] for callers that manage cursor
 * selection or key events directly (such as Command Palette).
 */
@Composable
fun SearchBar(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    leadingIcon: ImageVector? = CrestIcons.Search,
    showClearButton: Boolean = true,
    dismissKeyboardOnSearch: Boolean = true,
    onSearch: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null,
    trailingActions: (@Composable RowScope.() -> Unit)? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    SearchBarShell(
        isEmpty = value.text.isEmpty(),
        isFocused = isFocused,
        placeholder = placeholder,
        modifier = modifier,
        leadingIcon = leadingIcon,
        showClearButton = showClearButton,
        onClear = {
            if (onClear != null) onClear() else onValueChange(TextFieldValue(""))
        },
        trailingActions = trailingActions
    ) { fieldModifier ->
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier
                .then(inputModifier)
                .onFocusChanged { isFocused = it.isFocused },
            singleLine = true,
            textStyle = searchTextStyle(),
            cursorBrush = SolidColor(SearchBarDefaults.FocusBorder),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = searchKeyboardActions(onSearch, dismissKeyboardOnSearch, focusManager, keyboardController)
        )
    }
}

private fun searchTextStyle() = TextStyle(
    color = SearchBarDefaults.TextColor,
    fontSize = SearchBarDefaults.TextSize,
    fontFamily = FontFamily.SansSerif
)

private fun searchKeyboardActions(
    onSearch: (() -> Unit)?,
    dismissKeyboardOnSearch: Boolean,
    focusManager: androidx.compose.ui.focus.FocusManager,
    keyboardController: androidx.compose.ui.platform.SoftwareKeyboardController?
) = KeyboardActions(
    onSearch = {
        onSearch?.invoke()
        if (dismissKeyboardOnSearch) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
)

@Composable
private fun SearchBarShell(
    isEmpty: Boolean,
    isFocused: Boolean,
    placeholder: String,
    modifier: Modifier,
    leadingIcon: ImageVector?,
    showClearButton: Boolean,
    onClear: () -> Unit,
    trailingActions: (@Composable RowScope.() -> Unit)?,
    textField: @Composable (Modifier) -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(SearchBarDefaults.Height)
            .background(SearchBarDefaults.InputBg, SearchBarDefaults.Shape)
            .border(
                width = 1.dp,
                color = if (isFocused) SearchBarDefaults.FocusBorder else SearchBarDefaults.InputBorder,
                shape = SearchBarDefaults.Shape
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = if (isFocused) SearchBarDefaults.IconActive else SearchBarDefaults.IconInactive,
                modifier = Modifier.size(SearchBarDefaults.SearchIconSize)
            )
            Spacer(modifier = Modifier.width(6.dp))
        }

        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (isEmpty) {
                Text(
                    text = placeholder,
                    color = SearchBarDefaults.PlaceholderColor,
                    fontSize = SearchBarDefaults.TextSize,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            textField(Modifier.fillMaxWidth())
        }

        if (showClearButton && !isEmpty) {
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(SearchBarDefaults.ClearButtonSize)
            ) {
                Icon(
                    imageVector = CrestIcons.Close,
                    contentDescription = "Clear search",
                    tint = SearchBarDefaults.IconInactive,
                    modifier = Modifier.size(SearchBarDefaults.ClearIconSize)
                )
            }
        }

        if (trailingActions != null) {
            trailingActions()
        }
    }
}
