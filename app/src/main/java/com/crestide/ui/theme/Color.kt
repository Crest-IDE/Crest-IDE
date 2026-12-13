package com.crestide.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Unified semantic color palette for Crest IDE.
 * All UI components read these tokens via [LocalCrestColors] so that extension-provided
 * VS Code-compatible themes can re-skin the entire IDE reactively at runtime.
 */
@Immutable
data class CrestColors(
    val isDark: Boolean = true,

    // Core surfaces & backgrounds
    val background: Color = Color(0xFF1E1E1E),           // editor.background
    val surface: Color = Color(0xFF252526),              // sideBar.background / editorWidget.background
    val surfaceHeader: Color = Color(0xFF2D2D2D),        // titleBar.activeBackground / tab.inactiveBackground
    val activityBarBg: Color = Color(0xFF181818),        // activityBar.background
    val sectionHeaderBg: Color = Color(0x33808080),      // sideBarSectionHeader.background
    val tabActiveBg: Color = Color(0xFF1E1E1E),          // tab.activeBackground
    val tabInactiveBg: Color = Color(0xFF2D2D2D),        // tab.inactiveBackground

    // Borders & dividers
    val border: Color = Color(0xFF333333),               // panel.border
    val tabBorder: Color = Color(0xFF252526),            // tab.border / tab.divider
    val editorGroupBorder: Color = Color(0xFF444444),    // editorGroup.border
    val sashHoverBorder: Color = Color(0xFF007ACC),      // sash.hoverBorder (drag feedback only)
    val widgetBorder: Color = Color(0xFF383838),         // editorWidget.border
    val rowDivider: Color = Color(0xFF282828),           // settings.rowBorder
    val sideBarBorder: Color = Color(0xFF1E1E1E),        // sideBar.border
    val treeIndentGuide: Color = Color(0xFF6E6E6E),      // tree.indentGuidesStroke

    // Inputs & command center
    val inputBg: Color = Color(0xFF313131),              // input.background / settings.textInputBackground
    val inputBorder: Color = Color(0xFF3C3C3C),          // input.border / settings.textInputBorder
    val focusBorder: Color = Color(0xFF007ACC),          // focusBorder
    val topBarInputBg: Color = Color(0xFF2E2E2E),        // commandCenter.background
    val topBarInputBorder: Color = Color(0xFF555555),    // commandCenter.border

    // Text & foregrounds
    val textPrimary: Color = Color(0xFFCCCCCC),          // editor.foreground
    val textSecondary: Color = Color(0xFF858585),        // activityBar.inactiveForeground / badge.foreground
    val textMuted: Color = Color(0xFF9D9D9D),            // descriptionForeground
    val textActive: Color = Color(0xFFFFFFFF),           // activityBar.foreground / active foreground
    val headerForeground: Color = Color(0xFFE7E7E7),     // settings.headerForeground
    val sideBarTitle: Color = Color(0xFFBBBBBB),         // sideBarTitle.foreground

    // Accents & semantic status
    val accentPrimary: Color = Color(0xFF007ACC),        // statusBar.background / button.background
    val accentPrimaryPressed: Color = Color(0xFF0062A3), // button.hoverBackground
    val accentBlue: Color = Color(0xFF3794FF),           // textLink.foreground / list.highlightForeground
    val accentGreen: Color = Color(0xFF4EC9B0),          // terminal.ansiGreen / active status
    val accentYellow: Color = Color(0xFFDCDCAA),         // warning / ready status
    val accentOrange: Color = Color(0xFFE2C08D),         // gitDecoration.modifiedResourceForeground
    val accentRed: Color = Color(0xFFF14C4C),            // errorForeground
    val accentRedPressed: Color = Color(0xFFD03A3A),

    // Terminal (integrated panel + editor-tab terminals share these tokens;
    // mapped onto the terminal emulator by TerminalThemeColors)
    val terminalBackground: Color = Color(0xFF1E1E1E),    // terminal.background
    val terminalForeground: Color = Color(0xFFCCCCCC),    // terminal.foreground
    val terminalCursor: Color = Color(0xFFAEAFAD),        // terminalCursor.foreground
    val ansiBlack: Color = Color(0xFF000000),             // terminal.ansiBlack
    val ansiRed: Color = Color(0xFFCD3131),               // terminal.ansiRed
    val ansiGreen: Color = Color(0xFF4EC9B0),             // terminal.ansiGreen (== accentGreen)
    val ansiYellow: Color = Color(0xFFDCDCAA),            // terminal.ansiYellow (== accentYellow)
    val ansiBlue: Color = Color(0xFF2472C8),              // terminal.ansiBlue
    val ansiMagenta: Color = Color(0xFFBC3FBC),           // terminal.ansiMagenta
    val ansiCyan: Color = Color(0xFF11A8CD),              // terminal.ansiCyan
    val ansiWhite: Color = Color(0xFFE5E5E5),             // terminal.ansiWhite
    val ansiBrightBlack: Color = Color(0xFF666666),       // terminal.ansiBrightBlack
    val ansiBrightRed: Color = Color(0xFFF14C4C),         // terminal.ansiBrightRed
    val ansiBrightGreen: Color = Color(0xFF23D18B),       // terminal.ansiBrightGreen
    val ansiBrightYellow: Color = Color(0xFFF5F543),      // terminal.ansiBrightYellow
    val ansiBrightBlue: Color = Color(0xFF3B8EEA),        // terminal.ansiBrightBlue
    val ansiBrightMagenta: Color = Color(0xFFD670D6),     // terminal.ansiBrightMagenta
    val ansiBrightCyan: Color = Color(0xFF29B8DB),        // terminal.ansiBrightCyan
    val ansiBrightWhite: Color = Color(0xFFFFFFFF),       // terminal.ansiBrightWhite

    // Lists, buttons & validation
    val selectionBg: Color = Color(0xFF04395E),          // list.activeSelectionBackground
    val hoverBg: Color = Color(0xFF2A2D2E),              // list.hoverBackground
    val buttonSecondaryBg: Color = Color(0xFF333333),    // button.secondaryBackground
    val buttonSecondaryBorder: Color = Color(0xFF444444),
    val buttonSecondaryPressed: Color = Color(0xFF3D3D3D),
    val errorBorder: Color = Color(0xFFBE1100),          // inputValidation.errorBorder
    val errorTooltipBg: Color = Color(0xFF5A1D1D)        // inputValidation.errorBackground
) {
    companion object {
        /**
         * Builds a [CrestColors] instance from a VS Code theme `"colors"` map.
         * Unspecified keys fall back cleanly to [DarkCrestColors] or [LightCrestColors].
         */
        fun fromVsCodeTheme(
            colors: Map<String, String>,
            uiTheme: String = "dark"
        ): CrestColors {
            val isLight = uiTheme.equals("light", ignoreCase = true) ||
                uiTheme.equals("vs", ignoreCase = true)
            val base = if (isLight) LightCrestColors else DarkCrestColors

            fun pick(vararg keys: String, fallback: Color): Color {
                for (key in keys) {
                    val raw = colors[key] ?: continue
                    parseVsCodeHexColor(raw)?.let { return it }
                }
                return fallback
            }

            val bg = pick("editor.background", fallback = base.background)
            val surface = pick("sideBar.background", "editorWidget.background", fallback = base.surface)
            val header = pick("titleBar.activeBackground", "tab.inactiveBackground", fallback = base.surfaceHeader)
            val primaryAccent = pick("button.background", "statusBar.background", "focusBorder", fallback = base.accentPrimary)
            val focus = pick("focusBorder", "button.background", fallback = base.focusBorder)
            val primaryText = pick("editor.foreground", "foreground", fallback = base.textPrimary)
            val activeText = pick("activityBar.foreground", "tab.activeForeground", fallback = base.textActive)
            val secondaryText = pick("activityBar.inactiveForeground", "badge.foreground", fallback = base.textSecondary)
            val mutedText = pick("descriptionForeground", "activityBar.inactiveForeground", fallback = base.textMuted)
            val widgetBorder = pick("editorWidget.border", "panel.border", fallback = base.widgetBorder)

            return base.copy(
                background = bg,
                surface = surface,
                surfaceHeader = header,
                activityBarBg = pick("activityBar.background", fallback = base.activityBarBg),
                sectionHeaderBg = pick("sideBarSectionHeader.background", fallback = base.sectionHeaderBg),
                tabActiveBg = pick("tab.activeBackground", "editor.background", fallback = bg),
                tabInactiveBg = pick("tab.inactiveBackground", fallback = header),
                border = pick("panel.border", "contrastBorder", fallback = base.border),
                tabBorder = pick("tab.border", "tab.divider", fallback = base.tabBorder),
                editorGroupBorder = pick("editorGroup.border", "panel.border", fallback = base.editorGroupBorder),
                sashHoverBorder = pick("sash.hoverBorder", "focusBorder", fallback = base.sashHoverBorder),
                widgetBorder = widgetBorder,
                rowDivider = pick("settings.rowBorder", "panel.border", fallback = base.rowDivider),
                sideBarBorder = pick("sideBar.border", fallback = bg),
                treeIndentGuide = pick("tree.indentGuidesStroke", fallback = base.treeIndentGuide),
                inputBg = pick("input.background", "settings.textInputBackground", fallback = base.inputBg),
                inputBorder = pick("input.border", "settings.textInputBorder", fallback = base.inputBorder),
                focusBorder = focus,
                topBarInputBg = pick("commandCenter.background", "input.background", fallback = base.topBarInputBg),
                topBarInputBorder = pick("commandCenter.border", "input.border", fallback = base.topBarInputBorder),
                textPrimary = primaryText,
                textSecondary = secondaryText,
                textMuted = mutedText,
                textActive = activeText,
                headerForeground = pick("settings.headerForeground", fallback = primaryText),
                sideBarTitle = pick("sideBarTitle.foreground", fallback = primaryText),
                accentPrimary = primaryAccent,
                accentPrimaryPressed = pick("button.hoverBackground", fallback = primaryAccent),
                accentBlue = pick("textLink.foreground", "list.highlightForeground", fallback = focus),
                accentGreen = pick("terminal.ansiGreen", fallback = base.accentGreen),
                accentYellow = pick("terminal.ansiYellow", fallback = base.accentYellow),
                terminalBackground = pick("terminal.background", fallback = base.terminalBackground),
                terminalForeground = pick("terminal.foreground", fallback = base.terminalForeground),
                terminalCursor = pick("terminalCursor.foreground", fallback = base.terminalCursor),
                ansiBlack = pick("terminal.ansiBlack", fallback = base.ansiBlack),
                ansiRed = pick("terminal.ansiRed", fallback = base.ansiRed),
                ansiGreen = pick("terminal.ansiGreen", fallback = base.ansiGreen),
                ansiYellow = pick("terminal.ansiYellow", fallback = base.ansiYellow),
                ansiBlue = pick("terminal.ansiBlue", fallback = base.ansiBlue),
                ansiMagenta = pick("terminal.ansiMagenta", fallback = base.ansiMagenta),
                ansiCyan = pick("terminal.ansiCyan", fallback = base.ansiCyan),
                ansiWhite = pick("terminal.ansiWhite", fallback = base.ansiWhite),
                ansiBrightBlack = pick("terminal.ansiBrightBlack", fallback = base.ansiBrightBlack),
                ansiBrightRed = pick("terminal.ansiBrightRed", fallback = base.ansiBrightRed),
                ansiBrightGreen = pick("terminal.ansiBrightGreen", fallback = base.ansiBrightGreen),
                ansiBrightYellow = pick("terminal.ansiBrightYellow", fallback = base.ansiBrightYellow),
                ansiBrightBlue = pick("terminal.ansiBrightBlue", fallback = base.ansiBrightBlue),
                ansiBrightMagenta = pick("terminal.ansiBrightMagenta", fallback = base.ansiBrightMagenta),
                ansiBrightCyan = pick("terminal.ansiBrightCyan", fallback = base.ansiBrightCyan),
                ansiBrightWhite = pick("terminal.ansiBrightWhite", fallback = base.ansiBrightWhite),
                accentOrange = pick("gitDecoration.modifiedResourceForeground", fallback = base.accentOrange),
                accentRed = pick("errorForeground", fallback = base.accentRed),
                accentRedPressed = pick("errorForeground", fallback = base.accentRedPressed),
                selectionBg = pick("list.activeSelectionBackground", fallback = base.selectionBg),
                hoverBg = pick("list.hoverBackground", fallback = base.hoverBg),
                buttonSecondaryBg = pick("button.secondaryBackground", fallback = base.buttonSecondaryBg),
                buttonSecondaryBorder = pick("button.secondaryBorder", "contrastBorder", fallback = widgetBorder),
                buttonSecondaryPressed = pick("button.secondaryHoverBackground", fallback = base.buttonSecondaryPressed),
                errorBorder = pick("inputValidation.errorBorder", fallback = base.errorBorder),
                errorTooltipBg = pick("inputValidation.errorBackground", fallback = base.errorTooltipBg)
            )
        }
    }
}

