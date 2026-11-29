package com.crestide.core.extensions.host

import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionState
import org.json.JSONObject
import java.util.UUID

/**
 * Coordinates lazy extension activation, crash isolation, and capability-checked
 * RPC dispatch between the IDE shell and the sandboxed extension runtime.
 */
class ExtensionHost(
    private val registry: ExtensionRegistry,
    private val capabilityGranter: CapabilityGranter,
    private val transport: ExtensionTransport? = null,
    private val onDeactivated: ((String) -> Unit)? = null
) {
    private val activeExtensionIds = linkedSetOf<String>()
    private val asyncHandlers = mutableMapOf<Pair<String, String>, AsyncRpcHandler>()
    private val authTokens = mutableMapOf<String, String>()
    private val pendingActivations = mutableMapOf<String, String>()

    fun interface RpcHandler {
        fun handle(extensionId: String, params: JSONObject): Any?
    }

    fun interface AsyncRpcHandler {
        fun handle(
            extensionId: String,
            params: JSONObject,
            resolve: (Any?) -> Unit,
            reject: (String) -> Unit
        )
    }

    init {
        transport?.setIncomingHandler { raw ->
            if (handleIncomingResponse(raw)) return@setIncomingHandler
            dispatchIncomingRpc(raw) { response ->
                transport.sendToExtension(response.toJson())
            }
        }
    }

    /**
     * Registers a synchronous capability-guarded handler for `(proxyId, method)`.
     */
    fun registerHandler(
        proxyId: RpcProxyId,
        method: String,
        requiredCapability: ExtensionCapability? = null,
        handler: RpcHandler
    ) {
        registerAsyncHandler(proxyId, method, requiredCapability) { extId, params, resolve, reject ->
            runCatching { handler.handle(extId, params) }
                .onSuccess(resolve)
                .onFailure { reject(it.message ?: "RPC execution error") }
        }
    }

    /**
     * Registers an asynchronous capability-guarded handler (e.g. for WebView callbacks).
     */
    fun registerAsyncHandler(
        proxyId: RpcProxyId,
        method: String,
        requiredCapability: ExtensionCapability? = null,
        handler: AsyncRpcHandler
    ) {
        asyncHandlers[proxyId.value to method] = AsyncRpcHandler { extId, params, resolve, reject ->
            if (requiredCapability != null) {
                val ext = registry.getById(extId)
                    ?: return@AsyncRpcHandler reject("Unknown extension '$extId'")
                try {
                    capabilityGranter.requireCapability(ext, requiredCapability)
                } catch (e: SecurityException) {
                    return@AsyncRpcHandler reject(e.message ?: "Permission denied")
                }
            }
            handler.handle(extId, params, resolve, reject)
        }
    }

    /**
     * Broadcasts a one-way event notification to all currently active extensions.
     */
    fun broadcastEvent(proxyId: RpcProxyId, method: String, params: JSONObject = JSONObject()) {
        val activeTransport = transport ?: return
        val targets = synchronized(this) { activeExtensionIds.toList() }
        targets.forEach { extId ->
            val req = RpcRequest(
                id = UUID.randomUUID().toString(),
                extensionId = extId,
                proxyId = proxyId.value,
                method = method,
                params = params
            )
            runCatching { activeTransport.sendToExtension(req.toJson()) }
        }
    }

    /**
     * Lazily activates all enabled extensions matching [event] (e.g. `onLanguage:python`,
     * `onCommand:myExt.run`, or `*`).
     */
    @Synchronized
    fun onActivationEvent(event: String) {
        val candidates = registry.findByActivationEvent(event) + registry.findByActivationEvent("*")
        candidates.distinctBy { it.id }.forEach { ext ->
            activate(ext.id)
        }
    }

    @Synchronized
    fun activate(extensionId: String): Boolean {
        if (extensionId in activeExtensionIds) return true
        val ext = registry.getById(extensionId) ?: return false
        if (!ext.isEnabled) return false

        return runCatching {
            val activeTransport = transport
            if (ext.manifest.hasScriptEntrypoint && activeTransport != null) {
                val mainRelPath = ext.manifest.main!!
                val canonicalRoot = ext.rootDir.canonicalFile
                val mainFile = java.io.File(ext.rootDir, mainRelPath).canonicalFile
                require(mainFile.toPath().startsWith(canonicalRoot.toPath())) {
                    "Extension entrypoint escapes root directory: $mainRelPath"
                }
                val sourceCode = if (mainFile.exists() && mainFile.isFile) {
                    mainFile.readText()
                } else {
                    throw IllegalStateException("Missing extension entrypoint: $mainRelPath")
                }
                val rpcId = UUID.randomUUID().toString()
                val token = UUID.randomUUID().toString()
                authTokens[ext.id] = token
                pendingActivations[rpcId] = ext.id
                val req = RpcRequest(
                    id = rpcId,
                    extensionId = ext.id,
                    proxyId = RpcProxyId.EXT_HOST_LIFECYCLE.value,
                    method = "activate",
                    params = JSONObject().apply {
                        put("extensionPath", canonicalRoot.absolutePath)
                        put("main", mainRelPath)
                        put("source", sourceCode)
                        put("token", token)
                        put("hasNetwork", ExtensionCapability.NETWORK in ext.manifest.capabilities)
                    }
                )
                activeTransport.sendToExtension(req.toJson())
            }
            activeExtensionIds.add(ext.id)
            registry.updateState(ext.id, ExtensionState.ACTIVE)
            true
        }.getOrElse { err ->
            authTokens.remove(ext.id)
            registry.updateState(ext.id, ExtensionState.ERROR, err.message ?: "Activation failed")
            false
        }
    }

    @Synchronized
    fun deactivate(extensionId: String) {
        if (!activeExtensionIds.remove(extensionId)) return
        authTokens.remove(extensionId)
        val activeTransport = transport
        if (activeTransport != null) {
            val req = RpcRequest(
                id = UUID.randomUUID().toString(),
                extensionId = extensionId,
                proxyId = RpcProxyId.EXT_HOST_LIFECYCLE.value,
                method = "deactivate"
            )
            runCatching { activeTransport.sendToExtension(req.toJson()) }
        }
        runCatching { onDeactivated?.invoke(extensionId) }
        registry.updateState(extensionId, ExtensionState.DISABLED)
    }

    @Synchronized
    private fun handleIncomingResponse(rawJson: String): Boolean {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return false
        if (obj.has("method") || obj.has("proxy")) return false
        val id = obj.optString("id")
        if (id.isEmpty()) return false
        val extId = pendingActivations.remove(id) ?: return true
        val errorObj = obj.optJSONObject("error")
        if (errorObj != null) {
            activeExtensionIds.remove(extId)
            authTokens.remove(extId)
            registry.updateState(
                extId,
                ExtensionState.ERROR,
                errorObj.optString("message", "Activation failed in worker")
            )
        }
        return true
    }

    fun dispatchIncomingRpc(rawJson: String, onResponse: (RpcResponse) -> Unit) {
        val request = runCatching { RpcRequest.fromJson(rawJson) }.getOrElse { err ->
            onResponse(RpcResponse(id = "", error = "Malformed RPC request: ${err.message}"))
            return
        }

        val expectedToken = synchronized(this) { authTokens[request.extensionId] }
        if (expectedToken != null && request.authToken != expectedToken) {
            onResponse(
                RpcResponse(
                    id = request.id,
                    error = "Invalid RPC auth token for extension '${request.extensionId}'"
                )
            )
            return
        }

        val handler = asyncHandlers[request.proxyId to request.method]
        if (handler == null) {
            onResponse(
                RpcResponse(
                    id = request.id,
                    error = "No RPC handler for ${request.proxyId}.${request.method}"
                )
            )
            return
        }

        runCatching {
            handler.handle(
                request.extensionId,
                request.params,
                { result -> onResponse(RpcResponse(id = request.id, result = result)) },
                { errorMsg -> onResponse(RpcResponse(id = request.id, error = errorMsg)) }
            )
        }.onFailure { err ->
            onResponse(RpcResponse(id = request.id, error = err.message ?: "RPC execution error"))
        }
    }

    fun handleIncomingRpc(rawJson: String): RpcResponse {
        var syncResponse: RpcResponse? = null
        dispatchIncomingRpc(rawJson) { syncResponse = it }
        return syncResponse ?: RpcResponse(id = "", error = "Async RPC did not complete synchronously")
    }
}
