package com.crestide.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.settings.SettingDefinition
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.PatternListSetting

/**
 * VS Code-styled square checkbox for boolean settings.
 */
@Composable
internal fun BooleanSettingControl(
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onCheckedChange(!isChecked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .background(
                    if (isChecked) SettingsTokens.FocusBorder else SettingsTokens.InputBg,
                    RoundedCornerShape(2.dp)
                )
                .border(
                    width = 1.dp,
                    color = if (isChecked) SettingsTokens.FocusBorder else SettingsTokens.InputBorder,
                    shape = RoundedCornerShape(2.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isChecked) {
                Icon(
                    imageVector = CrestIcons.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Text(
            text = if (isChecked) "Enabled" else "Disabled",
            color = if (isChecked) SettingsTokens.Foreground else SettingsTokens.Description,
            fontSize = 13.sp
        )
    }
}

/**
 * In-place anchored SelectBox dropdown for enum settings.
 */
@Composable
internal fun EnumSelectBox(
    currentValue: String,
    options: List<String>,
    onOptionSelected: (String) -> Unit
) {
    var isDropdownExpanded by remember { mutableStateOf(false) }

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .background(SettingsTokens.InputBg, RoundedCornerShape(2.dp))
                .border(
                    width = 1.dp,
                    color = if (isDropdownExpanded) SettingsTokens.FocusBorder else SettingsTokens.InputBorder,
                    shape = RoundedCornerShape(2.dp)
                )
                .clickable { isDropdownExpanded = !isDropdownExpanded }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = currentValue,
                color = SettingsTokens.Foreground,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Icon(
                imageVector = CrestIcons.ChevronDown,
                contentDescription = "Dropdown",
                tint = if (isDropdownExpanded) SettingsTokens.FocusBorder else SettingsTokens.Description,
                modifier = Modifier.size(18.dp)
            )
        }

        ContextMenu(
            expanded = isDropdownExpanded,
            onDismissRequest = { isDropdownExpanded = false }
        ) {
            options.forEach { opt ->
                ContextMenuItem(
                    text = opt,
                    isChecked = opt == currentValue,
                    onClick = {
                        onOptionSelected(opt)
                        isDropdownExpanded = false
                    }
                )
            }
        }
    }
}

/**
 * Number input with increment/decrement stepper buttons.
 */
@Composable
internal fun NumberStepper(
    definition: SettingDefinition,
    currentNum: Int,
    onValueChange: (Int) -> Unit
) {
    val min = definition.min ?: 0
    val max = definition.max ?: 99999
    val step = if (definition.key.contains("Delay")) 500 else 1

    var isEditing by remember { mutableStateOf(false) }
    var textInput by remember(currentNum) { mutableStateOf(currentNum.toString()) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .width(140.dp)
                .height(32.dp)
                .background(SettingsTokens.InputBg, RoundedCornerShape(2.dp))
                .border(
                    width = 1.dp,
                    color = if (isEditing) SettingsTokens.FocusBorder else SettingsTokens.InputBorder,
                    shape = RoundedCornerShape(2.dp)
                )
                .padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicTextField(
                value = textInput,
                onValueChange = { newVal ->
                    textInput = newVal
                    val parsed = newVal.toIntOrNull()
                    if (parsed != null && parsed in min..max) {
                        onValueChange(parsed)
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { isEditing = it.isFocused },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                textStyle = TextStyle(
                    color = SettingsTokens.HeaderForeground,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace
                ),
                cursorBrush = SolidColor(SettingsTokens.FocusBorder)
            )

            IconButton(
                onClick = {
                    if (currentNum - step >= min) onValueChange(currentNum - step)
                },
                enabled = currentNum > min,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.Dash,
                    contentDescription = "Decrease",
                    tint = if (currentNum > min) SettingsTokens.Foreground else SettingsTokens.Description,
                    modifier = Modifier.size(12.dp)
                )
            }

            IconButton(
                onClick = {
                    if (currentNum + step <= max) onValueChange(currentNum + step)
                },
                enabled = currentNum < max,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.Plus,
                    contentDescription = "Increase",
                    tint = if (currentNum < max) SettingsTokens.Foreground else SettingsTokens.Description,
                    modifier = Modifier.size(12.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Text(
            text = if (definition.key.contains("Delay")) "ms" else if (definition.key.contains("FontSize")) "px" else "",
            color = SettingsTokens.Description,
            fontSize = 12.sp
        )
    }
}

/**
 * Single-line text field for string settings.
 */
@Composable
internal fun StringSettingField(
    value: String,
    onValueChange: (String) -> Unit
) {
    var isTextFocused by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .background(SettingsTokens.InputBg, RoundedCornerShape(2.dp))
            .border(
                width = 1.dp,
                color = if (isTextFocused) SettingsTokens.FocusBorder else SettingsTokens.InputBorder,
                shape = RoundedCornerShape(2.dp)
            )
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { isTextFocused = it.isFocused },
            singleLine = true,
            textStyle = TextStyle(
                color = SettingsTokens.HeaderForeground,
                fontSize = 13.sp
            ),
            cursorBrush = SolidColor(SettingsTokens.FocusBorder)
        )
    }
}

/**
 * Editable glob pattern list wrapper for pattern map settings.
 */
@Composable
internal fun PatternMapField(
    patternMap: Map<String, Boolean>,
    onValueChange: (Map<String, Boolean>) -> Unit
) {
    PatternListSetting(
        patterns = patternMap,
        onTogglePattern = { pattern, enabled ->
            val updated = patternMap.toMutableMap()
            updated[pattern] = enabled
            onValueChange(updated)
        },
        onAddPattern = { pattern ->
            val updated = patternMap.toMutableMap()
            updated[pattern] = true
            onValueChange(updated)
        },
        onRemovePattern = { pattern ->
            val updated = patternMap.toMutableMap()
            updated.remove(pattern)
            onValueChange(updated)
        }
    )
}
