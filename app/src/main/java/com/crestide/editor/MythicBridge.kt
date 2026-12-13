package com.crestide.editor

import android.content.Context
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.crestide.core.extensions.host.LanguageFeaturesRpcHandler
import com.crestide.core.extensions.host.WebViewExtensionTransport
import com.crestide.core.platform.ClipboardHelper
import com.crestide.core.settings.SettingsManager
import com.crestide.core.platform.KeyboardHelper
import org.json.JSONObject
import org.json.JSONTokener
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Native Android <-> Mythic Editor Bridge
 *
 * Coordinates bidirectional communication between Jetpack Compose shell
 * and Mythic Editor WebAssembly/virtualized view engine in the WebView.
 */
class MythicBridge(
    private val context: Context? = null,
    private var onReadyCallback: (() -> Unit)? = null,
    private var onContentChangedCallback: ((versionId: Int) -> Unit)? = null,
    private var onSaveRequestedCallback: ((content: String) -> Unit)? = null
) {
    private val TAG = "MythicBridge"
    private var webView: WebView? = null
    private var extensionTransport: WebViewExtensionTransport? = null
    private var languageFeaturesHandler: LanguageFeaturesRpcHandler? = null
    private var onConsumeOneShotModifiersCallback: (() -> Unit)? = null
    private var onOpenCommandPaletteCallback: ((String) -> Unit)? = null

    fun setModifierHandlers(
        onConsumeOneShotModifiers: (() -> Unit)?,
        onOpenCommandPalette: ((String) -> Unit)?
    ) {
        this.onConsumeOneShotModifiersCallback = onConsumeOneShotModifiers
        this.onOpenCommandPaletteCallback = onOpenCommandPalette
    }

    @JavascriptInterface
    fun consumeOneShotModifiers() {
        webView?.post { onConsumeOneShotModifiersCallback?.invoke() }
    }

    @JavascriptInterface
    fun openCommandPalette(prefix: String) {
        webView?.post { onOpenCommandPaletteCallback?.invoke(prefix) }
    }

    fun setExtensionTransport(transport: WebViewExtensionTransport?) {
        this.extensionTransport = transport
        transport?.attachWebView(webView)
    }

    private var settingsManager: SettingsManager? = null

    fun setSettingsManager(sm: SettingsManager?) {
        this.settingsManager = sm
    }

    /**
     * Synchronous settings-schema handshake (called on the JavaBridge
     * thread): merges Mythic's editor definitions and migrates persisted
     * values inside SettingsManager before returning. Pure Kotlin work —
     * must not touch the WebView or block on the UI thread.
     */
    @JavascriptInterface
    fun updateSettingsSchema(schemaJson: String): Boolean {
        val sm = settingsManager ?: return false
        return try {
            sm.replaceEditorDefinitions(schemaJson)
        } catch (e: Exception) {
            Log.e(TAG, "updateSettingsSchema failed", e)
            false
        }
    }

    /** Current effective settings as JSON, read synchronously by the glue before EditorView construction. */
    @JavascriptInterface
    fun getInitialSettings(): String {
        return settingsManager?.getEffectiveSettingsJsonObject()?.toString() ?: "{}"
    }

    fun setLanguageFeaturesHandler(handler: LanguageFeaturesRpcHandler?) {
        this.languageFeaturesHandler = handler
        val wv = webView
        if (wv != null && readyWebViews.contains(wv)) {
            wv.post { handler?.reapplyAllToEditor() }
        }
    }

    /**
     * Binds this bridge to [wv].
     *
     * [setActive] must be false for a surface that is booted but not yet shown (a
     * pre-warmed secondary editor): it needs the binding to receive its readiness
     * callback, but must never become the process-wide active WebView, otherwise
     * editor commands would be routed to the hidden instance.
     */
    fun setWebView(wv: WebView?, setActive: Boolean = true) {
        if (this.webView != wv) {
            this.webView?.let { readyWebViews.remove(it) }
        }
        this.webView = wv
        if (setActive) activeWebView = WeakReference(wv)
        extensionTransport?.attachWebView(wv)
    }

    @JavascriptInterface
    fun onExtensionRpc(messageJson: String) {
        extensionTransport?.onMessageFromWebView(messageJson)
    }

    @JavascriptInterface
    fun requestCompletion(requestId: String, handle: Int, paramsJson: String) {
        Log.d(TAG, "MythicBridge.requestCompletion req=$requestId handle=$handle")
        val handler = languageFeaturesHandler
        if (handler == null) {
            resolveCompletionRequest(webView, requestId, null, "Language features handler is not attached")
            return
        }
        val params = runCatching { JSONObject(paramsJson) }.getOrElse {
            resolveCompletionRequest(webView, requestId, null, "Invalid completion request params")
            return
        }
        val uri = params.optString("uri", "")
        val pos = params.optJSONObject("position") ?: JSONObject()
        val lineNumber = pos.optInt("lineNumber", 1)
        val column = pos.optInt("column", 1)
        val context = params.optJSONObject("context")

        handler.provideCompletionItems(
            editorRequestId = requestId,
            handle = handle,
            uri = uri,
            lineNumber = lineNumber,
            column = column,
            context = context,
            onResult = { result ->
                resolveCompletionRequest(webView, requestId, result?.toString(), null)
            },
            onError = { err ->
                resolveCompletionRequest(webView, requestId, null, err)
            }
        )
    }

    @JavascriptInterface
    fun resolveCompletionItem(requestId: String, handle: Int, itemJson: String) {
        val handler = languageFeaturesHandler
        if (handler == null) {
            resolveCompletionRequest(webView, requestId, null, "Language features handler is not attached")
            return
        }
        val item = runCatching { JSONObject(itemJson) }.getOrElse {
            resolveCompletionRequest(webView, requestId, null, "Invalid completion item JSON")
            return
        }
        handler.resolveCompletionItem(
            editorRequestId = requestId,
            handle = handle,
            item = item,
            onResult = { result ->
                resolveCompletionRequest(webView, requestId, result?.toString(), null)
            },
            onError = { err ->
                resolveCompletionRequest(webView, requestId, null, err)
            }
        )
    }

    @JavascriptInterface
    fun cancelCompletionRequest(requestId: String) {
        Log.d(TAG, "MythicBridge.cancelCompletionRequest req=$requestId")
        languageFeaturesHandler?.cancelRequest(requestId)
    }

    @JavascriptInterface
    fun requestHover(requestId: String, handle: Int, paramsJson: String) {
        dispatchPositionFeature(requestId, paramsJson) { uri, line, col, onResult, onError ->
            languageFeaturesHandler?.provideHover(requestId, handle, uri, line, col, onResult, onError)
        }
    }

    @JavascriptInterface
    fun requestDefinition(requestId: String, handle: Int, paramsJson: String) {
        dispatchPositionFeature(requestId, paramsJson) { uri, line, col, onResult, onError ->
            languageFeaturesHandler?.provideDefinition(requestId, handle, uri, line, col, onResult, onError)
        }
    }

    @JavascriptInterface
    fun requestDocumentFormatting(requestId: String, handle: Int, paramsJson: String) {
        val handler = languageFeaturesHandler
        if (handler == null) {
            resolveCompletionRequest(webView, requestId, null, "Language features handler is not attached")
            return
        }
        val params = runCatching { JSONObject(paramsJson) }.getOrElse {
            resolveCompletionRequest(webView, requestId, null, "Invalid formatting request params")
            return
        }
        val uri = params.optString("uri", "")
        val opts = params.optJSONObject("options") ?: JSONObject()
        val tabSize = opts.optInt("tabSize", 4)
        val insertSpaces = opts.optBoolean("insertSpaces", true)
        handler.provideDocumentFormattingEdits(
            editorRequestId = requestId,
            handle = handle,
            uri = uri,
            tabSize = tabSize,
            insertSpaces = insertSpaces,
            onResult = { result -> resolveCompletionRequest(webView, requestId, result?.toString(), null) },
            onError = { err -> resolveCompletionRequest(webView, requestId, null, err) }
        )
    }

    private fun dispatchPositionFeature(
        requestId: String,
        paramsJson: String,
        invoke: (
            uri: String,
            lineNumber: Int,
            column: Int,
            onResult: (Any?) -> Unit,
            onError: (String) -> Unit
        ) -> Unit
    ) {
        if (languageFeaturesHandler == null) {
            resolveCompletionRequest(webView, requestId, null, "Language features handler is not attached")
            return
        }
        val params = runCatching { JSONObject(paramsJson) }.getOrElse {
            resolveCompletionRequest(webView, requestId, null, "Invalid language feature request params")
            return
        }
        val uri = params.optString("uri", "")
        val pos = params.optJSONObject("position") ?: JSONObject()
        val lineNumber = pos.optInt("lineNumber", 1)
        val column = pos.optInt("column", 1)
        invoke(
            uri,
            lineNumber,
            column,
            { result -> resolveCompletionRequest(webView, requestId, result?.toString(), null) },
            { err -> resolveCompletionRequest(webView, requestId, null, err) }
        )
    }

    @JavascriptInterface
    fun showKeyboard() {
        webView?.post {
            webView?.let { wv ->
                KeyboardHelper.show(wv)
            }
        }
    }

    @JavascriptInterface
    fun hideKeyboard() {
        webView?.post {
            webView?.let { wv ->
                KeyboardHelper.hide(wv)
            }
        }
    }

    fun setCallbacks(
        onReady: (() -> Unit)? = null,
        onContentChanged: ((versionId: Int) -> Unit)? = null,
        onSaveRequested: ((content: String) -> Unit)? = null
    ) {
        this.onReadyCallback = onReady
        this.onContentChangedCallback = onContentChanged
        this.onSaveRequestedCallback = onSaveRequested
    }

    @JavascriptInterface
    fun getClipboardText(): String {
        val ctx = context ?: return ""
        return ClipboardHelper.getText(ctx)
    }

    @JavascriptInterface
    fun getDeviceInfo(): String {
        return "Android " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")"
    }

    @JavascriptInterface
    fun onEditorReady(infoJson: String) {
        Log.i(TAG, "Mythic Editor READY: $infoJson")
        val wv = webView
        if (wv != null) {
            readyWebViews.add(wv)
            isEditorReady = true
            wv.post {
                pendingOpenFiles.remove(wv)?.let { pending ->
                    openFile(wv, pending.path, pending.content, pending.languageId, pending.isModified)
                }
                languageFeaturesHandler?.reapplyAllToEditor()
                onReadyCallback?.invoke()
            }
        }
    }

    @JavascriptInterface
    fun onContentChanged(contentStats: String) {
        Log.d(TAG, "Mythic Editor content changed: $contentStats")
        try {
            val json = JSONObject(contentStats)
            val versionId = json.optInt("versionId", 0)
            onContentChangedCallback?.invoke(versionId)
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing contentStats: ${e.message}")
        }
    }

    @JavascriptInterface
    fun onSaveRequested(content: String) {
        Log.i(TAG, "Mythic Editor requested Save (Ctrl+S)")
        onSaveRequestedCallback?.invoke(content)
    }

    @JavascriptInterface
    fun logNative(message: String) {
        Log.i(TAG, "[Mythic JS]: $message")
    }

    companion object {
        private var activeWebView: WeakReference<WebView>? = null

        private val readyWebViews = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<WebView, Boolean>()))
        private val pendingOpenFiles = Collections.synchronizedMap(WeakHashMap<WebView, PendingFile>())

        @Volatile
        var isEditorReady: Boolean = false
            internal set

        data class PendingFile(
            val path: String,
            val content: String?,
            val languageId: String,
            val isModified: Boolean
        )

        fun getActiveWebView(): WebView? = activeWebView?.get()

        fun setActiveWebView(wv: WebView?) {
            activeWebView = WeakReference(wv)
        }

        fun registerCompletionProvider(
            webView: WebView?,
            handle: Int,
            languageIds: List<String>,
            triggerCharacters: List<String>,
            supportsResolve: Boolean
        ) {
            val target = webView ?: activeWebView?.get() ?: return
            val langsJson = org.json.JSONArray(languageIds).toString()
            val triggersJson = org.json.JSONArray(triggerCharacters).toString()
            target.post {
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.registerCompletionProvider) { " +
                    "window.CrestEditorAPI.registerCompletionProvider(" +
                    handle + ", " +
                    "JSON.parse(" + JSONObject.quote(langsJson) + "), " +
                    "JSON.parse(" + JSONObject.quote(triggersJson) + "), " +
                    supportsResolve + "); }"
                target.evaluateJavascript(jsCode, null)
            }
        }

        fun unregisterCompletionProvider(webView: WebView?, handle: Int) {
            val target = webView ?: activeWebView?.get() ?: return
            target.post {
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.unregisterCompletionProvider) { " +
                    "window.CrestEditorAPI.unregisterCompletionProvider($handle); }"
                target.evaluateJavascript(jsCode, null)
            }
        }

        fun registerLanguageProvider(
            webView: WebView?,
            apiMethod: String,
            handle: Int,
            languageIds: List<String>
        ) {
            val target = webView ?: activeWebView?.get() ?: return
            val langsJson = org.json.JSONArray(languageIds).toString()
            target.post {
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.$apiMethod) { " +
                    "window.CrestEditorAPI.$apiMethod($handle, JSON.parse(" + JSONObject.quote(langsJson) + ")); }"
                target.evaluateJavascript(jsCode, null)
            }
        }

        fun unregisterLanguageProvider(webView: WebView?, handle: Int) {
            val target = webView ?: activeWebView?.get() ?: return
            target.post {
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.unregisterLanguageProvider) { " +
                    "window.CrestEditorAPI.unregisterLanguageProvider($handle); }"
                target.evaluateJavascript(jsCode, null)
            }
        }

        fun setDiagnostics(webView: WebView?, uri: String, markers: org.json.JSONArray) {
            val target = webView ?: activeWebView?.get() ?: return
            val markersJson = markers.toString()
            target.post {
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.setDiagnostics) { " +
                    "window.CrestEditorAPI.setDiagnostics(" +
                    JSONObject.quote(uri) + ", " +
                    "JSON.parse(" + JSONObject.quote(markersJson) + ")); }"
                target.evaluateJavascript(jsCode, null)
            }
        }

        fun resolveCompletionRequest(
            webView: WebView?,
            requestId: String,
            resultJson: String?,
            errorMessage: String?
        ) {
            val target = webView ?: activeWebView?.get() ?: return
            val resultArg = if (resultJson != null) JSONObject.quote(resultJson) else "null"
            val errorArg = if (errorMessage != null) JSONObject.quote(errorMessage) else "null"
            target.post {
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.onCompletionResult) { " +
                    "window.CrestEditorAPI.onCompletionResult(" +
                    JSONObject.quote(requestId) + ", " +
                    resultArg + ", " +
                    errorArg + "); }"
                target.evaluateJavascript(jsCode, null)
            }
        }

        fun openFile(webView: WebView?, path: String, content: String?, languageId: String, isModified: Boolean = false) {
            val target = webView ?: activeWebView?.get() ?: return
            // A destroyed surface must never be mounted into or queued for:
            // its pending file would never flush, and touching it again is
            // exactly how stale buffers get reported as content.
            if (EditorSurfaceLifecycle.isDestroyed(target)) return
            if (!readyWebViews.contains(target)) {
                pendingOpenFiles[target] = PendingFile(path, content, languageId, isModified)
            }
            target.post {
                val contentArg = if (content != null) JSONObject.quote(content) else "null"
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.openFile) { " +
                        "window.CrestEditorAPI.openFile(" +
                        JSONObject.quote(path) + ", " +
                        contentArg + ", " +
                        JSONObject.quote(languageId) + ", " +
                        isModified + "); }"
                target.evaluateJavascript(jsCode, null)
            }
        }

        /**
         * Removes [path] from the buffer map of the pane's own WebView.
         *
         * Deliberately *not* falling back to `activeWebView`: closing a tab in one
         * pane must never touch another pane's buffer (it used to blank the primary
         * editor and, when the closed tab was that pane's current file, wipe the text
         * on screen).
         */
        fun closeFile(webView: WebView?, path: String) {
            // A destroyed surface must never be touched again.
            if (EditorSurfaceLifecycle.isDestroyed(webView)) return
            val target = webView ?: return
            target.let { wv ->
                wv.post {
                    val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.closeFile) { " +
                            "window.CrestEditorAPI.closeFile(" +
                            JSONObject.quote(path) + "); }"
                    wv.evaluateJavascript(jsCode, null)
                }
            }
        }

        fun renameModel(webView: WebView?, oldPath: String, newPath: String, languageId: String) {
            val target = webView ?: activeWebView?.get()
            target?.let { wv ->
                wv.post {
                    val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.renameModel) { " +
                            "window.CrestEditorAPI.renameModel(" +
                            JSONObject.quote(oldPath) + ", " +
                            JSONObject.quote(newPath) + ", " +
                            JSONObject.quote(languageId) + "); }"
                    wv.evaluateJavascript(jsCode, null)
                }
            }
        }

        fun syncExternalContent(webView: WebView?, path: String, content: String) {
            val target = webView ?: activeWebView?.get()
            target?.let { wv ->
                wv.post {
                    val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.syncExternalContent) { " +
                            "window.CrestEditorAPI.syncExternalContent(" +
                            JSONObject.quote(path) + ", " +
                            JSONObject.quote(content) + "); }"
                    wv.evaluateJavascript(jsCode, null)
                }
            }
        }

        /** True once the editor JS in this WebView signalled readiness (its buffer is valid). */
        fun isEditorReady(webView: WebView?): Boolean =
            webView != null && readyWebViews.contains(webView)

        fun getContent(webView: WebView?, callback: (String) -> Unit) {
            // A surface that is already destroyed can still answer (with "") because
            // evaluateJavascript completes on a dead view. Reporting that as content
            // would truncate the file or blank the other pane, so it never answers.
            if (EditorSurfaceLifecycle.isDestroyed(webView)) return
            webView?.let { wv ->
                wv.evaluateJavascript("window.CrestEditorAPI ? window.CrestEditorAPI.getValue() : ''") { result ->
                    // Destroyed while the answer was in flight (rotation, pane
                    // teardown): the reply may be a dead view's empty string,
                    // never content. Dropping it keeps callers from saving or
                    // broadcasting stale content during WebView destruction.
                    if (!EditorSurfaceLifecycle.isDestroyed(wv)) {
                        val decoded = try {
                            if (result == null || result == "null") {
                                null
                            } else {
                                JSONTokener(result).nextValue()
                            }
                        } catch (e: Exception) {
                            Log.e("MythicBridge", "Failed to decode editor content", e)
                            null
                        }

                        if (decoded is String) {
                            callback(decoded)
                        } else {
                            Log.e("MythicBridge", "Editor returned no valid string content")
                        }
                    }
                }
            }
        }

        /** Clears this pane's buffer only; never falls back to another pane. */
        fun clearEditor(webView: WebView?) {
            if (EditorSurfaceLifecycle.isDestroyed(webView)) return
            webView?.evaluateJavascript(
                "if (window.CrestEditorAPI && window.CrestEditorAPI.clearEditor) { window.CrestEditorAPI.clearEditor(); }",
                null
            )
        }

        fun undo(webView: WebView?) {
            val target = webView ?: activeWebView?.get()
            target?.let { wv ->
                wv.postDelayed({
                    wv.requestFocus()
                    wv.evaluateJavascript("if (window.CrestEditorAPI && window.CrestEditorAPI.undo) { window.CrestEditorAPI.undo(); }", null)
                }, 50)
            }
        }

        fun redo(webView: WebView?) {
            val target = webView ?: activeWebView?.get()
            target?.let { wv ->
                wv.postDelayed({
                    wv.requestFocus()
                    wv.evaluateJavascript("if (window.CrestEditorAPI && window.CrestEditorAPI.redo) { window.CrestEditorAPI.redo(); }", null)
                }, 50)
            }
        }

        fun triggerAction(webView: WebView?, actionId: String) {
            val target = webView ?: activeWebView?.get()
            if (target == null) return
            target.postDelayed({
                target.requestFocus()
                val js = "if (window.CrestEditorAPI && typeof window.CrestEditorAPI.triggerAction === 'function') { " +
                        "window.CrestEditorAPI.triggerAction(" + JSONObject.quote(actionId) + "); }"
                target.evaluateJavascript(js, null)
            }, 50)
        }

        fun revealLine(webView: WebView?, lineNumber: Int, column: Int = 1) {
            val target = webView ?: activeWebView?.get()
            target?.let { wv ->
                wv.post {
                    val js = "if (window.CrestEditorAPI && window.CrestEditorAPI.revealLine) { " +
                            "window.CrestEditorAPI.revealLine($lineNumber, $column); }"
                    wv.evaluateJavascript(js, null)
                }
            }
        }

        fun getLineCount(webView: WebView?, callback: (Int) -> Unit) {
            val target = webView ?: activeWebView?.get()
            if (target == null) {
                callback(1)
                return
            }
            target.evaluateJavascript("window.CrestEditorAPI ? window.CrestEditorAPI.getLineCount() : 1") { res ->
                val count = res?.toIntOrNull() ?: 1
                callback(count)
            }
        }

        fun handleKey(webView: WebView?, key: String, ctrl: Boolean = false, alt: Boolean = false) {
            // Posted: every other editor command is, and an off-thread
            // evaluateJavascript races the buffer mount on a booting surface.
            webView?.post {
                webView.evaluateJavascript(
                    "if (window.CrestEditorAPI && window.CrestEditorAPI.handleKey) { window.CrestEditorAPI.handleKey(" +
                        JSONObject.quote(key) + ", $ctrl, $alt); }", null
                )
            }
        }

        fun setModifiers(webView: WebView?, ctrl: Boolean, alt: Boolean) {
            webView?.post {
                webView.evaluateJavascript(
                    "if (window.CrestEditorAPI && window.CrestEditorAPI.setModifiers) { window.CrestEditorAPI.setModifiers($ctrl, $alt); }",
                    null
                )
            }
        }

        fun typeText(webView: WebView?, text: String) {
            webView?.post {
                webView.evaluateJavascript(
                    "if (window.CrestEditorAPI && window.CrestEditorAPI.typeText) { window.CrestEditorAPI.typeText(" +
                            JSONObject.quote(text) + "); }", null
                )
            }
        }

        fun applySettings(webView: WebView?, settingsJson: JSONObject) {
            webView?.let { wv ->
                wv.post {
                    val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.applySettings) { " +
                            "window.CrestEditorAPI.applySettings(" + settingsJson.toString() + "); }"
                    wv.evaluateJavascript(jsCode, null)
                }
            }
        }

        fun setWordWrap(webView: WebView?, mode: String) {
            webView?.let { wv ->
                wv.post {
                    val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.setWordWrap) { " +
                            "window.CrestEditorAPI.setWordWrap(" + JSONObject.quote(mode) + "); }"
                    wv.evaluateJavascript(jsCode, null)
                }
            }
        }

        fun applyThemeCssVars(webView: WebView?, cssVarsJson: JSONObject) {
            val target = webView ?: activeWebView?.get() ?: return
            target.post {
                val jsCode = "if (window.CrestEditorAPI && window.CrestEditorAPI.setThemeCssVars) { " +
                        "window.CrestEditorAPI.setThemeCssVars(" + cssVarsJson.toString() + "); }"
                target.evaluateJavascript(jsCode, null)
            }
        }
    }
}

/** Backward compatibility alias */
typealias MonacoBridge = MythicBridge