val DarkCrestColors = CrestColors(isDark = true)

val LightCrestColors = CrestColors(
    isDark = false,
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFF3F3F3),
    surfaceHeader = Color(0xFFDDDDDD),
    activityBarBg = Color(0xFF2C2C2C),
    sectionHeaderBg = Color(0x1A000000),
    tabActiveBg = Color(0xFFFFFFFF),
    tabInactiveBg = Color(0xFFECECEC),
    border = Color(0xFFE5E5E5),
    tabBorder = Color(0xFFF3F3F3),
    editorGroupBorder = Color(0xFFE7E7E7),
    sashHoverBorder = Color(0xFF0090F1),
    widgetBorder = Color(0xFFC8C8C8),
    rowDivider = Color(0xFFEAEAEA),
    sideBarBorder = Color(0xFFE5E5E5),
    treeIndentGuide = Color(0xFFA9A9A9),
    inputBg = Color(0xFFFFFFFF),
    inputBorder = Color(0xFFCECECE),
    focusBorder = Color(0xFF0090F1),
    topBarInputBg = Color(0xFFEAEAEA),
    topBarInputBorder = Color(0xFFC8C8C8),
    textPrimary = Color(0xFF3B3B3B),
    textSecondary = Color(0xFF717171),
    textMuted = Color(0xFF616161),
    textActive = Color(0xFF1F1F1F),
    headerForeground = Color(0xFF333333),
    sideBarTitle = Color(0xFF6F6F6F),
    accentPrimary = Color(0xFF007ACC),
    accentPrimaryPressed = Color(0xFF0062A3),
    accentBlue = Color(0xFF006AB1),
    accentGreen = Color(0xFF16825D),
    accentYellow = Color(0xFFBF8803),
    accentOrange = Color(0xFF895503),
    accentRed = Color(0xFFE51400),
    accentRedPressed = Color(0xFFC41000),
    terminalBackground = Color(0xFFFFFFFF),
    terminalForeground = Color(0xFF3B3B3B),
    terminalCursor = Color(0xFF005FB3),
    ansiBlack = Color(0xFF000000),
    ansiRed = Color(0xFFCD3131),
    ansiGreen = Color(0xFF16825D),
    ansiYellow = Color(0xFFBF8803),
    ansiBlue = Color(0xFF0451A5),
    ansiMagenta = Color(0xFFBC05BC),
    ansiCyan = Color(0xFF0598BC),
    ansiWhite = Color(0xFF555555),
    ansiBrightBlack = Color(0xFF666666),
    ansiBrightRed = Color(0xFFE51400),
    ansiBrightGreen = Color(0xFF00BC00),
    ansiBrightYellow = Color(0xFF949800),
    ansiBrightBlue = Color(0xFF0451A5),
    ansiBrightMagenta = Color(0xFFBC05BC),
    ansiBrightCyan = Color(0xFF0598BC),
    ansiBrightWhite = Color(0xFFA5A5A5),
    selectionBg = Color(0xFF0060C0),
    hoverBg = Color(0xFFE8E8E8),
    buttonSecondaryBg = Color(0xFF5F6A79),
    buttonSecondaryBorder = Color(0xFFD4D4D4),
    buttonSecondaryPressed = Color(0xFF4C5561),
    errorBorder = Color(0xFFBE1100),
    errorTooltipBg = Color(0xFFF2DEDE)
)

/**
 * Parses CSS/VS Code hex strings (`#RGB`, `#RGBA`, `#RRGGBB`, `#RRGGBBAA`) into Compose [Color].
 */
internal fun parseVsCodeHexColor(raw: String): Color? {
    val hex = raw.trim().removePrefix("#")
    val normalized = when (hex.length) {
        3 -> "${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}FF"
        4 -> "${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}${hex[3]}${hex[3]}"
        6 -> "${hex}FF"
        8 -> hex
        else -> return null
    }
    val rgb = normalized.substring(0, 6).toLongOrNull(16) ?: return null
    val alpha = normalized.substring(6, 8).toLongOrNull(16) ?: return null
    return Color((alpha shl 24) or rgb)
}
