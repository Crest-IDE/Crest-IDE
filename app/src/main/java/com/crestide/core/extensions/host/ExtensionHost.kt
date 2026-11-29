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
    private val transport: ExtensionTransport? = null
) {
    private val activeExtensionIds = linkedSetOf<String>()
    private val handlers = mutableMapOf<Pair<String, String>, RpcHandler>()

    fun interface RpcHandler {
        fun handle(extensionId: String, params: JSONObject): Any?
    }

    init {
        transport?.setIncomingHandler { raw ->
            val response = handleIncomingRpc(raw)
            transport.sendToExtension(response.toJson())
        }
    }

    /**
     * Registers a capability-guarded handler for a specific `(proxyId, method)` pair.
     */
    fun registerHandler(
        proxyId: RpcProxyId,
        method: String,
        requiredCapability: ExtensionCapability? = null,
        handler: RpcHandler
    ) {
        handlers[proxyId.value to method] = RpcHandler { extId, params ->
            if (requiredCapability != null) {
                val ext = registry.getById(extId)
                    ?: throw IllegalStateException("Unknown extension '$extId'")
                capabilityGranter.requireCapability(ext, requiredCapability)
            }
            handler.handle(extId, params)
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
                val mainFile = java.io.File(ext.rootDir, mainRelPath)
                val sourceCode = if (mainFile.exists() && mainFile.isFile) {
                    mainFile.readText()
                } else {
                    throw IllegalStateException("Missing extension entrypoint: $mainRelPath")
                }
                val req = RpcRequest(
                    id = UUID.randomUUID().toString(),
                    extensionId = ext.id,
                    proxyId = RpcProxyId.EXT_HOST_LIFECYCLE.value,
                    method = "activate",
                    params = JSONObject().apply {
                        put("extensionPath", ext.rootDir.absolutePath)
                        put("main", mainRelPath)
                        put("source", sourceCode)
                    }
                )
                activeTransport.sendToExtension(req.toJson())
            }
            activeExtensionIds.add(ext.id)
            registry.updateState(ext.id, ExtensionState.ACTIVE)
            true
        }.getOrElse { err ->
            registry.updateState(ext.id, ExtensionState.ERROR, err.message ?: "Activation failed")
            false
        }
    }

    @Synchronized
    fun deactivate(extensionId: String) {
        if (!activeExtensionIds.remove(extensionId)) return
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
        registry.updateState(extensionId, ExtensionState.DISABLED)
    }

    fun handleIncomingRpc(rawJson: String): RpcResponse {
        val request = runCatching { RpcRequest.fromJson(rawJson) }.getOrElse { err ->
            return RpcResponse(id = "", error = "Malformed RPC request: ${err.message}")
        }

        val handler = handlers[request.proxyId to request.method]
            ?: return RpcResponse(
                id = request.id,
                error = "No RPC handler for ${request.proxyId}.${request.method}"
            )

        return runCatching {
            val result = handler.handle(request.extensionId, request.params)
            RpcResponse(id = request.id, result = result)
        }.getOrElse { err ->
            RpcResponse(id = request.id, error = err.message ?: "RPC execution error")
        }
    }
}
