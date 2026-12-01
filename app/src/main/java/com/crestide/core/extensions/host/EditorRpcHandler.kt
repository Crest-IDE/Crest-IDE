package com.crestide.core.extensions.host

import android.os.Handler
import android.webkit.WebView
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.editor.MythicBridge
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Registers `MainThreadEditor` RPC handlers for active document inspection,
 * selection management, and viewport navigation (`revealLine`).
 */
object EditorRpcHandler {

    fun register(host: ExtensionHost, mainHandler: Handler) {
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
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    val js = "if (window.CrestEditorAPI && window.CrestEditorAPI.setSelection) { " +
                        "window.CrestEditorAPI.setSelection($startLine, $startCol, $endLine, $endCol); }"
                    wv.evaluateJavascript(js) { resolve(true) }
                }
            }
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR,
            method = "revealLine",
            requiredCapability = ExtensionCapability.EDITOR_READ
        ) { _, params, resolve, reject ->
            val lineNumber = params.optInt("lineNumber", 1).coerceAtLeast(1)
            val column = params.optInt("column", 1).coerceAtLeast(1)
            mainHandler.post {
                val wv = MythicBridge.getActiveWebView()
                if (wv == null) {
                    reject("No active editor")
                } else {
                    MythicBridge.revealLine(wv, lineNumber, column)
                    resolve(true)
                }
            }
        }
    }

    private fun evalJsonOnActiveEditor(
        mainHandler: Handler,
        script: String,
        resolve: (Any?) -> Unit,
        reject: (String) -> Unit
    ) {
        mainHandler.post {
            val wv: WebView? = MythicBridge.getActiveWebView()
            if (wv == null) {
                reject("No active editor")
                return@post
            }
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
