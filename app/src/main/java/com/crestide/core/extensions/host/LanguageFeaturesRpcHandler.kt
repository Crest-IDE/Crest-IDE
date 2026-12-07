package com.crestide.core.extensions.host

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.logger.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Editor-side target for registering/unregistering completion providers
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
}

/**
 * Bridges `MainThreadLanguageFeatures` <-> `ExtHostLanguageFeatures` RPCs
 * for generic completion provider registration, invocation, resolution, and cancellation.
 */
class LanguageFeaturesRpcHandler(
    private val host: ExtensionHost,
    private val editorTarget: EditorLanguageFeatureTarget
) {
    data class CompletionProviderRegistration(
        val handle: Int,
        val extensionId: String,
        val languageIds: List<String>,
        val triggerCharacters: List<String>,
        val supportsResolve: Boolean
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
            val handle = params.optInt("handle", -1)
            if (handle < 0) {
                throw IllegalArgumentException("Missing or invalid provider 'handle'")
            }
            val languageIds = parseLanguageIds(params.opt("languageIds"))
            val triggerCharacters = parseStringArray(params.optJSONArray("triggerCharacters"))
            val supportsResolve = params.optBoolean("supportsResolve", false)

            val reg = CompletionProviderRegistration(
                handle = handle,
                extensionId = extId,
                languageIds = languageIds,
                triggerCharacters = triggerCharacters,
                supportsResolve = supportsResolve
            )
            registrations[handle] = reg
            editorTarget.registerCompletionProvider(handle, languageIds, triggerCharacters, supportsResolve)
            AppLogger.d(TAG, "Registered completion provider handle=$handle ext='$extId' langs=$languageIds")
            true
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
                editorTarget.unregisterCompletionProvider(handle)
                AppLogger.d(TAG, "Unregistered completion provider handle=$handle ext='$extId'")
            }
            true
        }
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
        val reg = registrations[handle]
        if (reg == null) {
            onError("Unknown completion provider handle=$handle")
            return
        }
        val params = JSONObject().apply {
            put("handle", handle)
            put("uri", uri)
            put("position", JSONObject().apply {
                put("lineNumber", lineNumber)
                put("column", column)
            })
            if (context != null) {
                put("context", context)
            }
        }
        AppLogger.d(TAG, "provideCompletionItems req=$editorRequestId handle=$handle pos=$lineNumber:$column")
        val rpcId = host.sendRequestToExtension(
            extensionId = reg.extensionId,
            proxyId = RpcProxyId.EXT_HOST_LANGUAGE_FEATURES,
            method = "provideCompletionItems",
            params = params,
            onSuccess = { result ->
                inFlightByEditorReqId.remove(editorRequestId)
                AppLogger.d(TAG, "provideCompletionItems resolved req=$editorRequestId")
                onResult(result)
            },
            onError = { err ->
                inFlightByEditorReqId.remove(editorRequestId)
                AppLogger.d(TAG, "provideCompletionItems failed req=$editorRequestId err=$err")
                onError(err)
            }
        )
        if (rpcId != null) {
            inFlightByEditorReqId[editorRequestId] = InFlightRequest(reg.extensionId, rpcId)
        }
    }

    fun resolveCompletionItem(
        editorRequestId: String,
        handle: Int,
        item: JSONObject,
        onResult: (Any?) -> Unit,
        onError: (String) -> Unit
    ) {
        val reg = registrations[handle]
        if (reg == null) {
            onError("Unknown completion provider handle=$handle")
            return
        }
        val params = JSONObject().apply {
            put("handle", handle)
            put("item", item)
        }
        val rpcId = host.sendRequestToExtension(
            extensionId = reg.extensionId,
            proxyId = RpcProxyId.EXT_HOST_LANGUAGE_FEATURES,
            method = "resolveCompletionItem",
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
            editorTarget.registerCompletionProvider(
                handle = reg.handle,
                languageIds = reg.languageIds,
                triggerCharacters = reg.triggerCharacters,
                supportsResolve = reg.supportsResolve
            )
        }
    }

    fun disposeForExtension(extensionId: String) {
        val handles = registrations.values
            .filter { it.extensionId == extensionId }
            .map { it.handle }
        handles.forEach { handle ->
            registrations.remove(handle)
            editorTarget.unregisterCompletionProvider(handle)
        }
        val reqIterator = inFlightByEditorReqId.entries.iterator()
        while (reqIterator.hasNext()) {
            if (reqIterator.next().value.extensionId == extensionId) {
                reqIterator.remove()
            }
        }
    }

    fun disposeAll() {
        val handles = registrations.keys.toList()
        registrations.clear()
        handles.forEach { editorTarget.unregisterCompletionProvider(it) }
        inFlightByEditorReqId.clear()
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
