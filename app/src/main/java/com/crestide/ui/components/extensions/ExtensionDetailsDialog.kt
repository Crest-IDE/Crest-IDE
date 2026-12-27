package com.crestide.ui.components.extensions

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.marketplace.InstallAvailability
import com.crestide.core.extensions.marketplace.InstallState
import com.crestide.core.extensions.model.RegistryExtension
import com.crestide.icons.CrestIcons
import com.crestide.ui.components.ModalDialog
import com.crestide.ui.theme.LocalCrestColors
import java.net.URL
import java.util.Locale

/**
 * Details + capability-consent dialog for a marketplace listing, built on
 * the shared [ModalDialog]. When [onInstall] is provided an Install/Update
 * action is shown (disabled while an install is in flight or the entry is
 * incompatible); otherwise the dialog is purely informational. Links are
 * opened only for credential-free HTTPS URLs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtensionDetailsDialog(
    entry: RegistryExtension,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    installState: InstallState? = null,
    availability: InstallAvailability = InstallAvailability.Available,
    onInstall: (() -> Unit)? = null
) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    val version = entry.latestVersion

    ModalDialog(
        title = entry.name,
        onDismissRequest = onDismiss,
        modifier = modifier,
        confirmButtonText = "Close",
        dismissButtonText = null,
        onConfirm = onDismiss
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "${entry.publisher.ifBlank { "Unknown publisher" }} • ${entry.id} • v${version.version}",
                color = colors.textSecondary,
                fontSize = 12.sp
            )

            if (entry.description.isNotBlank()) {
                Text(
                    text = entry.description,
                    color = colors.textPrimary.copy(alpha = 0.9f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }

            DetailFact("License", entry.license.ifBlank { "Not specified" })
            DetailFact("Category", entry.category.label)
            DetailFact("Published", version.publishedAt.substringBefore('T'))
            DetailFact("Package size", formatSize(version.sizeBytes))
            val crestReq = buildString {
                append("Crest ≥ ")
                append(version.minCrestVersion ?: "—")
                version.maxCrestVersion?.let { append(" · ≤ "); append(it) }
            }
            DetailFact("Requires Crest", crestReq)

            if (entry.tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    entry.tags.forEach { tag -> MarketplaceBadge(label = "#$tag") }
                }
            }

            Text(
                text = "Capabilities",
                color = colors.textActive,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (version.capabilities.isEmpty()) {
                Text(
                    text = "None requested.",
                    color = colors.textMuted,
                    fontSize = 12.sp
                )
            } else {
                version.capabilities.forEach { cap ->
                    val dangerous = cap in DANGEROUS_CAPABILITIES
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (dangerous) {
                            Icon(
                                imageVector = CrestIcons.Warning,
                                contentDescription = null,
                                tint = colors.accentRed,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Text(
                            text = cap.id,
                            color = if (dangerous) colors.accentRed else colors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = if (dangerous) FontWeight.Medium else FontWeight.Normal
                        )
                    }
                }
                if (version.capabilities.any { it in DANGEROUS_CAPABILITIES }) {
                    Text(
                        text = "⚠ This extension requests powerful capabilities. Review its " +
                            "source repository before installing anything.",
                        color = colors.accentRed,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }

            DetailLink("Repository", entry.repository) { url ->
                openHttpsUrl(context, url)
            }
            entry.homepage?.let { url ->
                DetailLink("Homepage", url) { openHttpsUrl(context, it) }
            }
            version.changelogUrl?.let { url ->
                DetailLink("Changelog", url) { openHttpsUrl(context, it) }
            }

            if (onInstall != null) {
                if (installState is InstallState.Failed) {
                    Text(
                        text = installState.message,
                        color = colors.accentRed,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
                if (availability is InstallAvailability.Incompatible) {
                    Text(
                        text = availability.reason,
                        color = colors.textMuted,
                        fontSize = 12.sp
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    MarketplaceActionButton(
                        installState = installState,
                        availability = availability,
                        onInstall = onInstall
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.inputBg.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                    .padding(8.dp)
            ) {
                Text(
                    text = "Community-submitted listing. Browsing does not imply this " +
                        "extension is safe — listings are not security audits or endorsements.",
                    color = colors.textMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }
    }
}

@Composable
private fun DetailFact(label: String, value: String) {
    val colors = LocalCrestColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = colors.textMuted, fontSize = 12.sp)
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}

@Composable
private fun DetailLink(label: String, url: String, onOpen: (String) -> Unit) {
    val colors = LocalCrestColors.current
    if (!isSafeHttpsUrl(url)) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen(url) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = colors.accentPrimary, fontSize = 12.sp)
        Icon(
            imageVector = CrestIcons.ChevronRight,
            contentDescription = "Open $label",
            tint = colors.textMuted,
            modifier = Modifier.size(14.dp)
        )
    }
}

internal fun isSafeHttpsUrl(url: String): Boolean {
    val parsed = runCatching { URL(url) }.getOrNull() ?: return false
    return parsed.protocol == "https" && parsed.host.isNotEmpty() && parsed.userInfo == null
}

private fun openHttpsUrl(context: android.content.Context, url: String) {
    if (!isSafeHttpsUrl(url)) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

private fun formatSize(bytes: Long): String =
    if (bytes < 1024) "$bytes B"
    else String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
