package com.crestide.core.extensions.contributions

import com.crestide.core.commands.CommandItem
import com.crestide.core.commands.CommandRegistry
import com.crestide.core.extensions.model.Disposable
import com.crestide.core.extensions.model.InstalledExtension

/**
 * Contract for applying a single declarative contribution point (commands,
 * languages, themes, menus) when an extension is loaded.
 * Returning a [Disposable] ensures clean teardown on disable/unload.
 */
fun interface ContributionApplier {
    fun apply(extension: InstalledExtension): Disposable
}

/**
 * Registers extension-declared commands into [CommandRegistry] as lazy proxies.
 * Executing a command triggers [onExecuteCommand], which activates the extension
 * on demand if it is not yet running.
 */
class CommandContributionApplier(
    private val commandRegistry: CommandRegistry,
    private val onExecuteCommand: (extensionId: String, commandId: String) -> Unit
) : ContributionApplier {

    override fun apply(extension: InstalledExtension): Disposable {
        val commands = extension.manifest.contributes.commands
        if (commands.isEmpty()) return Disposable {}

        val registeredIds = mutableListOf<String>()
        commands.forEach { contrib ->
            commandRegistry.register(
                CommandItem(
                    id = contrib.command,
                    title = contrib.title,
                    category = contrib.category,
                    shortcut = contrib.shortcut,
                    action = { onExecuteCommand(extension.id, contrib.command) }
                )
            )
            registeredIds.add(contrib.command)
        }

        // Note: CommandRegistry currently does not have unregister(id);
        // when we add unregister(id) to CommandRegistry, dispose() will remove them cleanly.
        return Disposable {
            registeredIds.forEach { commandRegistry.unregister(it) }
            registeredIds.clear()
        }
    }
}
