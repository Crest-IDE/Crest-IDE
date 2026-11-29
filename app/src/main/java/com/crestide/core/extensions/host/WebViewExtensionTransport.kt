package com.crestide.core.extensions.host

import android.webkit.WebView
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * [ExtensionTransport] backed by the editor WebView's sandboxed WebWorker
 * (`window.CrestExtensionHost`).
 */
class WebViewExtensionTransport : ExtensionTransport {
    private var webViewRef: WeakReference<WebView>? = null
    private var incomingHandler: ((String) -> Unit)? = null

    fun attachWebView(webView: WebView?) {
        webViewRef = webView?.let { WeakReference(it) }
    }

    fun onMessageFromWebView(messageJson: String) {
        incomingHandler?.invoke(messageJson)
    }

    override fun sendToExtension(messageJson: String) {
        val wv = webViewRef?.get() ?: return
        wv.post {
            val js = "if (window.CrestExtensionHost && window.CrestExtensionHost.receive) { " +
                "window.CrestExtensionHost.receive(" + JSONObject.quote(messageJson) + "); }"
            wv.evaluateJavascript(js, null)
        }
    }

    override fun setIncomingHandler(handler: (messageJson: String) -> Unit) {
        incomingHandler = handler
    }

    override fun dispose() {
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
}
