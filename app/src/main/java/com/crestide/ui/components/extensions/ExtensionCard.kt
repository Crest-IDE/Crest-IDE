package com.crestide.ui.components.extensions

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.extensions.model.InstalledExtension
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors
import java.io.File

/**
 * Dense, mobile-first extension card with desktop-editor visual hierarchy:
 * 42dp icon column, non-truncated title + compact action button, concise description
 * or expandable manifest error, and low-emphasis metadata + subtle category badges.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtensionCard(
    extension: InstalledExtension,
    onToggleEnabled: (InstalledExtension) -> Unit,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onUpdate: (() -> Unit)? = null,
    showInstalledBadge: Boolean = true
) {
    val colors = LocalCrestColors.current
    val manifest = extension.manifest
    val shape = RoundedCornerShape(6.dp)
    val categories = remember(manifest) {
        buildList {
            if (manifest.contributes.themes.isNotEmpty()) add("Themes")
            if (manifest.contributes.languages.isNotEmpty()) add("Languages")
            if (manifest.contributes.commands.isNotEmpty()) add("Commands")
        }
    }
    val hasError = extension.state == ExtensionState.ERROR
    var errorExpanded by remember(extension.id, extension.errorMessage) { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.65f))
            .border(1.dp, if (hasError) colors.accentRed.copy(alpha = 0.45f) else colors.border, shape)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        ExtensionIcon(
            rootDir = extension.rootDir,
            iconPath = manifest.icon,
            contentDescription = manifest.name
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Header: Full-width title + version, paired with compact action button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = manifest.name,
                        color = colors.textActive,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "v${manifest.version}",
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                    if (showInstalledBadge) {
                        CategoryBadge(label = "Installed")
                    }
                }

                if (!hasError) {
                    if (onUpdate != null) {
                        OutlinedButton(
                            onClick = onUpdate,
                            modifier = Modifier.height(24.dp),
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, colors.accentPrimary),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = Color.Transparent,
                                contentColor = colors.accentPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = "Update",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    val toggleLabel = if (extension.isEnabled) "Disable" else "Enable"
                    OutlinedButton(
                        onClick = { onToggleEnabled(extension) },
                        modifier = Modifier.height(24.dp),
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(
                            1.dp,
                            if (extension.isEnabled) colors.border else colors.accentPrimary
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color.Transparent,
                            contentColor = if (extension.isEnabled) colors.textPrimary else colors.accentPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = toggleLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // Body: Compact expandable manifest error OR concise description
            if (hasError) {
                CompactManifestError(
                    errorMessage = extension.errorMessage ?: "Invalid extension manifest.",
                    expanded = errorExpanded,
                    onToggleExpand = { errorExpanded = !errorExpanded }
                )
            } else {
                Text(
                    text = manifest.description.ifBlank { "No description provided." },
                    color = colors.textPrimary.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Footer: Low-emphasis publisher/ID metadata + subtle category badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = manifest.publisher.ifBlank { "Local" },
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "•",
                        color = colors.textMuted,
                        fontSize = 10.sp
                    )
                    Text(
                        text = extension.id,
                        color = colors.textMuted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }

                if (categories.isNotEmpty()) {
                    Spacer(modifier = Modifier.size(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        categories.forEach { category ->
                            CategoryBadge(label = category)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactManifestError(
    errorMessage: String,
    expanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val colors = LocalCrestColors.current
    val errorBg = colors.accentRed.copy(alpha = 0.10f)
    val errorBorder = colors.accentRed.copy(alpha = 0.35f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(errorBg)
            .border(1.dp, errorBorder, RoundedCornerShape(4.dp))
            .clickable { onToggleExpand() }
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = CrestIcons.Warning,
                contentDescription = "Manifest Error",
                tint = colors.accentRed,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = "Manifest error",
                color = colors.accentRed,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (expanded) "Hide" else "Details",
                color = colors.textSecondary,
                fontSize = 10.5.sp
            )
            Icon(
                imageVector = if (expanded) CrestIcons.ChevronDown else CrestIcons.ChevronRight,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(12.dp)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Text(
                text = errorMessage,
                color = colors.textPrimary,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
    }
}

@Composable
private fun ExtensionIcon(
    rootDir: File,
    iconPath: String?,
    contentDescription: String
) {
    val colors = LocalCrestColors.current
    val iconBitmap: ImageBitmap? = remember(rootDir, iconPath) {
        if (iconPath.isNullOrBlank()) return@remember null
        runCatching {
            val rootCanonical = rootDir.canonicalFile
            val iconFile = File(rootCanonical, iconPath).canonicalFile
            if (!iconFile.toPath().startsWith(rootCanonical.toPath()) || !iconFile.isFile) {
                return@runCatching null
            }
            BitmapFactory.decodeFile(iconFile.absolutePath)?.asImageBitmap()
        }.getOrNull()
    }

    val iconShape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(iconShape)
            .background(colors.inputBg)
            .border(1.dp, colors.border.copy(alpha = 0.7f), iconShape),
        contentAlignment = Alignment.Center
    ) {
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(42.dp)
                    .clip(iconShape)
            )
        } else {
            Icon(
                imageVector = CrestIcons.Blocks,
                contentDescription = contentDescription,
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun CategoryBadge(label: String) {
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
