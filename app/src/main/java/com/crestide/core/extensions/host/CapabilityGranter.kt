package com.crestide.core.extensions.host

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.InstalledExtension

/**
 * Enforces capability-based sandboxing for extension host calls,
 * modeled after Zed's `CapabilityGranter`.
 */
class CapabilityGranter {
    fun isGranted(extension: InstalledExtension, capability: ExtensionCapability): Boolean {
        if (!extension.isEnabled) return false
        return capability in extension.manifest.capabilities
    }

    fun requireCapability(extension: InstalledExtension, capability: ExtensionCapability) {
        if (!isGranted(extension, capability)) {
            throw SecurityException(
                "Extension '${extension.id}' lacks required capability '${capability.id}'"
            )
        }
    }
}
