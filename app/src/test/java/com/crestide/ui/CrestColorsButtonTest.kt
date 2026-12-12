package com.crestide.ui

import androidx.compose.ui.graphics.toArgb
import com.crestide.ui.theme.CrestColors
import com.crestide.ui.theme.DarkCrestColors
import com.crestide.ui.theme.LightCrestColors
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Primary-button token mapping: the settings "Add Pattern" button is a
 * primary action (VS Code parity), so it must follow `button.background`
 * (→ accentPrimary) even when a custom theme omits the secondary tokens.
 */
class CrestColorsButtonTest {

    @Test
    fun `custom theme defining only button background drives primary color`() {
        val colors = CrestColors.fromVsCodeTheme(
            mapOf("button.background" to "#FF5500"),
            uiTheme = "dark"
        )
        assertEquals(0xFFFF5500.toInt(), colors.accentPrimary.toArgb())
    }

    @Test
    fun `custom theme defining both primary and secondary keeps them distinct`() {
        val colors = CrestColors.fromVsCodeTheme(
            mapOf(
                "button.background" to "#FF5500",
                "button.hoverBackground" to "#FF7722",
                "button.secondaryBackground" to "#223344"
            ),
            uiTheme = "dark"
        )
        assertEquals(0xFFFF5500.toInt(), colors.accentPrimary.toArgb())
        assertEquals(0xFFFF7722.toInt(), colors.accentPrimaryPressed.toArgb())
        assertEquals(0xFF223344.toInt(), colors.buttonSecondaryBg.toArgb())
    }

    @Test
    fun `built-in themes expose primary button color`() {
        assertEquals(0xFF007ACC.toInt(), DarkCrestColors.accentPrimary.toArgb())
        assertEquals(0xFF007ACC.toInt(), LightCrestColors.accentPrimary.toArgb())
    }
}
