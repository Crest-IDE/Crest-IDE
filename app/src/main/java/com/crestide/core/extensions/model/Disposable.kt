package com.crestide.core.extensions.model

/**
 * Lifecycle handle for resources registered by an extension (commands,
 * decorations, event listeners, language definitions). Calling [dispose]
 * cleanly tears down all owned resources when an extension is disabled
 * or unloaded.
 */
fun interface Disposable {
    fun dispose()
}

/**
 * Aggregates multiple [Disposable] handles and disposes all of them together.
 */
class CompositeDisposable : Disposable {
    private val items = mutableListOf<Disposable>()
    @Volatile
    private var disposed = false

    @Synchronized
    fun add(disposable: Disposable) {
        if (disposed) {
            disposable.dispose()
            return
        }
        items.add(disposable)
    }

    @Synchronized
    override fun dispose() {
        if (disposed) return
        disposed = true
        // Dispose in reverse registration order to respect dependencies.
        for (i in items.indices.reversed()) {
            runCatching { items[i].dispose() }
        }
        items.clear()
    }
}
