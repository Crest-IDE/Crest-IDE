package com.crestide.core.extensions.host

import android.os.Handler
import android.webkit.WebView
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.editor.MythicBridge
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Registers all `MainThreadEditor` RPC handlers for reading/modifying the active
 * Mythic Editor buffer, managing selections, and applying decorations.
 */
object EditorRpcHandler {

    fun register(host: ExtensionHost, mainHandler: Handler) {
        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "getText",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { _, _, resolve, reject ->
            withActiveWebView(mainHandler, reject) { wv ->
                MythicBridge.getContent(wv) { content -> resolve(content) }
            }
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "setText",
            requiredCapability = ExtensionCapability.EDITOR_EDIT
        ) { _, params, resolve, reject ->
            val text = params.optString("text", "")
            evalVoidOnActiveEditor(
                mainHandler = mainHandler,
                script = "if (window.CrestEditorAPI && window.CrestEditorAPI.setValue) { " +
                    "window.CrestEditorAPI.setValue(" + JSONObject.quote(text) + "); }",
                resolve = resolve,
                reject = reject
            )
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "insertText",
            requiredCapability = ExtensionCapability.EDITOR_EDIT
        ) { _, params, resolve, reject ->
            val text = params.optString("text", "")
            withActiveWebView(mainHandler, reject) { wv ->
                MythicBridge.typeText(wv, text)
                resolve(true)
            }
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "applyEdits",
            requiredCapability = ExtensionCapability.EDITOR_EDIT
        ) { _, params, resolve, reject ->
            val edits = params.optJSONArray("edits") ?: return@registerAsyncHandler reject("Missing 'edits' array")
            evalVoidOnActiveEditor(
                mainHandler = mainHandler,
                script = "if (window.CrestEditorAPI && window.CrestEditorAPI.applyEdits) { " +
                    "window.CrestEditorAPI.applyEdits(JSON.parse(" + JSONObject.quote(edits.toString()) + ")); }",
                resolve = resolve,
                reject = reject
            )
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "setDecorations",
            requiredCapability = ExtensionCapability.EDITOR_DECORATIONS
        ) { extId, params, resolve, reject ->
            val key = params.optString("key", "default")
            val items = params.optJSONArray("items") ?: JSONArray()
            evalVoidOnActiveEditor(
                mainHandler = mainHandler,
                script = "if (window.CrestEditorAPI && window.CrestEditorAPI.setDecorations) { " +
                    "window.CrestEditorAPI.setDecorations(" +
                    JSONObject.quote(extId) + ", " +
                    JSONObject.quote(key) + ", " +
                    "JSON.parse(" + JSONObject.quote(items.toString()) + ")); }",
                resolve = resolve,
                reject = reject
            )
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "clearDecorations",
            requiredCapability = ExtensionCapability.EDITOR_DECORATIONS
        ) { extId, params, resolve, reject ->
            val key = params.optString("key", "default")
            evalVoidOnActiveEditor(
                mainHandler = mainHandler,
                script = "if (window.CrestEditorAPI && window.CrestEditorAPI.clearDecorations) { " +
                    "window.CrestEditorAPI.clearDecorations(" +
                    JSONObject.quote(extId) + ", " +
                    JSONObject.quote(key) + "); }",
                resolve = resolve,
                reject = reject
            )
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "getActiveDocument",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { _, _, resolve, reject ->
            evalJsonOnActiveEditor(
                mainHandler = mainHandler,
                script = "window.CrestEditorAPI && window.CrestEditorAPI.getActiveDocument ? window.CrestEditorAPI.getActiveDocument() : null",
                resolve = resolve,
                reject = reject
            )
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "getSelection",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { _, _, resolve, reject ->
            evalJsonOnActiveEditor(
                mainHandler = mainHandler,
                script = "window.CrestEditorAPI && window.CrestEditorAPI.getSelection ? window.CrestEditorAPI.getSelection() : null",
                resolve = resolve,
                reject = reject
            )
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "setSelection",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { _, params, resolve, reject ->
            val startLine = params.optInt("startLineNumber", 1)
            val startCol = params.optInt("startColumn", 1)
            val endLine = params.optInt("endLineNumber", startLine)
            val endCol = params.optInt("endColumn", startCol)
            evalVoidOnActiveEditor(
                mainHandler = mainHandler,
                script = "if (window.CrestEditorAPI && window.CrestEditorAPI.setSelection) { " +
                    "window.CrestEditorAPI.setSelection($startLine, $startCol, $endLine, $endCol); }",
                resolve = resolve,
                reject = reject
            )
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "revealLine",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { _, params, resolve, reject ->
            val lineNumber = params.optInt("lineNumber", 1).coerceAtLeast(1)
            val column = params.optInt("column", 1).coerceAtLeast(1)
            withActiveWebView(mainHandler, reject) { wv ->
                MythicBridge.revealLine(wv, lineNumber, column)
                resolve(true)
            }
        }
    }

    private inline fun withActiveWebView(
        mainHandler: Handler,
        crossinline reject: (String) -> Unit,
        crossinline block: (WebView) -> Unit
    ) {
        mainHandler.post {
            val wv = MythicBridge.getActiveWebView()
            if (wv == null) {
                reject("No active editor")
            } else {
                block(wv)
            }
        }
    }

    private fun evalVoidOnActiveEditor(
        mainHandler: Handler,
        script: String,
        resolve: (Any?) -> Unit,
        reject: (String) -> Unit
    ) {
        withActiveWebView(mainHandler, reject) { wv ->
            wv.evaluateJavascript(script) { resolve(true) }
        }
    }

    private fun evalJsonOnActiveEditor(
        mainHandler: Handler,
        script: String,
        resolve: (Any?) -> Unit,
        reject: (String) -> Unit
    ) {
        withActiveWebView(mainHandler, reject) { wv ->
            wv.evaluateJavascript(script) { raw ->
                if (raw == null || raw == "null") {
                    resolve(JSONObject.NULL)
                } else {
                    val decoded = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
                    resolve(decoded ?: JSONObject.NULL)
                }
            }
        }
    }
}
