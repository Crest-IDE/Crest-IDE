package com.crestide.core.extensions.host

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.logger.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Editor-side target for registering/unregistering language feature providers
 * without coupling [LanguageFeaturesRpcHandler] directly to Android WebView.
 */
interface EditorLanguageFeatureTarget {
    fun registerCompletionProvider(
        handle: Int,
        languageIds: List<String>,
        triggerCharacters: List<String>,
        supportsResolve: Boolean
    )

    fun unregisterCompletionProvider(handle: Int)

    fun registerHoverProvider(handle: Int, languageIds: List<String>) {}

    fun registerDefinitionProvider(handle: Int, languageIds: List<String>) {}

    fun registerDocumentFormattingProvider(handle: Int, languageIds: List<String>) {}

    fun unregisterProvider(handle: Int) {
        unregisterCompletionProvider(handle)
    }
}

/**
 * Bridges `MainThreadLanguageFeatures` <-> `ExtHostLanguageFeatures` RPCs
 * for completion, hover, go-to-definition, and document formatting providers
 * with cancellation and lifecycle cleanup (modeled after VS Code's `MainThreadLanguageFeatures`).
 */
class LanguageFeaturesRpcHandler(
    private val host: ExtensionHost,
    private val editorTarget: EditorLanguageFeatureTarget
) {
    enum class ProviderKind {
        COMPLETION,
        HOVER,
        DEFINITION,
        FORMATTING
    }

    data class CompletionProviderRegistration(
        val handle: Int,
        val extensionId: String,
        val languageIds: List<String>,
        val triggerCharacters: List<String> = emptyList(),
        val supportsResolve: Boolean = false,
        val kind: ProviderKind = ProviderKind.COMPLETION
    )

    private data class InFlightRequest(
        val extensionId: String,
        val rpcRequestId: String
    )

    private val registrations = ConcurrentHashMap<Int, CompletionProviderRegistration>()
    private val inFlightByEditorReqId = ConcurrentHashMap<String, InFlightRequest>()

    fun register() {
        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_LANGUAGE_FEATURES,
            method = "registerCompletionsProvider",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { extId, params ->
            val handle = requireValidHandle(params)
            val languageIds = parseLanguageIds(params.opt("languageIds"))
            val triggerCharacters = parseStringArray(params.optJSONArray("triggerCharacters"))
            val supportsResolve = params.optBoolean("supportsResolve", false)

            val reg = CompletionProviderRegistration(
                handle = handle,
                extensionId = extId,
                languageIds = languageIds,
                triggerCharacters = triggerCharacters,
                supportsResolve = supportsResolve,
                kind = ProviderKind.COMPLETION
            )
            registrations[handle] = reg
            editorTarget.registerCompletionProvider(handle, languageIds, triggerCharacters, supportsResolve)
            AppLogger.d(TAG, "Registered completion provider handle=$handle ext='$extId' langs=$languageIds")
            true
        }

        registerSimpleProviderHandler("registerHoverProvider", ProviderKind.HOVER) { reg ->
            editorTarget.registerHoverProvider(reg.handle, reg.languageIds)
        }

        registerSimpleProviderHandler("registerDefinitionProvider", ProviderKind.DEFINITION) { reg ->
            editorTarget.registerDefinitionProvider(reg.handle, reg.languageIds)
        }

        registerSimpleProviderHandler("registerDocumentFormattingProvider", ProviderKind.FORMATTING) { reg ->
            editorTarget.registerDocumentFormattingProvider(reg.handle, reg.languageIds)
        }

        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_LANGUAGE_FEATURES,
            method = "unregister",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { extId, params ->
            val handle = params.optInt("handle", -1)
            val existing = registrations[handle]
            if (existing != null && existing.extensionId == extId) {
                registrations.remove(handle)
                notifyUnregister(existing)
                AppLogger.d(TAG, "Unregistered ${existing.kind} provider handle=$handle ext='$extId'")
            }
            true
        }
    }

    private fun registerSimpleProviderHandler(
        method: String,
        kind: ProviderKind,
        onRegistered: (CompletionProviderRegistration) -> Unit
    ) {
        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_LANGUAGE_FEATURES,
            method = method,
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { extId, params ->
            val handle = requireValidHandle(params)
            val languageIds = parseLanguageIds(params.opt("languageIds"))
            val reg = CompletionProviderRegistration(
                handle = handle,
                extensionId = extId,
                languageIds = languageIds,
                kind = kind
            )
            registrations[handle] = reg
            onRegistered(reg)
            AppLogger.d(TAG, "Registered $kind provider handle=$handle ext='$extId' langs=$languageIds")
            true
        }
    }

    fun getProviders(kind: ProviderKind, languageId: String): List<CompletionProviderRegistration> =
        registrations.values.filter { reg ->
            reg.kind == kind && ("*" in reg.languageIds || languageId in reg.languageIds)
        }

    fun provideCompletionItems(
        editorRequestId: String,
        handle: Int,
        uri: String,
        lineNumber: Int,
        column: Int,
        context: JSONObject?,
        onResult: (Any?) -> Unit,
        onError: (String) -> Unit
    ) {
        val params = positionParams(handle, uri, lineNumber, column).apply {
            if (context != null) put("context", context)
        }
        dispatchProviderRequest(
            editorRequestId = editorRequestId,
            handle = handle,
            expectedKind = ProviderKind.COMPLETION,
            method = "provideCompletionItems",
            params = params,
            onResult = onResult,
            onError = onError
        )
    }

    fun resolveCompletionItem(
        editorRequestId: String,
        handle: Int,
        item: JSONObject,
        onResult: (Any?) -> Unit,
        onError: (String) -> Unit
    ) {
        val params = JSONObject().apply {
            put("handle", handle)
            put("item", item)
        }
        dispatchProviderRequest(
            editorRequestId = editorRequestId,
            handle = handle,
            expectedKind = ProviderKind.COMPLETION,
            method = "resolveCompletionItem",
            params = params,
            onResult = onResult,
            onError = onError
        )
    }

    fun provideHover(
        editorRequestId: String,
        handle: Int,
        uri: String,
        lineNumber: Int,
        column: Int,
        onResult: (Any?) -> Unit,
        onError: (String) -> Unit
    ) {
        dispatchProviderRequest(
            editorRequestId = editorRequestId,
            handle = handle,
            expectedKind = ProviderKind.HOVER,
            method = "provideHover",
            params = positionParams(handle, uri, lineNumber, column),
            onResult = onResult,
            onError = onError
        )
    }

    fun provideDefinition(
        editorRequestId: String,
        handle: Int,
        uri: String,
        lineNumber: Int,
        column: Int,
        onResult: (Any?) -> Unit,
        onError: (String) -> Unit
    ) {
        dispatchProviderRequest(
            editorRequestId = editorRequestId,
            handle = handle,
            expectedKind = ProviderKind.DEFINITION,
            method = "provideDefinition",
            params = positionParams(handle, uri, lineNumber, column),
            onResult = onResult,
            onError = onError
        )
    }

    fun provideDocumentFormattingEdits(
        editorRequestId: String,
        handle: Int,
        uri: String,
        tabSize: Int = 4,
        insertSpaces: Boolean = true,
        onResult: (Any?) -> Unit,
        onError: (String) -> Unit
    ) {
        val params = JSONObject().apply {
            put("handle", handle)
            put("uri", uri)
            put("options", JSONObject().apply {
                put("tabSize", tabSize)
                put("insertSpaces", insertSpaces)
            })
        }
        dispatchProviderRequest(
            editorRequestId = editorRequestId,
            handle = handle,
            expectedKind = ProviderKind.FORMATTING,
            method = "provideDocumentFormattingEdits",
            params = params,
            onResult = onResult,
            onError = onError
        )
    }

    private fun dispatchProviderRequest(
        editorRequestId: String,
        handle: Int,
        expectedKind: ProviderKind,
        method: String,
        params: JSONObject,
        onResult: (Any?) -> Unit,
        onError: (String) -> Unit
    ) {
        val reg = registrations[handle]
        if (reg == null || reg.kind != expectedKind) {
            onError("Unknown $expectedKind provider handle=$handle")
            return
        }
        AppLogger.d(TAG, "$method req=$editorRequestId handle=$handle")
        val rpcId = host.sendRequestToExtension(
            extensionId = reg.extensionId,
            proxyId = RpcProxyId.EXT_HOST_LANGUAGE_FEATURES,
            method = method,
            params = params,
            onSuccess = { result ->
                inFlightByEditorReqId.remove(editorRequestId)
                onResult(result)
            },
            onError = { err ->
                inFlightByEditorReqId.remove(editorRequestId)
                onError(err)
            }
        )
        if (rpcId != null) {
            inFlightByEditorReqId[editorRequestId] = InFlightRequest(reg.extensionId, rpcId)
        }
    }

    fun cancelRequest(editorRequestId: String) {
        val inFlight = inFlightByEditorReqId.remove(editorRequestId) ?: return
        AppLogger.d(TAG, "cancelRequest req=$editorRequestId rpcId=${inFlight.rpcRequestId}")
        host.cancelOutgoingRequest(inFlight.rpcRequestId)
        host.sendEventToExtension(
            extensionId = inFlight.extensionId,
            proxyId = RpcProxyId.EXT_HOST_LANGUAGE_FEATURES,
            method = "cancelRequest",
            params = JSONObject().put("requestId", inFlight.rpcRequestId)
        )
    }

    fun reapplyAllToEditor() {
        registrations.values.forEach { reg ->
            when (reg.kind) {
                ProviderKind.COMPLETION -> editorTarget.registerCompletionProvider(
                    handle = reg.handle,
                    languageIds = reg.languageIds,
                    triggerCharacters = reg.triggerCharacters,
                    supportsResolve = reg.supportsResolve
                )
                ProviderKind.HOVER -> editorTarget.registerHoverProvider(reg.handle, reg.languageIds)
                ProviderKind.DEFINITION -> editorTarget.registerDefinitionProvider(reg.handle, reg.languageIds)
                ProviderKind.FORMATTING -> editorTarget.registerDocumentFormattingProvider(reg.handle, reg.languageIds)
            }
        }
    }

    fun disposeForExtension(extensionId: String) {
        val toRemove = registrations.values.filter { it.extensionId == extensionId }
        toRemove.forEach { reg ->
            registrations.remove(reg.handle)
            notifyUnregister(reg)
        }
        val reqIterator = inFlightByEditorReqId.entries.iterator()
        while (reqIterator.hasNext()) {
            if (reqIterator.next().value.extensionId == extensionId) {
                reqIterator.remove()
            }
        }
    }

    fun disposeAll() {
        val all = registrations.values.toList()
        registrations.clear()
        all.forEach { notifyUnregister(it) }
        inFlightByEditorReqId.clear()
    }

    private fun notifyUnregister(reg: CompletionProviderRegistration) {
        if (reg.kind == ProviderKind.COMPLETION) {
            editorTarget.unregisterCompletionProvider(reg.handle)
        } else {
            editorTarget.unregisterProvider(reg.handle)
        }
    }

    private fun positionParams(handle: Int, uri: String, lineNumber: Int, column: Int): JSONObject =
        JSONObject().apply {
            put("handle", handle)
            put("uri", uri)
            put("position", JSONObject().apply {
                put("lineNumber", lineNumber)
                put("column", column)
            })
        }

    private fun requireValidHandle(params: JSONObject): Int {
        val handle = params.optInt("handle", -1)
        if (handle < 0) throw IllegalArgumentException("Missing or invalid provider 'handle'")
        return handle
    }

    private fun parseLanguageIds(raw: Any?): List<String> = when (raw) {
        is JSONArray -> parseStringArray(raw).ifEmpty { listOf("*") }
        is String -> listOf(raw.ifBlank { "*" })
        else -> listOf("*")
    }

    private fun parseStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val value = arr.optString(i, "")
                if (value.isNotEmpty()) add(value)
            }
        }
    }

    private companion object {
        const val TAG = "LangFeaturesRpc"
    }
}
