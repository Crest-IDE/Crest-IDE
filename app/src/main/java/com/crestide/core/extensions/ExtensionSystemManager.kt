package com.crestide.core.extensions

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.crestide.core.commands.CommandRegistry
import com.crestide.core.extensions.contributions.CommandContributionApplier
import com.crestide.core.extensions.host.CapabilityGranter
import com.crestide.core.extensions.host.EditorRpcHandler
import com.crestide.core.extensions.host.ExtensionHost
import com.crestide.core.extensions.host.RpcProxyId
import com.crestide.core.extensions.host.RpcRequest
import com.crestide.core.extensions.host.WebViewExtensionTransport
import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.loader.ExtensionScanner
import com.crestide.core.extensions.loader.ExtensionStateStore
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.logger.AppLogger
import com.crestide.editor.MythicBridge
import org.json.JSONObject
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
    private val stateStore = ExtensionStateStore(extensionsDir)
    val transport = WebViewExtensionTransport()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingChangeRunnable: Runnable? = null
    @Volatile
    private var lastActiveLanguageId: String? = null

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
        transport = transport,
        onDeactivated = { extId ->
            AppLogger.d(TAG, "Cleaning up editor decorations for deactivated extension '$extId'")
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView() ?: return@post
                val js = "if (window.CrestEditorAPI && window.CrestEditorAPI.disposeExtensionDecorations) { " +
                    "window.CrestEditorAPI.disposeExtensionDecorations(" + JSONObject.quote(extId) + "); }"
                wv.evaluateJavascript(js, null)
            }
        }
    ).apply {
        registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_COMMANDS,
            method = "execute",
            requiredCapability = ExtensionCapability.COMMANDS
        ) { _, params, resolve, reject ->
            val commandId = params.optString("commandId")
            if (commandId.isEmpty()) {
                reject("Missing 'commandId'")
                return@registerAsyncHandler
            }
            mainHandler.post {
                val cmd = commandRegistry.getCommands().firstOrNull { it.id == commandId }
                if (cmd == null) {
                    reject("Unknown command '$commandId'")
                } else {
                    commandRegistry.execute(cmd)
                    resolve(true)
                }
            }
        }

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

        registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "getText",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { _, _, resolve, reject ->
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    MythicBridge.getContent(wv) { content -> resolve(content) }
                }
            }
        }

        registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "setText",
            requiredCapability = ExtensionCapability.EDITOR_EDIT
        ) { _, params, resolve, reject ->
            val text = params.optString("text", "")
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    val js = "if (window.CrestEditorAPI && window.CrestEditorAPI.setValue) { " +
                        "window.CrestEditorAPI.setValue(" + JSONObject.quote(text) + "); }"
                    wv.evaluateJavascript(js) { resolve(true) }
                }
            }
        }

        registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "insertText",
            requiredCapability = ExtensionCapability.EDITOR_EDIT
        ) { _, params, resolve, reject ->
            val text = params.optString("text", "")
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    MythicBridge.typeText(wv, text)
                    resolve(true)
                }
            }
        }

        registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "applyEdits",
            requiredCapability = ExtensionCapability.EDITOR_EDIT
        ) { _, params, resolve, reject ->
            val edits = params.optJSONArray("edits")
            if (edits == null) {
                reject("Missing 'edits' array")
                return@registerAsyncHandler
            }
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    val js = "if (window.CrestEditorAPI && window.CrestEditorAPI.applyEdits) { " +
                        "window.CrestEditorAPI.applyEdits(JSON.parse(" + JSONObject.quote(edits.toString()) + ")); }"
                    wv.evaluateJavascript(js) { resolve(true) }
                }
            }
        }

        registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "setDecorations",
            requiredCapability = ExtensionCapability.EDITOR_DECORATIONS
        ) { extId, params, resolve, reject ->
            val key = params.optString("key", "default")
            val items = params.optJSONArray("items") ?: org.json.JSONArray()
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    val js = "if (window.CrestEditorAPI && window.CrestEditorAPI.setDecorations) { " +
                        "window.CrestEditorAPI.setDecorations(" +
                        JSONObject.quote(extId) + ", " +
                        JSONObject.quote(key) + ", " +
                        "JSON.parse(" + JSONObject.quote(items.toString()) + ")); }"
                    wv.evaluateJavascript(js) { resolve(true) }
                }
            }
        }

        registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "clearDecorations",
            requiredCapability = ExtensionCapability.EDITOR_DECORATIONS
        ) { extId, params, resolve, reject ->
            val key = params.optString("key", "default")
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    val js = "if (window.CrestEditorAPI && window.CrestEditorAPI.clearDecorations) { " +
                        "window.CrestEditorAPI.clearDecorations(" +
                        JSONObject.quote(extId) + ", " +
                        JSONObject.quote(key) + "); }"
                    wv.evaluateJavascript(js) { resolve(true) }
                }
            }
        }

        EditorRpcHandler.register(this, mainHandler)
    }

    fun notifyDocumentChanged(filePath: String, versionId: Int) {
        pendingChangeRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            AppLogger.d(TAG, "Broadcasting onDidChange path='$filePath' version=$versionId")
            host.broadcastEvent(
                proxyId = RpcProxyId.EXT_HOST_EDITOR,
                method = "onDidChange",
                params = JSONObject().apply {
                    put("filePath", filePath)
                    put("versionId", versionId)
                }
            )
        }
        pendingChangeRunnable = runnable
        mainHandler.postDelayed(runnable, 150L)
    }

    fun notifyDocumentOpened(filePath: String, languageId: String) {
        lastActiveLanguageId = languageId.takeIf { it.isNotEmpty() }
        AppLogger.d(TAG, "Document opened path='$filePath' language='$languageId'")
        if (languageId.isNotEmpty()) {
            host.onActivationEvent("onLanguage:$languageId")
        }
        host.broadcastEvent(
            proxyId = RpcProxyId.EXT_HOST_EDITOR,
            method = "onDidOpen",
            params = JSONObject().apply {
                put("filePath", filePath)
                put("languageId", languageId)
            }
        )
    }

    fun notifyDocumentSaved(filePath: String) {
        AppLogger.d(TAG, "Broadcasting onDidSave for '$filePath'")
        host.broadcastEvent(
            proxyId = RpcProxyId.EXT_HOST_EDITOR,
            method = "onDidSave",
            params = JSONObject().apply {
                put("filePath", filePath)
            }
        )
    }

    fun initialize(seedDemoIfEmpty: Boolean = true) {
        AppLogger.i(TAG, "Initializing extension system (root=${extensionsDir.absolutePath})")
        if (seedDemoIfEmpty) {
            seedDemoExtensionIfEmpty()
        }
        val disabledIds = stateStore.loadDisabledIds()
        registry.refresh(disabledIds)
        val loaded = registry.extensions.value
        AppLogger.i(TAG, "Initialized ${loaded.size} extension(s): ${loaded.joinToString { "${it.id}(${it.state})" }}")
        host.onActivationEvent("*")
    }

    /**
     * Persists enable/disable state and updates runtime activation + contributions.
     */
    fun setExtensionEnabled(extensionId: String, enabled: Boolean) {
        AppLogger.i(TAG, "Setting extension '$extensionId' enabled=$enabled")
        stateStore.setDisabled(extensionId, disabled = !enabled)
        if (enabled) {
            registry.updateState(extensionId, ExtensionState.INSTALLED)
            host.activate(extensionId)
        } else {
            host.deactivate(extensionId)
            registry.updateState(extensionId, ExtensionState.DISABLED)
        }
    }

    /**
     * Cleanly tears down active extensions and the WebWorker isolate, re-scans disk with
     * persisted disabled state, and re-fires startup/language activation events (Zed reload pattern).
     */
    fun reload() {
        AppLogger.i(TAG, "Reloading extension system...")
        host.deactivateAll()
        transport.resetWorker()
        val disabledIds = stateStore.loadDisabledIds()
        registry.refresh(disabledIds)
        host.onActivationEvent("*")
        lastActiveLanguageId?.let { lang ->
            host.onActivationEvent("onLanguage:$lang")
        }
        val loaded = registry.extensions.value
        AppLogger.i(TAG, "Reload complete: ${loaded.size} extension(s): ${loaded.joinToString { "${it.id}(${it.state})" }}")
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
        AppLogger.i(TAG, "Executing command '$commandId' for extension '$extensionId'")
        host.onActivationEvent("onCommand:$commandId")
        if (!host.activate(extensionId)) {
            AppLogger.w(TAG, "Failed to activate extension '$extensionId' for command '$commandId'")
            return
        }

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
        AppLogger.i(TAG, "Disposing extension system")
        pendingChangeRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingChangeRunnable = null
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

    private companion object {
        const val TAG = "ExtensionSystem"
    }
}
