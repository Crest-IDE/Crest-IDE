package com.crestide.ui.components.extensions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.crestide.core.extensions.marketplace.InstallAvailability
import com.crestide.core.extensions.marketplace.InstallState
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.RegistryCategory
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors

/** Capabilities that grant powerful access; always surfaced prominently in the UI. */
val DANGEROUS_CAPABILITIES = setOf(
    ExtensionCapability.TERMINAL_EXEC,
    ExtensionCapability.NETWORK,
    ExtensionCapability.WORKSPACE_WRITE
)

/**
 * Compact mobile marketplace card, styled after [ExtensionCard]: initials
 * avatar (registry v1 has no remote icons), name + version, description,
 * publisher • id footer, category badge, and capability badges with dangerous
 * capabilities highlighted. Tapping opens the details dialog. Browse-only:
 * no install action is shown in this phase.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MarketplaceExtensionCard(
    entry: RegistryExtension,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    installState: InstallState? = null,
    availability: InstallAvailability = InstallAvailability.Available,
    onInstall: (() -> Unit)? = null
) {
    val colors = LocalCrestColors.current
    val shape = RoundedCornerShape(6.dp)
    val version = entry.latestVersion

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.65f))
            .border(1.dp, colors.border, shape)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.inputBg)
                .border(1.dp, colors.border.copy(alpha = 0.7f), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = entry.name.trim().firstOrNull()?.uppercase() ?: "?",
                color = colors.accentPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.name,
                    color = colors.textActive,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = "v${version.version}",
                    color = colors.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1
                )
                if (onInstall != null) {
                    MarketplaceActionButton(
                        installState = installState,
                        availability = availability,
                        onInstall = onInstall
                    )
                }
            }

            Text(
                text = entry.description.ifBlank { "No description provided." },
                color = colors.textPrimary.copy(alpha = 0.85f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = entry.publisher.ifBlank { "Unknown publisher" },
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(text = "•", color = colors.textMuted, fontSize = 10.sp)
                    Text(
                        text = entry.id,
                        color = colors.textMuted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Spacer(modifier = Modifier.size(6.dp))
                MarketplaceBadge(label = entry.category.label)
            }

            if (version.capabilities.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    version.capabilities.forEach { cap ->
                        CapabilityBadge(capability = cap)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MarketplaceActionButton(
    installState: InstallState?,
    availability: InstallAvailability,
    onInstall: () -> Unit
) {
    val colors = LocalCrestColors.current
    val (label, enabled, destructive) = when (installState) {
        is InstallState.Downloading -> {
            val pct = if (installState.totalBytes > 0) {
                (installState.downloadedBytes * 100 / installState.totalBytes).toInt()
            } else {
                0
            }
            Triple("$pct%", false, false)
        }
        InstallState.Verifying -> Triple("Verifying…", false, false)
        InstallState.Installing -> Triple("Installing…", false, false)
        is InstallState.Failed -> Triple("Retry", true, true)
        null -> when (availability) {
            InstallAvailability.Available -> Triple("Install", true, false)
            InstallAvailability.Update -> Triple("Update", true, false)
            InstallAvailability.Installed -> Triple("Installed", false, false)
            InstallAvailability.DowngradeBlocked -> Triple("Installed", false, false)
            is InstallAvailability.Incompatible -> Triple("Incompatible", false, false)
        }
    }
    OutlinedButton(
        onClick = onInstall,
        enabled = enabled,
        modifier = Modifier.height(24.dp),
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(
            1.dp,
            when {
                destructive -> colors.accentRed
                enabled -> colors.accentPrimary
                else -> colors.border
            }
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.Transparent,
            contentColor = when {
                destructive -> colors.accentRed
                enabled -> colors.accentPrimary
                else -> colors.textMuted
            }
        ),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
    ) {
        Text(text = label, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun MarketplaceBadge(label: String) {
    val colors = LocalCrestColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(colors.inputBg.copy(alpha = 0.75f))
            .border(1.dp, colors.border.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
internal fun CapabilityBadge(capability: ExtensionCapability) {
    val colors = LocalCrestColors.current
    val dangerous = capability in DANGEROUS_CAPABILITIES
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(if (dangerous) colors.accentRed.copy(alpha = 0.12f) else colors.inputBg.copy(alpha = 0.75f))
            .border(
                1.dp,
                if (dangerous) colors.accentRed.copy(alpha = 0.55f) else colors.border.copy(alpha = 0.6f),
                RoundedCornerShape(3.dp)
            )
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (dangerous) {
                Icon(
                    imageVector = CrestIcons.Warning,
                    contentDescription = "Powerful capability",
                    tint = colors.accentRed,
                    modifier = Modifier.size(10.dp)
                )
            }
            Text(
                text = capability.id,
                color = if (dangerous) colors.accentRed else colors.textSecondary,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
