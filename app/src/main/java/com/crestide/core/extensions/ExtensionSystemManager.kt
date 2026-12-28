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
import com.crestide.core.extensions.loader.ExtensionUninstallGuard
import com.crestide.core.extensions.marketplace.ExtensionDownloadManager
import com.crestide.core.extensions.marketplace.ExtensionRegistryClient
import com.crestide.core.extensions.marketplace.ExtensionRepository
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

    /**
     * Browse-only marketplace state, fully independent of [registry]:
     * marketplace fetch/cache failures never affect installed extensions.
     */
    val extensionRepository = ExtensionRepository(
        client = ExtensionRegistryClient(),
        cacheFile = File(extensionsDir, ".registry-cache.json"),
        downloadManager = ExtensionDownloadManager(
            downloadDir = File(appContext.cacheDir, "marketplace-downloads")
        ),
        installedExtensions = registry.extensions,
        installPackage = { file, sha256, sizeBytes ->
            file.inputStream().use { stream ->
                installCpmPackage(stream, sha256, sizeBytes)
            }
        }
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

                override fun registerHoverProvider(handle: Int, languageIds: List<String>) {
                    MythicBridge.registerLanguageProvider(
                        MythicBridge.getActiveWebView(),
                        "registerHoverProvider",
                        handle,
                        languageIds
                    )
                }

                override fun registerDefinitionProvider(handle: Int, languageIds: List<String>) {
                    MythicBridge.registerLanguageProvider(
                        MythicBridge.getActiveWebView(),
                        "registerDefinitionProvider",
                        handle,
                        languageIds
                    )
                }

                override fun registerDocumentFormattingProvider(handle: Int, languageIds: List<String>) {
                    MythicBridge.registerLanguageProvider(
                        MythicBridge.getActiveWebView(),
                        "registerDocumentFormattingProvider",
                        handle,
                        languageIds
                    )
                }

                override fun unregisterProvider(handle: Int) {
                    MythicBridge.unregisterLanguageProvider(MythicBridge.getActiveWebView(), handle)
                }
            }
        ).also { it.register() }
    }

    fun notifyDocumentChanged(filePath: String, versionId: Int) {
        pendingChangeRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            val wv = MythicBridge.getActiveWebView()
            if (wv != null) {
                MythicBridge.getContent(wv) { content ->
                    AppLogger.d(TAG, "Broadcasting onDidChange path='$filePath' version=$versionId (${content.length} chars)")
                    host.broadcastEvent(
                        proxyId = RpcProxyId.EXT_HOST_EDITOR,
                        method = "onDidChange",
                        params = JSONObject().apply {
                            put("filePath", filePath)
                            put("versionId", versionId)
                            put("text", content)
                        }
                    )
                }
            } else {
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
        val initialText = runCatching {
            val f = File(filePath)
            if (f.isFile && f.length() <= MAX_MIRROR_BYTES) f.readText() else null
        }.getOrNull()
        host.broadcastEvent(
            proxyId = RpcProxyId.EXT_HOST_EDITOR,
            method = "onDidOpen",
            params = JSONObject().apply {
                put("filePath", filePath)
                put("languageId", languageId)
                put("versionId", 1)
                if (initialText != null) {
                    put("text", initialText)
                }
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

    fun initialize() {
        AppLogger.i(TAG, "Initializing extension system (root=${extensionsDir.absolutePath})")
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
    fun installCpmPackage(
        inputStream: InputStream,
        expectedSha256: String? = null,
        expectedSizeBytes: Long? = null
    ): Result<ExtensionManifest> {
        val result = CpmExtensionInstaller.installFromStream(
            inputStream, extensionsDir, expectedSha256, expectedSizeBytes
        )
        result.onSuccess { manifest ->
            AppLogger.i(TAG, "Installed .cpm extension '${manifest.id}' v${manifest.version}")
            reloadOnMainThread()
        }.onFailure { err ->
            AppLogger.e(TAG, "Failed to install .cpm extension: ${err.message}")
        }
        return result
    }

    /**
     * Uninstalls an installed extension: deactivates it, moves its folder to a
     * hidden trash directory (the scanner ignores `.*`, so it leaves the
     * registry immediately and atomically), forgets its disabled state,
     * reloads, then deletes the trash. Deactivation failure never blocks
     * removal, so broken (ERROR) extensions uninstall the same way. Caller
     * should invoke off the main thread (file IO); the reload is posted to
     * the main thread like [installCpmPackage].
     */
    fun uninstallExtension(extensionId: String): Result<Unit> {
        val installed = registry.extensions.value
            .firstOrNull { it.id.equals(extensionId, ignoreCase = true) }
            ?: return Result.failure(IllegalArgumentException("Extension not found: $extensionId"))
        AppLogger.i(TAG, "Uninstalling extension '${installed.id}' from ${installed.rootDir.absolutePath}")
        runCatching { host.deactivate(installed.id) }
            .onFailure { err ->
                AppLogger.w(
                    TAG,
                    "Deactivation failed for '${installed.id}' during uninstall (continuing): ${err.message}"
                )
            }
        val target = ExtensionUninstallGuard.targetDir(extensionsDir, installed.id, installed.rootDir)
            ?: return Result.failure(
                IllegalStateException("Refusing to uninstall unsafe path for '${installed.id}'")
            )
        val trashDir = File(extensionsDir, ".trash-${UUID.randomUUID()}")
        if (!target.renameTo(trashDir)) {
            AppLogger.e(TAG, "Failed to move extension '${installed.id}' aside for uninstall")
            return Result.failure(IllegalStateException("Could not remove extension folder for '${installed.id}'"))
        }
        stateStore.setDisabled(installed.id, disabled = false)
        reloadOnMainThread()
        // Best-effort: the folder is already invisible to the scanner, so a
        // failed or partial delete only leaks hidden disk space, never state.
        if (!trashDir.deleteRecursively()) {
            AppLogger.w(TAG, "Uninstall trash left behind at ${trashDir.absolutePath}")
        }
        AppLogger.i(TAG, "Uninstalled extension '${installed.id}'")
        return Result.success(Unit)
    }

    private fun reloadOnMainThread() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            reload()
        } else {
            mainHandler.post { reload() }
        }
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
        host.dispose()
        transport.dispose()
    }

    private companion object {
        const val TAG = "ExtensionSystem"
        const val MAX_MIRROR_BYTES = 2 * 1024 * 1024L
    }
}
