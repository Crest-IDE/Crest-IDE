package com.crestide.core.extensions.host

import android.util.Log
import android.webkit.WebView
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * [ExtensionTransport] backed by the editor WebView's sandboxed WebWorker
 * (`window.CrestExtensionHost`). Buffers outgoing messages until the WebView
 * signals that the editor bundle is loaded via [markReady].
 */
class WebViewExtensionTransport : ExtensionTransport {
    private var webViewRef: WeakReference<WebView>? = null
    private var incomingHandler: ((String) -> Unit)? = null
    private val pendingOutgoing = mutableListOf<String>()
    @Volatile
    private var isReady = false

    fun attachWebView(webView: WebView?) {
        val previous = webViewRef?.get()
        if (previous !== webView) {
            isReady = false
        }
        webViewRef = webView?.let { WeakReference(it) }
    }

    @Synchronized
    fun markReady() {
        isReady = true
        val queued = pendingOutgoing.toList()
        pendingOutgoing.clear()
        Log.d(TAG, "Transport ready; flushing ${queued.size} queued message(s)")
        queued.forEach { dispatchToWebView(it) }
    }

    fun onMessageFromWebView(messageJson: String) {
        Log.d(TAG, "RPC <- WebView: ${messageJson.take(160)}")
        incomingHandler?.invoke(messageJson)
    }

    @Synchronized
    override fun sendToExtension(messageJson: String) {
        if (!isReady || webViewRef?.get() == null) {
            Log.d(TAG, "Transport not ready; queueing RPC: ${messageJson.take(120)}")
            pendingOutgoing.add(messageJson)
            return
        }
        dispatchToWebView(messageJson)
    }

    private fun dispatchToWebView(messageJson: String) {
        val wv = webViewRef?.get() ?: return
        Log.d(TAG, "RPC -> WebView: ${messageJson.take(160)}")
        wv.post {
            val js = "if (window.CrestExtensionHost && window.CrestExtensionHost.receive) { " +
                "window.CrestExtensionHost.receive(" + JSONObject.quote(messageJson) + "); } else { " +
                "console.error('[ExtensionTransport] window.CrestExtensionHost missing!'); }"
            wv.evaluateJavascript(js, null)
        }
    }

    override fun setIncomingHandler(handler: (messageJson: String) -> Unit) {
        incomingHandler = handler
    }

    @Synchronized
    override fun dispose() {
        isReady = false
        pendingOutgoing.clear()
        val wv = webViewRef?.get()
        wv?.post {
            wv.evaluateJavascript(
                "if (window.CrestExtensionHost && window.CrestExtensionHost.dispose) { window.CrestExtensionHost.dispose(); }",
                null
            )
        }
        webViewRef = null
        incomingHandler = null
    }

    private companion object {
        const val TAG = "ExtensionSystem"
    }
}
