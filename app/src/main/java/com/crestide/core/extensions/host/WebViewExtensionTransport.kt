package com.crestide.core.extensions.host

import android.webkit.WebView
import com.crestide.core.logger.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * [ExtensionTransport] backed by the editor WebView's sandboxed WebWorker
 * (`window.CrestExtensionHost`). Buffers outgoing messages until the WebView
 * signals that the editor bundle is loaded via [markReady], and micro-batches
 * bursty RPCs (e.g. LSP stdout chunks) into a single `evaluateJavascript` call.
 */
class WebViewExtensionTransport : ExtensionTransport {
    private var webViewRef: WeakReference<WebView>? = null
    private var incomingHandler: ((String) -> Unit)? = null
    private val pendingOutgoing = mutableListOf<String>()
    private val pendingBatch = mutableListOf<String>()
    private var batchFlushScheduled = false
    @Volatile
    private var isReady = false

    fun attachWebView(webView: WebView?) {
        val previous = webViewRef?.get()
        if (previous !== webView) {
            isReady = false
            AppLogger.d(TAG, "Attached WebView=${webView != null}; waiting for editor ready")
        }
        webViewRef = webView?.let { WeakReference(it) }
    }

    @Synchronized
    fun markReady() {
        isReady = true
        val queued = pendingOutgoing.toList()
        pendingOutgoing.clear()
        AppLogger.i(TAG, "Transport ready; flushing ${queued.size} queued RPC message(s)")
        if (queued.isNotEmpty()) {
            enqueueBatch(queued)
        }
    }

    fun onMessageFromWebView(messageJson: String) {
        AppLogger.d(TAG, "RPC <- WebView: ${messageJson.take(180)}")
        incomingHandler?.invoke(messageJson)
    }

    @Synchronized
    override fun sendToExtension(messageJson: String) {
        if (!isReady || webViewRef?.get() == null) {
            AppLogger.d(TAG, "Transport not ready (isReady=$isReady); queued RPC: ${messageJson.take(120)}")
            pendingOutgoing.add(messageJson)
            return
        }
        enqueueBatch(listOf(messageJson))
    }

    private fun enqueueBatch(messages: List<String>) {
        val wv = webViewRef?.get() ?: return
        pendingBatch.addAll(messages)
        if (batchFlushScheduled) return
        batchFlushScheduled = true
        wv.post { flushBatch() }
    }

    private fun flushBatch() {
        val (wv, batch) = synchronized(this) {
            batchFlushScheduled = false
            if (pendingBatch.isEmpty() || !isReady) {
                pendingBatch.clear()
                return
            }
            val activeWv = webViewRef?.get()
            if (activeWv == null) {
                pendingBatch.clear()
                return
            }
            val drained = pendingBatch.toList()
            pendingBatch.clear()
            activeWv to drained
        }

        if (batch.size == 1) {
            val single = batch[0]
            AppLogger.d(TAG, "RPC -> WebView: ${single.take(180)}")
            val js = "if (window.CrestExtensionHost && window.CrestExtensionHost.receive) { " +
                "window.CrestExtensionHost.receive(" + JSONObject.quote(single) + "); } else { " +
                "console.error('[ExtensionTransport] window.CrestExtensionHost missing!'); }"
            wv.evaluateJavascript(js, null)
        } else {
            val arrayJson = JSONArray(batch).toString()
            AppLogger.d(TAG, "RPC -> WebView batch(${batch.size} msgs)")
            val js = "if (window.CrestExtensionHost && window.CrestExtensionHost.receiveBatch) { " +
                "window.CrestExtensionHost.receiveBatch(" + JSONObject.quote(arrayJson) + "); } " +
                "else if (window.CrestExtensionHost && window.CrestExtensionHost.receive) { " +
                "JSON.parse(" + JSONObject.quote(arrayJson) + ").forEach(function(m){ window.CrestExtensionHost.receive(m); }); } " +
                "else { console.error('[ExtensionTransport] window.CrestExtensionHost missing!'); }"
            wv.evaluateJavascript(js, null)
        }
    }

    override fun setIncomingHandler(handler: (messageJson: String) -> Unit) {
        incomingHandler = handler
    }

    /**
     * Terminates the running WebWorker so a reload starts from a clean worker isolate
     * without detaching the active WebView or incoming RPC handler.
     */
    @Synchronized
    fun resetWorker() {
        pendingOutgoing.clear()
        pendingBatch.clear()
        batchFlushScheduled = false
        AppLogger.i(TAG, "Resetting WebWorker isolate")
        val wv = webViewRef?.get() ?: return
        wv.post {
            wv.evaluateJavascript(
                "if (window.CrestExtensionHost && window.CrestExtensionHost.dispose) { window.CrestExtensionHost.dispose(); }",
                null
            )
        }
    }

    @Synchronized
    override fun dispose() {
        isReady = false
        pendingOutgoing.clear()
        pendingBatch.clear()
        batchFlushScheduled = false
        AppLogger.i(TAG, "Disposing WebViewExtensionTransport")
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
        const val TAG = "ExtTransport"
    }
}
