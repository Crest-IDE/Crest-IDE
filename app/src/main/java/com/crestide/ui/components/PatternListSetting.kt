package com.crestide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import com.crestide.icons.CrestIcons
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.ui.theme.LocalCrestColors

/**
 * VS Code Pattern List Widget for files.exclude and search.exclude settings.
 * Renders an editable key-value list of glob patterns with:
 * - Checkbox to enable/disable specific patterns
 * - Delete button to remove pattern
 * - Inline "Add Pattern" input row
 */
@Composable
fun PatternListSetting(
    patterns: Map<String, Boolean>,
    onTogglePattern: (pattern: String, enabled: Boolean) -> Unit,
    onAddPattern: (pattern: String) -> Unit,
    onRemovePattern: (pattern: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current
    var isAdding by remember { mutableStateOf(false) }
    var newPatternText by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // List of existing patterns
        patterns.forEach { (pattern, enabled) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .background(colors.surface, RoundedCornerShape(3.dp))
                    .border(1.dp, colors.widgetBorder, RoundedCornerShape(3.dp))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Checkbox to toggle enabled/disabled
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .background(if (enabled) colors.focusBorder else colors.background, RoundedCornerShape(2.dp))
                        .border(1.dp, if (enabled) colors.focusBorder else colors.widgetBorder, RoundedCornerShape(2.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            onTogglePattern(pattern, !enabled)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (enabled) {
                        Icon(
                            imageVector = CrestIcons.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                // Pattern text
                Text(
                    text = pattern,
                    color = if (enabled) colors.textActive else colors.textPrimary,
                    fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f)
                )

                // Remove button
                IconButton(
                    onClick = { onRemovePattern(pattern) },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Close,
                        contentDescription = "Remove pattern",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        // Inline Add Pattern Input or Add Button
        if (isAdding) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .background(colors.surface, RoundedCornerShape(3.dp))
                    .border(1.dp, colors.focusBorder, RoundedCornerShape(3.dp))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = newPatternText,
                    onValueChange = { newPatternText = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = TextStyle(
                        color = colors.textActive,
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    cursorBrush = SolidColor(colors.focusBorder),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        val trimmed = newPatternText.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddPattern(trimmed)
                            newPatternText = ""
                            isAdding = false
                        }
                    })
                )

                IconButton(
                    onClick = {
                        val trimmed = newPatternText.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddPattern(trimmed)
                            newPatternText = ""
                            isAdding = false
                        }
                    },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Check,
                        contentDescription = "Confirm",
                        tint = colors.focusBorder,
                        modifier = Modifier.size(16.dp)
                    )
                }

                IconButton(
                    onClick = {
                        newPatternText = ""
                        isAdding = false
                    },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Close,
                        contentDescription = "Cancel",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        } else {
            // "+ Add Pattern" Button: primary action (VS Code's settings list
            // add button is a primary Button, not secondary), following the
            // same primary token convention as ModalDialog's DialogActionButton:
            // button.background -> accentPrimary, hover -> pressed, white text.
            val addInteractionSource = remember { MutableInteractionSource() }
            val isAddPressed by addInteractionSource.collectIsPressedAsState()
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (isAddPressed) colors.accentPrimaryPressed else colors.accentPrimary)
                    .border(1.dp, Color.Transparent, RoundedCornerShape(3.dp))
                    .clickable(
                        interactionSource = addInteractionSource,
                        indication = null
                    ) { isAdding = true }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = CrestIcons.Plus,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Add Pattern",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }
            }
        }
    }
}
