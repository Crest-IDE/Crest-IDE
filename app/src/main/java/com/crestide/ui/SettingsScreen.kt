package com.crestide.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.contributions.RegisteredTheme
import com.crestide.core.settings.SettingsManager
import com.crestide.ui.components.ModalDialog
import com.crestide.ui.components.settings.SettingRow
import com.crestide.ui.components.settings.SettingsSearchBar
import com.crestide.ui.components.settings.SettingsTopBar
import com.crestide.ui.theme.LocalCrestColors
import kotlin.math.abs

/**
 * VS Code-style Settings screen for Crest-IDE:
 * - Search bar with `@modified` filter widget and clear action
 * - In-place anchored SelectBox ContextMenu for enum settings
 * - Grouped category list with modified indicator strip
 * - Opens `settings.json` directly in Mythic Editor via `onOpenJson`
 */
@Composable
fun SettingsScreen(
    settingsManager: SettingsManager,
    availableThemes: List<RegisteredTheme> = emptyList(),
    onClose: () -> Unit,
    onOpenJson: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Only dismiss IME on explicit user drag; ignore programmatic BringIntoView scrolls
                // triggered when imePadding() shrinks the list around a newly focused field.
                if (source == NestedScrollSource.Drag &&
                    (abs(available.y) > 4f || abs(available.x) > 4f)
                ) {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                }
                return Offset.Zero
            }
        }
    }

    BackHandler { onClose() }

    val settingsState by settingsManager.settingsState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    var showResetAllConfirm by remember { mutableStateOf(false) }

    val isModifiedFilter = searchQuery.contains("@modified", ignoreCase = true)
    val cleanQuery = searchQuery.replace("@modified", "", ignoreCase = true).trim()

    val groupedSettings = remember(cleanQuery, isModifiedFilter, settingsState) {
        SettingsManager.SCHEMA.filter { def ->
            val matchesModified = !isModifiedFilter || settingsManager.isModified(def.key)
            val matchesSearch = cleanQuery.isEmpty() ||
                def.title.contains(cleanQuery, ignoreCase = true) ||
                def.key.contains(cleanQuery, ignoreCase = true) ||
                def.category.contains(cleanQuery, ignoreCase = true) ||
                def.description.contains(cleanQuery, ignoreCase = true)
            matchesModified && matchesSearch
        }.groupBy { it.category }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .navigationBarsPadding()
            .imePadding()
            .nestedScroll(nestedScrollConnection)
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                })
            }
    ) {
        SettingsTopBar(
            onClose = onClose,
            onOpenJson = onOpenJson,
            onShowModifiedOnly = { searchQuery = "@modified" },
            onRequestResetAll = { showResetAllConfirm = true }
        )

        SettingsSearchBar(
            searchQuery = searchQuery,
            onQueryChange = { searchQuery = it },
            onDismissKeyboard = {
                focusManager.clearFocus()
                keyboardController?.hide()
            }
        )

        if (groupedSettings.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp)
                    .pointerInput(Unit) {
                        detectDragGestures { _, _ ->
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isModifiedFilter)
                        "No settings have been modified from defaults."
                    else
                        "No settings found matching '$searchQuery'.",
                    color = colors.textMuted,
                    fontSize = 13.sp
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize()
            ) {
                groupedSettings.forEach { (category, settingsList) ->
                    item(key = "header_$category") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.background)
                                .padding(start = 14.dp, end = 14.dp, top = 18.dp, bottom = 6.dp)
                        ) {
                            Text(
                                text = category,
                                color = colors.headerForeground,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    items(settingsList, key = { it.key }) { def ->
                        val isModified = settingsManager.isModified(def.key)
                        val currentValue = settingsState[def.key] ?: def.defaultValue

                        SettingRow(
                            definition = def,
                            currentValue = currentValue,
                            isModified = isModified,
                            availableThemes = availableThemes,
                            onValueChange = { newVal -> settingsManager.set(def.key, newVal) },
                            onReset = { settingsManager.reset(def.key) }
                        )
                    }
                }
            }
        }
    }

    if (showResetAllConfirm) {
        ModalDialog(
            title = "Reset all settings?",
            message = "This will restore all configuration in settings.json to their default values.",
            confirmButtonText = "Reset All",
            dismissButtonText = "Cancel",
            isDestructive = true,
            onConfirm = {
                settingsManager.resetAll()
                showResetAllConfirm = false
                Toast.makeText(context, "All settings restored to defaults", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showResetAllConfirm = false },
            onDismissRequest = { showResetAllConfirm = false }
        )
    }
}
