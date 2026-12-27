package com.crestide.core.extensions.host

import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.logger.AppLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
    private val onDeactivated: ((String) -> Unit)? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val rpcScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val activeExtensionIds = linkedSetOf<String>()
    private val asyncHandlers = mutableMapOf<Pair<String, String>, AsyncRpcHandler>()
    private val authTokens = mutableMapOf<String, String>()
    private val pendingActivations = mutableMapOf<String, String>()
    private val pendingOutgoingRequests = java.util.concurrent.ConcurrentHashMap<String, OutgoingCallback>()

    /** Default deadline for host -> extension requests so a hung callback cannot leak a pending entry. */
    var requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS

    private data class OutgoingCallback(
        val extensionId: String,
        val onSuccess: (Any?) -> Unit,
        val onError: (String) -> Unit
    )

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
            rpcScope.launch {
                if (handleIncomingControlOrResponse(raw)) return@launch
                dispatchIncomingRpc(raw) { response ->
                    transport.sendToExtension(response.toJson())
                }
            }
        }
    }

    fun dispose() {
        rpcScope.cancel()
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
        if (targets.isEmpty()) return
        AppLogger.d(TAG, "Broadcasting ${proxyId.value}.$method to ${targets.size} active extension(s)")
        targets.forEach { extId ->
            val req = RpcRequest(
                id = UUID.randomUUID().toString(),
                extensionId = extId,
                proxyId = proxyId.value,
                method = method,
                params = params
            )
            runCatching { activeTransport.sendToExtension(req.toJson()) }
                .onFailure { err ->
                    AppLogger.w(TAG, "Broadcast ${proxyId.value}.$method failed for '$extId': ${err.message}")
                }
        }
    }

    /**
     * Sends a one-way event notification to a single active extension.
     */
    fun sendEventToExtension(
        extensionId: String,
        proxyId: RpcProxyId,
        method: String,
        params: JSONObject = JSONObject()
    ) {
        val activeTransport = transport ?: return
        val isActive = synchronized(this) { extensionId in activeExtensionIds }
        if (!isActive) return
        val req = RpcRequest(
            id = UUID.randomUUID().toString(),
            extensionId = extensionId,
            proxyId = proxyId.value,
            method = method,
            params = params
        )
        runCatching { activeTransport.sendToExtension(req.toJson()) }
            .onFailure { err ->
                AppLogger.w(TAG, "Event ${proxyId.value}.$method failed for '$extensionId': ${err.message}")
            }
    }

    /**
     * Sends an RPC request to a single active extension and invokes [onSuccess] or [onError]
     * when the extension responds. Returns the generated request ID, or null if not active.
     */
    fun sendRequestToExtension(
        extensionId: String,
        proxyId: RpcProxyId,
        method: String,
        params: JSONObject = JSONObject(),
        timeoutMs: Long = requestTimeoutMs,
        onSuccess: (Any?) -> Unit,
        onError: (String) -> Unit
    ): String? {
        val activeTransport = transport ?: run {
            onError("Extension transport is not attached")
            return null
        }
        val isActive = synchronized(this) { extensionId in activeExtensionIds }
        if (!isActive) {
            onError("Extension '$extensionId' is not active")
            return null
        }
        val requestId = UUID.randomUUID().toString()
        pendingOutgoingRequests[requestId] = OutgoingCallback(extensionId, onSuccess, onError)
        val req = RpcRequest(
            id = requestId,
            extensionId = extensionId,
            proxyId = proxyId.value,
            method = method,
            params = params
        )
        runCatching { activeTransport.sendToExtension(req.toJson()) }
            .onFailure { err ->
                pendingOutgoingRequests.remove(requestId)
                onError(err.message ?: "Failed to send RPC request")
            }
        if (timeoutMs > 0) {
            scheduleRequestTimeout(requestId, timeoutMs)
        }
        return requestId
    }

    private fun scheduleRequestTimeout(requestId: String, timeoutMs: Long) {
        rpcScope.launch {
            kotlinx.coroutines.delay(timeoutMs)
            val pending = pendingOutgoingRequests.remove(requestId) ?: return@launch
            AppLogger.w(TAG, "RPC request timed out for '${pending.extensionId}' (${timeoutMs}ms)")
            runCatching { pending.onError("RPC request timed out after ${timeoutMs}ms") }
        }
    }

    /**
     * Cancels a pending outgoing request locally without waiting for the extension to reply.
     */
    fun cancelOutgoingRequest(requestId: String) {
        val pending = pendingOutgoingRequests.remove(requestId) ?: return
        pending.onError("Cancelled")
    }

    /**
     * Lazily activates all enabled extensions matching [event] (e.g. `onLanguage:python`,
     * `onCommand:myExt.run`, or `*`).
     */
    @Synchronized
    fun onActivationEvent(event: String) {
        val candidates = (registry.findByActivationEvent(event) + registry.findByActivationEvent("*"))
            .distinctBy { it.id }
        if (candidates.isNotEmpty()) {
            AppLogger.d(TAG, "Activation event '$event' matched ${candidates.joinToString { it.id }}")
        }
        candidates.forEach { ext ->
            activate(ext.id)
        }
    }

    @Synchronized
    fun activate(extensionId: String): Boolean {
        if (extensionId in activeExtensionIds) {
            AppLogger.d(TAG, "Skipping activate('$extensionId'): already active")
            return true
        }
        val ext = registry.getById(extensionId) ?: run {
            AppLogger.w(TAG, "Cannot activate unknown extension '$extensionId'")
            return false
        }
        if (!ext.isEnabled) {
            AppLogger.d(TAG, "Skipping activate('$extensionId'): extension is disabled (state=${ext.state})")
            return false
        }

        AppLogger.i(TAG, "Activating extension '${ext.id}' (main=${ext.manifest.main ?: "none"})")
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
                AppLogger.d(TAG, "Dispatching worker activate RPC for '${ext.id}' (rpcId=$rpcId, bytes=${sourceCode.length})")
                activeTransport.sendToExtension(req.toJson())
            }
            activeExtensionIds.add(ext.id)
            registry.updateState(ext.id, ExtensionState.ACTIVE)
            true
        }.getOrElse { err ->
            AppLogger.e(TAG, "Activation failed for '${ext.id}': ${err.message}")
            authTokens.remove(ext.id)
            registry.updateState(ext.id, ExtensionState.ERROR, err.message ?: "Activation failed")
            false
        }
    }

    @Synchronized
    fun deactivate(extensionId: String) {
        if (!activeExtensionIds.remove(extensionId)) return
        AppLogger.i(TAG, "Deactivating extension '$extensionId'")
        authTokens.remove(extensionId)
        pendingActivations.entries.removeAll { it.value == extensionId }
        val iterator = pendingOutgoingRequests.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.extensionId == extensionId) {
                iterator.remove()
                runCatching { entry.value.onError("Extension '$extensionId' deactivated") }
            }
        }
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
    fun deactivateAll() {
        val active = activeExtensionIds.toList()
        if (active.isEmpty()) return
        AppLogger.i(TAG, "Deactivating all ${active.size} active extension(s) for reload")
        active.forEach { deactivate(it) }
        pendingActivations.clear()
        authTokens.clear()
    }

    @Synchronized
    fun reportWorkerError(extensionId: String?, message: String) {
        AppLogger.e(TAG, "Worker error${if (!extensionId.isNullOrEmpty()) " [$extensionId]" else ""}: $message")
        val targetIds = if (!extensionId.isNullOrEmpty()) {
            listOf(extensionId)
        } else {
            activeExtensionIds.filter { id ->
                registry.getById(id)?.manifest?.hasScriptEntrypoint == true
            }
        }
        // The worker may still be alive after an extension-scoped crash, so fail pending
        // host -> extension requests explicitly instead of leaving them to time out.
        val iterator = pendingOutgoingRequests.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.extensionId in targetIds) {
                iterator.remove()
                runCatching { entry.value.onError("Extension crashed: $message") }
            }
        }
        targetIds.forEach { id ->
            activeExtensionIds.remove(id)
            authTokens.remove(id)
            pendingActivations.entries.removeAll { it.value == id }
            runCatching { onDeactivated?.invoke(id) }
            registry.updateState(id, ExtensionState.ERROR, message)
        }
    }

    @Synchronized
    private fun handleIncomingControlOrResponse(rawJson: String): Boolean {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return false
        if (obj.optBoolean("__workerLog", false)) {
            val level = obj.optString("level", "info")
            val message = obj.optString("message", "")
            when (level) {
                "error" -> AppLogger.e(WORKER_TAG, message)
                "warn" -> AppLogger.w(WORKER_TAG, message)
                else -> AppLogger.d(WORKER_TAG, message)
            }
            return true
        }
        if (obj.optBoolean("__workerError", false)) {
            val extId = obj.optString("extensionId").takeIf { it.isNotEmpty() }
            val message = obj.optString("message", "Uncaught extension worker error")
            reportWorkerError(extId, message)
            return true
        }
        if (obj.has("method") || obj.has("proxy")) return false
        val id = obj.optString("id")
        if (id.isEmpty()) return false
        val outgoing = pendingOutgoingRequests.remove(id)
        if (outgoing != null) {
            val errorObj = obj.optJSONObject("error")
            if (errorObj != null) {
                outgoing.onError(errorObj.optString("message", "Extension RPC error"))
            } else {
                outgoing.onSuccess(obj.opt("result"))
            }
            return true
        }
        val extId = pendingActivations.remove(id) ?: return true
        val errorObj = obj.optJSONObject("error")
        if (errorObj != null) {
            val errMsg = errorObj.optString("message", "Activation failed in worker")
            AppLogger.e(TAG, "Worker rejected activation for '$extId': $errMsg")
            activeExtensionIds.remove(extId)
            authTokens.remove(extId)
            registry.updateState(extId, ExtensionState.ERROR, errMsg)
        } else {
            AppLogger.i(TAG, "Worker confirmed activation for '$extId' (rpcId=$id)")
        }
        return true
    }

    fun dispatchIncomingRpc(rawJson: String, onResponse: (RpcResponse) -> Unit) {
        val request = runCatching { RpcRequest.fromJson(rawJson) }.getOrElse { err ->
            AppLogger.w(TAG, "Malformed incoming RPC: ${err.message}")
            onResponse(RpcResponse(id = "", error = "Malformed RPC request: ${err.message}"))
            return
        }

        val expectedToken = synchronized(this) { authTokens[request.extensionId] }
        if (expectedToken != null && request.authToken != expectedToken) {
            AppLogger.w(TAG, "Rejected RPC ${request.proxyId}.${request.method} from '${request.extensionId}': invalid auth token")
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
            AppLogger.w(TAG, "No RPC handler registered for ${request.proxyId}.${request.method} (ext='${request.extensionId}')")
            onResponse(
                RpcResponse(
                    id = request.id,
                    error = "No RPC handler for ${request.proxyId}.${request.method}"
                )
            )
            return
        }

        AppLogger.d(TAG, "RPC dispatch '${request.extensionId}' -> ${request.proxyId}.${request.method}")
        runCatching {
            handler.handle(
                request.extensionId,
                request.params,
                { result -> onResponse(RpcResponse(id = request.id, result = result)) },
                { errorMsg ->
                    AppLogger.w(TAG, "RPC error ${request.proxyId}.${request.method} for '${request.extensionId}': $errorMsg")
                    onResponse(RpcResponse(id = request.id, error = errorMsg))
                }
            )
        }.onFailure { err ->
            AppLogger.e(TAG, "Unhandled exception in ${request.proxyId}.${request.method}: ${err.message}")
            onResponse(RpcResponse(id = request.id, error = err.message ?: "RPC execution error"))
        }
    }

    fun handleIncomingRpc(rawJson: String): RpcResponse {
        var syncResponse: RpcResponse? = null
        dispatchIncomingRpc(rawJson) { syncResponse = it }
        return syncResponse ?: RpcResponse(id = "", error = "Async RPC did not complete synchronously")
    }

    private companion object {
        const val TAG = "ExtHost"
        const val WORKER_TAG = "ExtWorker"
        const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L
    }
}
