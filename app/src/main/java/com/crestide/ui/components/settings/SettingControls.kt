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
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.settings.SettingDefinition
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.PatternListSetting
import com.crestide.ui.theme.LocalCrestColors

/**
 * VS Code-styled square checkbox for boolean settings.
 */
@Composable
internal fun BooleanSettingControl(
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = LocalCrestColors.current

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
                    if (isChecked) colors.focusBorder else colors.inputBg,
                    RoundedCornerShape(2.dp)
                )
                .border(
                    width = 1.dp,
                    color = if (isChecked) colors.focusBorder else colors.inputBorder,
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
            color = if (isChecked) colors.textPrimary else colors.textMuted,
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
    optionLabels: Map<String, String> = emptyMap(),
    onOptionSelected: (String) -> Unit
) {
    val colors = LocalCrestColors.current
    val density = LocalDensity.current
    var isDropdownExpanded by remember { mutableStateOf(false) }
    var anchorWidth by remember { mutableStateOf(0.dp) }

    val controlShape = RoundedCornerShape(4.dp)

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .onGloballyPositioned { coords ->
                    anchorWidth = with(density) { coords.size.width.toDp() }
                }
                .clip(controlShape)
                .background(colors.surface, controlShape)
                .border(
                    width = 1.dp,
                    color = if (isDropdownExpanded) colors.focusBorder else colors.border,
                    shape = controlShape
                )
                .clickable { isDropdownExpanded = !isDropdownExpanded }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = optionLabels[currentValue] ?: currentValue,
                color = colors.textPrimary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Icon(
                imageVector = CrestIcons.ChevronDown,
                contentDescription = "Dropdown",
                tint = if (isDropdownExpanded) colors.focusBorder else colors.textMuted,
                modifier = Modifier.size(18.dp)
            )
        }

        ContextMenu(
            expanded = isDropdownExpanded,
            onDismissRequest = { isDropdownExpanded = false },
            fixedWidth = anchorWidth.takeIf { it > 0.dp }
        ) {
            options.forEach { opt ->
                ContextMenuItem(
                    text = optionLabels[opt] ?: opt,
                    isChecked = opt == currentValue,
                    showCheckOnRight = true,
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
 * Zed-styled segmented number stepper: `[ - | value | + ]`.
 * Matches Zed's `NumberField` with left-rounded decrement button, top/bottom-bordered
 * centered numeric field (full focus border when active), and right-rounded increment button.
 */
@Composable
internal fun NumberStepper(
    definition: SettingDefinition,
    currentNum: Int,
    onValueChange: (Int) -> Unit
) {
    val colors = LocalCrestColors.current
    val min = definition.min ?: 0
    val max = definition.max ?: 99999
    val step = if (definition.key.contains("Delay")) 500 else 1

    var isEditing by remember { mutableStateOf(false) }
    var textInput by remember(currentNum) { mutableStateOf(currentNum.toString()) }

    val stepperHeight = 30.dp
    val borderColor = colors.border

    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.height(stepperHeight),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Decrement (-) button — rounded left corners
            StepperSegmentButton(
                icon = CrestIcons.Dash,
                contentDescription = "Decrease",
                enabled = currentNum > min,
                shape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp),
                bgColor = colors.surface,
                borderColor = borderColor,
                iconTint = if (currentNum > min) colors.textPrimary else colors.textMuted,
                onClick = {
                    val next = (currentNum - step).coerceAtLeast(min)
                    if (next != currentNum) onValueChange(next)
                }
            )

            // Center numeric field — top & bottom borders (full focus border when editing)
            Box(
                modifier = Modifier
                    .widthIn(min = 64.dp, max = 96.dp)
                    .fillMaxHeight()
                    .background(colors.surface)
                    .then(
                        if (isEditing) {
                            Modifier.border(1.dp, colors.focusBorder)
                        } else {
                            Modifier.drawBehind {
                                val stroke = 1.dp.toPx()
                                val yTop = stroke / 2f
                                val yBottom = size.height - stroke / 2f
                                drawLine(borderColor, Offset(0f, yTop), Offset(size.width, yTop), stroke)
                                drawLine(borderColor, Offset(0f, yBottom), Offset(size.width, yBottom), stroke)
                            }
                        }
                    )
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center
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
                        .fillMaxWidth()
                        .onFocusChanged { focusState ->
                            isEditing = focusState.isFocused
                            if (!focusState.isFocused) {
                                val parsed = textInput.toIntOrNull()
                                if (parsed != null) {
                                    val clamped = parsed.coerceIn(min, max)
                                    textInput = clamped.toString()
                                    if (clamped != currentNum) onValueChange(clamped)
                                } else {
                                    textInput = currentNum.toString()
                                }
                            }
                        },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.Center
                    ),
                    cursorBrush = SolidColor(colors.focusBorder)
                )
            }

            // Increment (+) button — rounded right corners
            StepperSegmentButton(
                icon = CrestIcons.Plus,
                contentDescription = "Increase",
                enabled = currentNum < max,
                shape = RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp),
                bgColor = colors.surface,
                borderColor = borderColor,
                iconTint = if (currentNum < max) colors.textPrimary else colors.textMuted,
                onClick = {
                    val next = (currentNum + step).coerceAtMost(max)
                    if (next != currentNum) onValueChange(next)
                }
            )
        }

        val unit = when {
            definition.key.contains("Delay") -> "ms"
            definition.key.contains("FontSize") -> "px"
            else -> ""
        }
        if (unit.isNotEmpty()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = unit,
                color = colors.textMuted,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun StepperSegmentButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    shape: Shape,
    bgColor: Color,
    borderColor: Color,
    iconTint: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(shape)
            .background(bgColor, shape)
            .border(1.dp, borderColor, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier.size(13.dp)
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
    val colors = LocalCrestColors.current
    var isTextFocused by remember { mutableStateOf(false) }

    val controlShape = RoundedCornerShape(4.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(controlShape)
            .background(colors.surface, controlShape)
            .border(
                width = 1.dp,
                color = if (isTextFocused) colors.focusBorder else colors.border,
                shape = controlShape
            )
            .padding(horizontal = 10.dp),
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
                color = colors.headerForeground,
                fontSize = 13.sp
            ),
            cursorBrush = SolidColor(colors.focusBorder)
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
