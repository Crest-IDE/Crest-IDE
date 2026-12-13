package com.crestide.ui.components.drawer

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.AnchoredMenuOverlay
import com.crestide.ui.components.ContextMenuItem

/**
 * Explorer "View Options" menu rendered as a same-window overlay.
 *
 * The menu used to be a focusable `Popup` owned by [ExplorerPane]. Because that
 * popup window took and returned window focus, dismissing it made the framework
 * re-serve input to the editor WebView, flashing the keyboard open and closed.
 * It is now hosted at the root of the composition (next to the drawer), while the
 * trigger lives in the Explorer header.
 */
@Composable
internal fun ExplorerViewOptionsMenu(
    anchorBounds: Rect,
    activeFilesVisible: Boolean,
    outlineVisible: Boolean,
    onDismiss: () -> Unit,
    onToggleActiveFiles: () -> Unit,
    onToggleOutline: () -> Unit
) {
    AnchoredMenuOverlay(
        anchorBounds = anchorBounds,
        onDismissRequest = onDismiss
    ) {
        ContextMenuItem(
            text = "Active Files",
            icon = CrestIcons.Book,
            isChecked = activeFilesVisible,
            showCheckOnRight = true,
            onClick = onToggleActiveFiles
        )
        ContextMenuItem(
            text = "Outline",
            icon = CrestIcons.Code,
            isChecked = outlineVisible,
            showCheckOnRight = true,
            onClick = onToggleOutline
        )
    }
}
