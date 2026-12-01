package com.crestide.ui.components.settings

import androidx.compose.ui.graphics.Color

// =============================================================================
// VS CODE THEME TOKENS (Direct 1:1 match with VS Code Preferences Editor)
// =============================================================================
internal object SettingsTokens {
    val Bg = Color(0xFF1E1E1E)                   // editor.background
    val HeaderBg = Color(0xFF252526)             // titlebar / sideBar.background
    val InputBg = Color(0xFF313131)              // settings.textInputBackground
    val InputBorder = Color(0xFF3C3C3C)          // settings.textInputBorder
    val FocusBorder = Color(0xFF007ACC)          // focusBorder
    val ModifiedIndicator = Color(0xFF007ACC)    // settings.modifiedItemIndicator
    val Foreground = Color(0xFFCCCCCC)           // editor.foreground
    val HeaderForeground = Color(0xFFE7E7E7)     // settings.headerForeground
    val Description = Color(0xFF9D9D9D)          // descriptionForeground
    val RowDivider = Color(0xFF282828)           // settings.rowBorder
    val BadgeFg = Color(0xFF858585)              // badge.foreground
}
