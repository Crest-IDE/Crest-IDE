package com.crestide.core.extensions

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.crestide.core.commands.CommandRegistry
import com.crestide.core.extensions.contributions.CommandContributionApplier
import com.crestide.core.extensions.host.CapabilityGranter
import com.crestide.core.extensions.host.ExtensionHost
import com.crestide.core.extensions.host.RpcProxyId
import com.crestide.core.extensions.host.RpcRequest
import com.crestide.core.extensions.host.WebViewExtensionTransport
import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.loader.ExtensionScanner
import com.crestide.core.extensions.model.ExtensionCapability
import java.io.File
import java.util.UUID

/**
 * Facade coordinating extension discovery, contribution registration, and
 * WebView worker RPC lifecycle for the IDE shell.
 */
class ExtensionSystemManager(
    context: Context,
    private val commandRegistry: CommandRegistry,
    private val onShowMessage: (String) -> Unit
) {
    val extensionsDir = File(context.filesDir, "extensions")
    val transport = WebViewExtensionTransport()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val commandApplier = CommandContributionApplier(
        commandRegistry = commandRegistry,
        onExecuteCommand = { extensionId, commandId ->
            executeExtensionCommand(extensionId, commandId)
        }
    )

    val registry = ExtensionRegistry(
        scanner = ExtensionScanner(extensionsDir),
        appliers = listOf(commandApplier)
    )

    val host = ExtensionHost(
        registry = registry,
        capabilityGranter = CapabilityGranter(),
        transport = transport
    ).apply {
        registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_WINDOW,
            method = "showMessage"
        ) { _, params ->
            val msg = params.optString("message")
            if (msg.isNotEmpty()) {
                mainHandler.post { onShowMessage(msg) }
            }
            true
        }
    }

    fun initialize(seedDemoIfEmpty: Boolean = true) {
        if (seedDemoIfEmpty) {
            seedDemoExtensionIfEmpty()
        }
        registry.refresh()
        host.onActivationEvent("*")
    }

    /**
     * Re-registers extension commands after [CommandRegistry.clear] rebuilds built-in commands.
     */
    fun reapplyCommandContributions() {
        registry.extensions.value
            .filter { it.isEnabled }
            .forEach { commandApplier.apply(it) }
    }

    fun executeExtensionCommand(extensionId: String, commandId: String) {
        host.onActivationEvent("onCommand:$commandId")
        if (!host.activate(extensionId)) return

        val req = RpcRequest(
            id = UUID.randomUUID().toString(),
            extensionId = extensionId,
            proxyId = RpcProxyId.EXT_HOST_COMMANDS.value,
            method = "execute",
            params = org.json.JSONObject().put("commandId", commandId)
        )
        transport.sendToExtension(req.toJson())
    }

    fun dispose() {
        transport.dispose()
    }

    private fun seedDemoExtensionIfEmpty() {
        val demoDir = File(extensionsDir, "crest.hello-demo")
        if (extensionsDir.exists() && (extensionsDir.listFiles()?.isNotEmpty() == true)) {
            return
        }
        demoDir.mkdirs()
        File(demoDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "crest.hello-demo",
              "name": "Crest Hello Demo",
              "version": "0.1.0",
              "description": "Sample extension verifying the Mythic WebWorker RPC pipeline.",
              "main": "main.js",
              "activationEvents": ["onCommand:demo.sayHello"],
              "capabilities": ["commands"],
              "contributes": {
                "commands": [
                  {
                    "command": "demo.sayHello",
                    "title": "Demo: Say Hello from Extension",
                    "category": "Extensions"
                  }
                ]
              }
            }
            """.trimIndent()
        )
        File(demoDir, "main.js").writeText(
            """
            exports.activate = function(context, crest) {
              crest.commands.registerCommand('demo.sayHello', function() {
                crest.window.showMessage('Hello from Crest Extension Worker!');
              });
            };
            """.trimIndent()
        )
    }
}
