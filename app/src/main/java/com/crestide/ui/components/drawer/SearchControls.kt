package com.crestide.ui.components.drawer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.SearchBarDefaults
import com.crestide.ui.theme.LocalCrestColors

@Composable
internal fun SearchHeaderBar(
    canRefresh: Boolean,
    canClear: Boolean,
    hasResults: Boolean,
    allCollapsed: Boolean,
    showDetails: Boolean,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onToggleCollapseAll: () -> Unit,
    onToggleDetails: () -> Unit
) {
    val colors = LocalCrestColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "SEARCH",
            color = colors.sideBarTitle,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HeaderActionIcon(
                icon = CrestIcons.Refresh,
                contentDescription = "Refresh Search",
                enabled = canRefresh,
                onClick = onRefresh
            )
            HeaderActionIcon(
                icon = CrestIcons.ClearAll,
                contentDescription = "Clear Search Results",
                enabled = canClear,
                onClick = onClear
            )
            HeaderActionIcon(
                icon = if (allCollapsed) CrestIcons.ChevronUpDown else CrestIcons.CollapseAll,
                contentDescription = if (allCollapsed) "Expand All" else "Collapse All",
                enabled = hasResults,
                onClick = onToggleCollapseAll
            )
            IconButton(
                onClick = onToggleDetails,
                modifier = Modifier.size(22.dp)
            ) {
                Icon(
                    imageVector = CrestIcons.Ellipsis,
                    contentDescription = "Toggle Search Details",
                    tint = if (showDetails) colors.focusBorder else colors.textSecondary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun HeaderActionIcon(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalCrestColors.current
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(22.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) colors.textPrimary else colors.textSecondary.copy(alpha = 0.35f),
            modifier = Modifier.size(15.dp)
        )
    }
}

@Composable
internal fun SearchOptionsRow(
    caseSensitive: Boolean,
    wholeWord: Boolean,
    useRegex: Boolean,
    onToggleCaseSensitive: () -> Unit,
    onToggleWholeWord: () -> Unit,
    onToggleUseRegex: () -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SearchOptionToggle(
            icon = CrestIcons.CaseSensitive,
            contentDescription = "Match Case",
            checked = caseSensitive,
            onToggle = onToggleCaseSensitive
        )
        SearchOptionToggle(
            icon = CrestIcons.WholeWord,
            contentDescription = "Match Whole Word",
            checked = wholeWord,
            onToggle = onToggleWholeWord
        )
        SearchOptionToggle(
            icon = CrestIcons.Regex,
            contentDescription = "Use Regular Expression",
            checked = useRegex,
            onToggle = onToggleUseRegex
        )
    }
}

@Composable
private fun SearchOptionToggle(
    icon: ImageVector,
    contentDescription: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    val colors = LocalCrestColors.current
    val shape = RoundedCornerShape(2.dp)
    val activeBg = if (colors.isDark) colors.selectionBg.copy(alpha = 0.7f) else colors.focusBorder.copy(alpha = 0.18f)
    val activeTint = if (colors.isDark) colors.textActive else colors.focusBorder

    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(shape)
            .background(if (checked) activeBg else Color.Transparent, shape)
            .border(
                width = 1.dp,
                color = if (checked) colors.focusBorder else Color.Transparent,
                shape = shape
            )
            .clickable(onClick = onToggle),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (checked) activeTint else colors.textSecondary,
            modifier = Modifier.size(14.dp)
        )
    }
}

@Composable
internal fun SearchRegexErrorBanner(errorMessage: String) {
    val colors = LocalCrestColors.current
    val shape = RoundedCornerShape(2.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .background(colors.errorTooltipBg, shape)
            .border(1.dp, colors.errorBorder, shape)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = errorMessage,
            color = colors.accentRed,
            fontSize = 11.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun SearchDetailsSection(
    visible: Boolean,
    filesToInclude: String,
    onFilesToIncludeChange: (String) -> Unit,
    filesToExclude: String,
    onFilesToExcludeChange: (String) -> Unit,
    useExcludeSettings: Boolean,
    onToggleUseExcludeSettings: () -> Unit
) {
    val colors = LocalCrestColors.current

    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SearchGlobField(
                label = "files to include",
                value = filesToInclude,
                onValueChange = onFilesToIncludeChange
            )
            SearchGlobField(
                label = "files to exclude",
                value = filesToExclude,
                onValueChange = onFilesToExcludeChange,
                trailingAction = {
                    IconButton(
                        onClick = onToggleUseExcludeSettings,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = CrestIcons.Filter,
                            contentDescription = "Use Exclude Settings and Ignore Files",
                            tint = if (useExcludeSettings) colors.focusBorder else colors.textSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun SearchGlobField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    trailingAction: (@Composable RowScope.() -> Unit)? = null
) {
    val colors = LocalCrestColors.current
    var isFocused by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 11.sp
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .background(colors.inputBg, SearchBarDefaults.Shape)
                .border(
                    width = 1.dp,
                    color = if (isFocused) colors.focusBorder else colors.inputBorder,
                    shape = SearchBarDefaults.Shape
                )
                .padding(start = 6.dp, end = if (trailingAction != null) 2.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { isFocused = it.isFocused },
                singleLine = true,
                textStyle = TextStyle(color = colors.textActive, fontSize = 11.5.sp),
                cursorBrush = SolidColor(colors.focusBorder)
            )
            if (trailingAction != null) {
                trailingAction()
            }
        }
    }
}
