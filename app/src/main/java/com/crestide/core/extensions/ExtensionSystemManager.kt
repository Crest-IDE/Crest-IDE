package com.crestide.core.extensions

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.crestide.core.commands.CommandRegistry
import com.crestide.core.diagnostics.MarkerService
import com.crestide.core.extensions.contributions.CommandContributionApplier
import com.crestide.core.extensions.contributions.ThemeContributionApplier
import com.crestide.core.extensions.contributions.ThemeRegistry
import com.crestide.core.extensions.host.CapabilityGranter
import com.crestide.core.extensions.host.DiagnosticsRpcHandler
import com.crestide.core.extensions.host.EditorLanguageFeatureTarget
import com.crestide.core.extensions.host.EditorRpcHandler
import com.crestide.core.extensions.host.ExtensionHost
import com.crestide.core.extensions.host.LanguageFeaturesRpcHandler
import com.crestide.core.extensions.host.ProcessRpcHandler
import com.crestide.core.extensions.host.RpcProxyId
import com.crestide.core.extensions.host.RpcRequest
import com.crestide.core.extensions.host.WebViewExtensionTransport
import com.crestide.core.extensions.host.WorkspaceRpcHandler
import com.crestide.core.extensions.loader.CpmExtensionInstaller
import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.loader.ExtensionScanner
import com.crestide.core.extensions.loader.ExtensionStateStore
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionManifest
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.logger.AppLogger
import com.crestide.editor.MythicBridge
import com.crestide.runtime.RootfsManager
import com.crestide.workspace.WorkspaceManager
import org.json.JSONObject
import java.io.File
import java.io.InputStream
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
    private val appContext = context.applicationContext
    val extensionsDir = File(context.filesDir, "extensions")
    private val stateStore = ExtensionStateStore(extensionsDir)
    val transport = WebViewExtensionTransport()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingChangeRunnable: Runnable? = null
    @Volatile
    private var lastActiveLanguageId: String? = null
    @Volatile
    private var lastActiveFilePath: String? = null

    private val commandApplier = CommandContributionApplier(
        commandRegistry = commandRegistry,
        onExecuteCommand = { extensionId, commandId ->
            executeExtensionCommand(extensionId, commandId)
        }
    )

    val themeRegistry = ThemeRegistry()

    val registry = ExtensionRegistry(
        scanner = ExtensionScanner(extensionsDir),
        appliers = listOf(commandApplier, ThemeContributionApplier(themeRegistry))
    )

    val processRpcHandler = ProcessRpcHandler { command, _, _ ->
        RootfsManager(appContext).createProcessBuilder(command)
    }

    val markerService = MarkerService()
    private val diagnosticsRpcHandler = DiagnosticsRpcHandler(markerService)
    private var disposeMarkerListener: (() -> Unit)? = null

    private lateinit var _languageFeaturesHandler: LanguageFeaturesRpcHandler
    val languageFeaturesHandler: LanguageFeaturesRpcHandler
        get() = _languageFeaturesHandler

    val host = ExtensionHost(
        registry = registry,
        capabilityGranter = CapabilityGranter(),
        transport = transport,
        onDeactivated = { extId ->
            AppLogger.d(TAG, "Cleaning up editor decorations, processes, and providers for deactivated extension '$extId'")
            processRpcHandler.disposeForExtension(extId)
            diagnosticsRpcHandler.disposeForExtension(extId)
            _languageFeaturesHandler.disposeForExtension(extId)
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

        EditorRpcHandler.register(this, mainHandler)
        WorkspaceRpcHandler.register(this) { WorkspaceManager.getWorkspaceDir(appContext) }
        processRpcHandler.register(this)
        diagnosticsRpcHandler.register(this)
        disposeMarkerListener = markerService.addListener { changedUris ->
            val activePath = lastActiveFilePath ?: return@addListener
            if (activePath in changedUris) {
                val markersJson = markerService.readJsonForUri(activePath)
                mainHandler.post {
                    MythicBridge.setDiagnostics(MythicBridge.getActiveWebView(), activePath, markersJson)
                }
            }
        }
        _languageFeaturesHandler = LanguageFeaturesRpcHandler(
            host = this,
            editorTarget = object : EditorLanguageFeatureTarget {
                override fun registerCompletionProvider(
                    handle: Int,
                    languageIds: List<String>,
                    triggerCharacters: List<String>,
                    supportsResolve: Boolean
                ) {
                    MythicBridge.registerCompletionProvider(
                        MythicBridge.getActiveWebView(),
                        handle,
                        languageIds,
                        triggerCharacters,
                        supportsResolve
                    )
                }

                override fun unregisterCompletionProvider(handle: Int) {
                    MythicBridge.unregisterCompletionProvider(MythicBridge.getActiveWebView(), handle)
                }
            }
        ).also { it.register() }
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
        lastActiveFilePath = MarkerService.normalizeUri(filePath).takeIf { it.isNotEmpty() }
        AppLogger.d(TAG, "Document opened path='$filePath' language='$languageId'")
        lastActiveFilePath?.let { normPath ->
            val markersJson = markerService.readJsonForUri(normPath)
            mainHandler.post {
                MythicBridge.setDiagnostics(MythicBridge.getActiveWebView(), normPath, markersJson)
            }
        }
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
            seedBundledExtensionIfMissing("crest.mock-lsp-test")
            seedBundledExtensionIfMissing("crest.python-pyright")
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
     * Enables or disables all currently discovered extensions in a single persisted update.
     */
    fun setAllExtensionsEnabled(enabled: Boolean) {
        val current = registry.extensions.value
        if (current.isEmpty()) return
        AppLogger.i(TAG, "Setting all ${current.size} extension(s) enabled=$enabled")
        val targetIds = current.map { it.id }.toSet()
        val updatedDisabled = stateStore.loadDisabledIds().toMutableSet().apply {
            if (enabled) removeAll(targetIds) else addAll(targetIds)
        }
        stateStore.saveDisabledIds(updatedDisabled)

        current.forEach { ext ->
            if (enabled) {
                if (!ext.isEnabled) {
                    registry.updateState(ext.id, ExtensionState.INSTALLED)
                    host.activate(ext.id)
                }
            } else {
                host.deactivate(ext.id)
                if (ext.state != ExtensionState.DISABLED) {
                    registry.updateState(ext.id, ExtensionState.DISABLED)
                }
            }
        }
    }

    /**
     * Cleanly tears down active extensions and the WebWorker isolate, re-scans disk with
     * persisted disabled state, and re-fires startup/language activation events (Zed reload pattern).
     */
    fun reload() {
        AppLogger.i(TAG, "Reloading extension system...")
        host.deactivateAll()
        processRpcHandler.disposeAll()
        _languageFeaturesHandler.disposeAll()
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
     * Installs a `.cpm` (or `.zip`) extension package from [inputStream] into [extensionsDir],
     * then reloads the extension system on the main thread so it becomes active immediately.
     */
    fun installCpmPackage(inputStream: InputStream): Result<ExtensionManifest> {
        val result = CpmExtensionInstaller.installFromStream(inputStream, extensionsDir)
        result.onSuccess { manifest ->
            AppLogger.i(TAG, "Installed .cpm extension '${manifest.id}' v${manifest.version}")
            if (Looper.myLooper() == Looper.getMainLooper()) {
                reload()
            } else {
                mainHandler.post { reload() }
            }
        }.onFailure { err ->
            AppLogger.e(TAG, "Failed to install .cpm extension: ${err.message}")
        }
        return result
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
        disposeMarkerListener?.invoke()
        disposeMarkerListener = null
        processRpcHandler.disposeAll()
        _languageFeaturesHandler.disposeAll()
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

    private fun seedBundledExtensionIfMissing(extensionId: String) {
        val targetDir = File(extensionsDir, extensionId)
        if (targetDir.exists()) return
        runCatching {
            val assetDir = "extensions/$extensionId"
            val files = appContext.assets.list(assetDir) ?: return
            if (files.isEmpty()) return
            targetDir.mkdirs()
            files.forEach { fileName ->
                val outFile = File(targetDir, fileName)
                appContext.assets.open("$assetDir/$fileName").use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
                if (fileName.endsWith(".sh")) {
                    outFile.setExecutable(true, false)
                }
            }
            AppLogger.i(TAG, "Seeded bundled extension '$extensionId' at ${targetDir.absolutePath}")
        }.onFailure { err ->
            AppLogger.w(TAG, "Failed to seed bundled extension '$extensionId': ${err.message}")
        }
    }

    private companion object {
        const val TAG = "ExtensionSystem"
    }
}
