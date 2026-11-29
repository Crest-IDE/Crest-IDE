package com.crestide.core.extensions.model

import java.io.File

/**
 * Runtime lifecycle state of an installed extension.
 */
enum class ExtensionState {
    INSTALLED,
    ACTIVE,
    DISABLED,
    ERROR
}

/**
 * Represents an extension discovered on disk along with its current state.
 */
data class InstalledExtension(
    val manifest: ExtensionManifest,
    val rootDir: File,
    val state: ExtensionState = ExtensionState.INSTALLED,
    val errorMessage: String? = null
) {
    val id: String get() = manifest.id
    val isEnabled: Boolean get() = state != ExtensionState.DISABLED && state != ExtensionState.ERROR
}
