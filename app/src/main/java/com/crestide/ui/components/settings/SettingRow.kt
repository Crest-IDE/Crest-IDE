package com.crestide.ui.components.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.platform.ClipboardHelper
import com.crestide.core.extensions.contributions.RegisteredTheme
import com.crestide.core.settings.SettingDefinition
import com.crestide.core.settings.SettingType
import com.crestide.core.settings.SettingsManager
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ContextMenu
import com.crestide.ui.components.ContextMenuItem
import com.crestide.ui.components.ContextMenuSeparator
import com.crestide.ui.components.menuTriggerHighlight
import com.crestide.ui.theme.LocalCrestColors

/**
 * Individual VS Code-style setting item row with modified indicator, context menu, and control.
 */
@OptIn(ExperimentalTextApi::class)
@Composable
internal fun SettingRow(
    definition: SettingDefinition,
    currentValue: Any,
    isModified: Boolean,
    availableThemes: List<RegisteredTheme> = emptyList(),
    onValueChange: (Any) -> Unit,
    onReset: () -> Unit
) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    var showActionMenu by remember { mutableStateOf(false) }

    // Styles mirror the title/key Text parameters below; used only to measure
    // their natural single-line widths for the header allocation. Measuring
    // with the current density makes the widths respect fontScale. Merging
    // LocalTextStyle mirrors how Material3 Text resolves its effective style
    // (explicit parameters win, unset ones inherit e.g. letterSpacing), so
    // measured widths match rendered widths. Measurement-side only: the
    // rendered Text calls below are unchanged.
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val localTextStyle = LocalTextStyle.current
    val titleTextStyle = localTextStyle.merge(
        TextStyle(
            color = colors.headerForeground,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    )
    val keyTextStyle = localTextStyle.merge(
        TextStyle(
            color = colors.textSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp
        )
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(64.dp)
                    .background(if (isModified) colors.accentPrimary else Color.Transparent)
            )

            Spacer(modifier = Modifier.width(11.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 14.dp)
            ) {
                // Allocate the header width explicitly (Layer 2 contract):
                // reserve the 24.dp button and two 8.dp gaps first, then let
                // the title use its natural width while guaranteeing the key
                // a 35% visibility floor. The spacer below is the only
                // weighted child in this row, so it absorbs all surplus
                // (always >= the 8.dp minimum gap) and keeps the button
                // pinned to the row's end edge at any width/fontScale.
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val titleNaturalWidth = with(density) {
                        textMeasurer.measure(
                            text = AnnotatedString(definition.title),
                            style = titleTextStyle,
                            overflow = TextOverflow.Clip,
                            softWrap = false,
                            maxLines = 1
                        ).size.width.toDp()
                    }
                    val keyNaturalWidth = with(density) {
                        textMeasurer.measure(
                            text = AnnotatedString(definition.key),
                            style = keyTextStyle,
                            overflow = TextOverflow.Clip,
                            softWrap = false,
                            maxLines = 1
                        ).size.width.toDp()
                    }

                    val textBudget = (maxWidth - 24.dp - 8.dp - 8.dp).coerceAtLeast(0.dp)
                    val keyFloorWidth = minOf(keyNaturalWidth, textBudget * 0.35f)
                    val titleAllocWidth =
                        minOf(titleNaturalWidth, (textBudget - keyFloorWidth).coerceAtLeast(0.dp))
                    val keyAllocWidth =
                        minOf(keyNaturalWidth, (textBudget - titleAllocWidth).coerceAtLeast(0.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = definition.title,
                            color = colors.headerForeground,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = titleAllocWidth)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        Text(
                            text = definition.key,
                            color = colors.textSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = keyAllocWidth)
                        )

                        Spacer(modifier = Modifier.weight(1f))

                        Box {
                            IconButton(
                                onClick = { showActionMenu = true },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = if (isModified) CrestIcons.RotateCcw else CrestIcons.Ellipsis,
                                    contentDescription = if (isModified) "Reset Setting" else "More",
                                    tint = when {
                                        isModified -> colors.accentPrimary
                                        showActionMenu -> colors.textActive
                                        else -> colors.textSecondary
                                    },
                                    modifier = Modifier
                                        .menuTriggerHighlight(showActionMenu)
                                        .size(15.dp)
                                )
                            }

                            ContextMenu(
                                expanded = showActionMenu,
                                onDismissRequest = { showActionMenu = false }
                            ) {
                                if (isModified) {
                                    ContextMenuItem(
                                        text = "Reset Setting",
                                        icon = CrestIcons.RotateCcw,
                                        onClick = {
                                            showActionMenu = false
                                            onReset()
                                        }
                                    )
                                    ContextMenuSeparator()
                                }
                                ContextMenuItem(
                                    text = "Copy Setting ID",
                                    icon = CrestIcons.Copy,
                                    onClick = {
                                        showActionMenu = false
                                        ClipboardHelper.copyText(context, definition.key, "setting-id")
                                        Toast.makeText(context, "Copied: ${definition.key}", Toast.LENGTH_SHORT).show()
                                    }
                                )
                                ContextMenuItem(
                                    text = "Copy as JSON",
                                    icon = CrestIcons.Code,
                                    onClick = {
                                        showActionMenu = false
                                        val jsonSnippet = "\"${definition.key}\": ${if (currentValue is String) "\"$currentValue\"" else currentValue}"
                                        ClipboardHelper.copyText(context, jsonSnippet, "setting-json")
                                        Toast.makeText(context, "Copied JSON snippet", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(3.dp))

                Text(
                    text = definition.description,
                    color = colors.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )

                Spacer(modifier = Modifier.height(8.dp))

                when (definition.type) {
                    SettingType.BOOLEAN -> BooleanSettingControl(
                        isChecked = currentValue as? Boolean ?: false,
                        onCheckedChange = onValueChange
                    )
                    SettingType.ENUM -> {
                        val isThemeSetting = definition.key == SettingsManager.KEY_EDITOR_THEME &&
                            availableThemes.isNotEmpty()
                        EnumSelectBox(
                            currentValue = currentValue.toString(),
                            options = if (isThemeSetting) {
                                availableThemes.map { it.id }
                            } else {
                                definition.options
                            },
                            optionLabels = if (isThemeSetting) {
                                availableThemes.associate { it.id to it.label }
                            } else {
                                emptyMap()
                            },
                            onOptionSelected = onValueChange
                        )
                    }
                    SettingType.INT -> NumberStepper(
                        definition = definition,
                        currentNum = (currentValue as? Number)?.toInt() ?: (definition.defaultValue as Int),
                        onValueChange = onValueChange
                    )
                    SettingType.STRING -> StringSettingField(
                        value = currentValue.toString(),
                        onValueChange = onValueChange
                    )
                    SettingType.PATTERN_MAP -> {
                        @Suppress("UNCHECKED_CAST")
                        val patternMap = (currentValue as? Map<String, Boolean>) ?: emptyMap()
                        PatternMapField(
                            patternMap = patternMap,
                            onValueChange = onValueChange
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.rowDivider, thickness = 1.dp)
    }
}
