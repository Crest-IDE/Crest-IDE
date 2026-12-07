package com.crestide.core.extensions.host

import org.json.JSONObject

/**
 * Typed proxy identifiers modeled after VS Code's `ProxyIdentifier`.
 * Keeps MainThread <-> ExtensionHost RPC calls strongly grouped by domain.
 */
enum class RpcProxyId(val value: String) {
    MAIN_THREAD_COMMANDS("MainThreadCommands"),
    MAIN_THREAD_WINDOW("MainThreadWindow"),
    MAIN_THREAD_EDITOR("MainThreadEditor"),
    MAIN_THREAD_WORKSPACE("MainThreadWorkspace"),
    MAIN_THREAD_PROCESS("MainThreadProcess"),
    MAIN_THREAD_LANGUAGE_FEATURES("MainThreadLanguageFeatures"),
    MAIN_THREAD_DIAGNOSTICS("MainThreadDiagnostics"),
    EXT_HOST_LIFECYCLE("ExtHostLifecycle"),
    EXT_HOST_COMMANDS("ExtHostCommands"),
    EXT_HOST_EDITOR("ExtHostEditor"),
    EXT_HOST_PROCESS("ExtHostProcess"),
    EXT_HOST_LANGUAGE_FEATURES("ExtHostLanguageFeatures")
}

data class RpcRequest(
    val id: String,
    val extensionId: String,
    val proxyId: String,
    val method: String,
    val params: JSONObject = JSONObject(),
    val authToken: String? = null
) {
    fun toJson(): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("extensionId", extensionId)
        put("proxy", proxyId)
        put("method", method)
        put("params", params)
        if (authToken != null) {
            put("token", authToken)
        }
    }.toString()

    companion object {
        fun fromJson(raw: String): RpcRequest {
            val obj = JSONObject(raw)
            return RpcRequest(
                id = obj.getString("id"),
                extensionId = obj.getString("extensionId"),
                proxyId = obj.getString("proxy"),
                method = obj.getString("method"),
                params = obj.optJSONObject("params") ?: JSONObject(),
                authToken = obj.optString("token").takeIf { it.isNotEmpty() }
            )
        }
    }
}

data class RpcResponse(
    val id: String,
    val result: Any? = null,
    val error: String? = null
) {
    fun toJson(): String = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        if (error != null) {
            put("error", JSONObject().put("message", error))
        } else {
            put("result", result ?: JSONObject.NULL)
        }
    }.toString()
}

/**
 * Transport abstraction between [ExtensionHost] and the underlying JS/WASM runtime
 * (e.g., WebView WebWorker, QuickJS, or rootfs Node process).
 */
interface ExtensionTransport {
    fun sendToExtension(messageJson: String)
    fun setIncomingHandler(handler: (messageJson: String) -> Unit)
    fun dispose()
}
