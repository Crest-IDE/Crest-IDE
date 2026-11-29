package com.crestide.ui.components.extensions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.ui.theme.CrestAccentGreen
import com.crestide.ui.theme.CrestAccentPrimary
import com.crestide.ui.theme.CrestAccentRed
import com.crestide.ui.theme.CrestAccentYellow
import com.crestide.ui.theme.CrestBorder
import com.crestide.ui.theme.CrestSurface
import com.crestide.ui.theme.CrestTextActive
import com.crestide.ui.theme.CrestTextPrimary
import com.crestide.ui.theme.CrestTextSecondary

/**
 * Port of Zed's `ExtensionCard` (`crates/extensions_ui/src/components/extension_card.rs`).
 * Fixed 110.dp minimum height, 12.dp padding, 3-row layout with title/chips/actions,
 * truncated description, and author/metadata footer.
 */
@Composable
fun ExtensionCard(
    extension: InstalledExtension,
    onToggleEnabled: (InstalledExtension) -> Unit,
    modifier: Modifier = Modifier
) {
    val manifest = extension.manifest
    val shape = RoundedCornerShape(6.dp)
    val features = buildList {
        if (manifest.contributes.commands.isNotEmpty()) add("Commands")
        if (manifest.contributes.languages.isNotEmpty()) add("Languages")
        if (manifest.contributes.themes.isNotEmpty()) add("Themes")
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 110.dp)
            .clip(shape)
            .background(CrestSurface.copy(alpha = 0.65f))
            .border(1.dp, CrestBorder, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Row 1: Name, version, status/feature chips + action button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = manifest.name,
                    color = CrestTextActive,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = "v${manifest.version}",
                    color = CrestTextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1
                )
                StateBadge(state = extension.state)
                features.take(2).forEach { feature ->
                    FeatureChip(label = feature)
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            val toggleLabel = if (extension.isEnabled) "Disable" else "Enable"
            OutlinedButton(
                onClick = { onToggleEnabled(extension) },
                modifier = Modifier.height(26.dp),
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(
                    1.dp,
                    if (extension.isEnabled) CrestBorder else CrestAccentPrimary
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color.Transparent,
                    contentColor = if (extension.isEnabled) CrestTextPrimary else CrestAccentPrimary
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
            ) {
                Text(
                    text = toggleLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Row 2: Description + capability count
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val descText = extension.errorMessage?.takeIf { extension.state == ExtensionState.ERROR }
                ?: manifest.description.ifBlank { "No description provided." }
            Text(
                text = descText,
                color = if (extension.state == ExtensionState.ERROR) CrestAccentRed else CrestTextPrimary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (manifest.capabilities.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${manifest.capabilities.size} cap(s)",
                    color = CrestTextSecondary,
                    fontSize = 11.sp
                )
            }
        }

        // Row 3: Publisher/author + extension ID
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = CrestTextSecondary,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = manifest.publisher.ifBlank { "Local Extension" },
                    color = CrestTextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = extension.id,
                color = CrestTextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StateBadge(state: ExtensionState) {
    val (label, color) = when (state) {
        ExtensionState.ACTIVE -> "Active" to CrestAccentGreen
        ExtensionState.INSTALLED -> "Ready" to CrestAccentYellow
        ExtensionState.DISABLED -> "Disabled" to CrestTextSecondary
        ExtensionState.ERROR -> "Error" to CrestAccentRed
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun FeatureChip(label: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, CrestBorder, RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = label,
            color = CrestTextSecondary,
            fontSize = 10.sp
        )
    }
}
