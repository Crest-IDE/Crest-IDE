package com.crestide.core.extensions.loader

import com.crestide.core.extensions.contributions.ContributionApplier
import com.crestide.core.extensions.model.CompositeDisposable
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.extensions.model.InstalledExtension
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Single source of truth for discovered extensions, their lifecycle states,
 * and their applied declarative contributions.
 */
class ExtensionRegistry(
    private val scanner: ExtensionScanner,
    private val appliers: List<ContributionApplier> = emptyList()
) {
    private val _extensions = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val extensions: StateFlow<List<InstalledExtension>> = _extensions.asStateFlow()

    private val contributionDisposables = mutableMapOf<String, CompositeDisposable>()

    @Synchronized
    fun refresh(disabledIds: Set<String> = emptySet()) {
        disposeAllContributions()
        val discovered = scanner.scanAll(disabledIds)
        _extensions.value = discovered
        discovered.filter { it.isEnabled }.forEach { applyContributions(it) }
    }

    fun getById(extensionId: String): InstalledExtension? =
        _extensions.value.firstOrNull { it.id == extensionId }

    fun findByActivationEvent(event: String): List<InstalledExtension> =
        _extensions.value.filter { ext ->
            ext.isEnabled && event in ext.manifest.activationEvents
        }

    @Synchronized
    fun updateState(extensionId: String, state: ExtensionState, errorMessage: String? = null) {
        _extensions.update { list ->
            list.map { ext ->
                if (ext.id == extensionId) {
                    ext.copy(state = state, errorMessage = errorMessage)
                } else {
                    ext
                }
            }
        }
        val updated = getById(extensionId) ?: return
        if (!updated.isEnabled) {
            contributionDisposables.remove(extensionId)?.dispose()
        } else if (extensionId !in contributionDisposables) {
            applyContributions(updated)
        }
    }

    private fun applyContributions(extension: InstalledExtension) {
        val composite = CompositeDisposable()
        appliers.forEach { applier ->
            runCatching { applier.apply(extension) }
                .onSuccess { composite.add(it) }
        }
        contributionDisposables[extension.id] = composite
    }

    private fun disposeAllContributions() {
        contributionDisposables.values.forEach { it.dispose() }
        contributionDisposables.clear()
    }
}
