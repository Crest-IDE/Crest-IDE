package com.crestide.ui.components.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.marketplace.InstallAvailability
import com.crestide.core.extensions.marketplace.InstallState
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.RegistryCategory
import com.crestide.core.extensions.model.RegistryExtension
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
 * capabilities highlighted. Tapping opens the details dialog. Install/Update
 * actions are shown via [MarketplaceActionButton] when an install callback
 * is provided.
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
        ExtensionIconBox {
            Text(
                text = entry.name.trim().firstOrNull()?.uppercase() ?: "?",
                color = colors.accentPrimary,
                fontSize = 22.sp,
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

            ExtensionDescription(description = entry.description)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExtensionPublisherRow(
                    publisher = entry.publisher.ifBlank { "Unknown publisher" },
                    id = entry.id,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(modifier = Modifier.size(6.dp))
                ExtensionBadge(label = entry.category.label)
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
    ExtensionActionButton(
        label = label,
        onClick = onInstall,
        enabled = enabled,
        tone = when {
            destructive -> ExtensionActionTone.DESTRUCTIVE
            enabled -> ExtensionActionTone.PRIMARY
            else -> ExtensionActionTone.NEUTRAL
        }
    )
}

@Composable
internal fun CapabilityBadge(capability: ExtensionCapability) {
    ExtensionBadge(
        label = capability.id,
        dangerous = capability in DANGEROUS_CAPABILITIES
    )
}
