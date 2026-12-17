package com.crestide.core.extensions.commands

/**
 * Tracks runtime-registered command ownership (`crest.commands.registerCommand`)
 * separately from [com.crestide.core.commands.CommandRegistry], which holds
 * declarative manifest contributions and built-in workbench commands.
 *
 * Runtime commands are deliberately not added to the CommandRegistry: they have no
 * title/category to render in the Command Palette, and their execution must round-trip
 * to the owning extension's worker callback to obtain a result.
 *
 * Thread-safe: register/unregister arrive on the RPC dispatcher, while release() runs
 * on the main thread during deactivation.
 */
class RuntimeCommandRegistry(
    private val manifestCommandIds: () -> Set<String> = { emptySet() }
) {
    private val owners = LinkedHashMap<String, String>()

    /**
     * Registers [commandId] for [extensionId]. Re-registering the same id from the same
     * extension replaces the previous entry, matching VS Code's registerCommand semantics.
     *
     * Fails when the id is owned by a different extension's runtime registration or is
     * already contributed declaratively by a manifest — in both cases the existing
     * registration is preserved rather than overwritten.
     */
    @Synchronized
    fun register(extensionId: String, commandId: String): Result<Unit> {
        if (extensionId.isEmpty()) return Result.failure(IllegalArgumentException("Missing extension id"))
        if (commandId.isEmpty()) return Result.failure(IllegalArgumentException("Missing 'commandId'"))

        val existingOwner = owners[commandId]
        if (existingOwner != null && existingOwner != extensionId) {
            return Result.failure(
                IllegalStateException("Command '$commandId' is already registered by '$existingOwner'")
            )
        }
        if (commandId in manifestCommandIds()) {
            return Result.failure(
                IllegalStateException("Command '$commandId' is already contributed by an extension manifest")
            )
        }
        owners[commandId] = extensionId
        return Result.success(Unit)
    }

    /**
     * Removes [commandId] only if [extensionId] still owns it, so a stale dispose from a
     * previous registration cannot unregister the extension's newer registration.
     */
    @Synchronized
    fun unregister(extensionId: String, commandId: String): Boolean {
        if (owners[commandId] != extensionId) return false
        owners.remove(commandId)
        return true
    }

    @Synchronized
    fun ownerOf(commandId: String): String? = owners[commandId]

    /**
     * Drops every runtime registration owned by [extensionId] and returns the removed ids.
     */
    @Synchronized
    fun release(extensionId: String): List<String> {
        val removed = mutableListOf<String>()
        val iterator = owners.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value == extensionId) {
                removed.add(entry.key)
                iterator.remove()
            }
        }
        return removed
    }

    @Synchronized
    fun clear() {
        owners.clear()
    }

    @Synchronized
    fun snapshot(): Map<String, String> = LinkedHashMap(owners)

    @Synchronized
    fun size(): Int = owners.size
}
