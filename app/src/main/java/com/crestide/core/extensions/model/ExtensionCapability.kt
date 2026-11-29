package com.crestide.core.extensions.model

/**
 * Capability permissions an extension can request in its manifest.
 * Enforced at runtime by [com.crestide.core.extensions.host.CapabilityGranter]
 * before any privileged host call is executed.
 */
enum class ExtensionCapability(val id: String) {
    WORKSPACE_READ("workspace:read"),
    WORKSPACE_WRITE("workspace:write"),
    COMMANDS("commands"),
    EDITOR_READ("editor:read"),
    EDITOR_EDIT("editor:edit"),
    EDITOR_DECORATIONS("editor:decorations"),
    TERMINAL_EXEC("terminal:exec"),
    NETWORK("network");

    companion object {
        fun fromId(id: String): ExtensionCapability? = entries.firstOrNull { it.id == id }
    }
}
