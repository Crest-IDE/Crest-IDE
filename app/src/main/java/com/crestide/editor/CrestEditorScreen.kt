package com.crestide.editor

import android.annotation.SuppressLint
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Hosts the Mythic WebView editor surface with local asset interception and touch-focus routing.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun CrestEditorScreen(
    onWebViewCreated: (WebView) -> Unit,
    bridge: Any,
    backgroundColor: Int = 0xFF1E1E1E.toInt(),
    onEditorFocus: () -> Unit = {},
    /** Invoked once the WebView leaves composition and has been fully destroyed. */
    onWebViewDestroyed: (WebView) -> Unit = {}
) {
    val context = LocalContext.current
    val currentOnEditorFocus by rememberUpdatedState(onEditorFocus)
    val webView = remember {
        WebView(context).apply {
            setBackgroundColor(backgroundColor)
            WebView.setWebContentsDebuggingEnabled(true)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = true
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
            }

            addJavascriptInterface(bridge, "CrestAndroidBridge")

            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    consoleMessage?.let {
                        Log.d("CrestWebView", "[JS Console] ${it.sourceId()}:${it.lineNumber()} -> ${it.message()}")
                    }
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    Log.d("CrestWebView", "WebView page finished loading: $url")
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val url = request?.url?.toString() ?: return null
                    if (url.contains("android_asset/")) {
                        val assetPath = url.substringAfter("android_asset/")
                        try {
                            val inputStream = context.assets.open(assetPath)
                            val mimeType = resolveAssetMimeType(assetPath)
                            return WebResourceResponse(mimeType, "UTF-8", inputStream).apply {
                                responseHeaders = mapOf(
                                    "Access-Control-Allow-Origin" to "*",
                                    "Access-Control-Allow-Methods" to "GET, OPTIONS",
                                    "Access-Control-Allow-Headers" to "*"
                                )
                            }
                        } catch (e: Exception) {
                            Log.e("CrestWebView", "Failed to intercept asset: $assetPath", e)
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }
            }

            setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_DOWN) {
                    currentOnEditorFocus()
                    if (!v.hasFocus()) {
                        v.requestFocus()
                    }
                }
                v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }

            loadUrl("file:///android_asset/editor/index.html")
            onWebViewCreated(this)
        }
    }

    // Keep the native WebView canvas in sync with the active theme so there is no
    // stale pre-paint colour when the theme changes while the editor stays alive.
    LaunchedEffect(backgroundColor) {
        webView.setBackgroundColor(backgroundColor)
    }

    // TEMP DIAGNOSTIC (Layer 5): passive size/first-draw logging only; removed after analysis.
    DisposableEffect(webView) {
        val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            com.crestide.ui.components.TermFlashDiag.onWebViewSize(r - l, b - t, orr - ol, ob - ot)
        }
        val drawListener = ViewTreeObserver.OnDrawListener {
            com.crestide.ui.components.TermFlashDiag.onFirstDraw("editorWebView")
        }
        webView.addOnLayoutChangeListener(layoutListener)
        webView.viewTreeObserver.addOnDrawListener(drawListener)
        onDispose {
            webView.removeOnLayoutChangeListener(layoutListener)
            runCatching { webView.viewTreeObserver.removeOnDrawListener(drawListener) }
        }
    }

    // The surface owns its WebView: destroy it as soon as it leaves composition.
    // Leaving it alive kept a whole editor engine plus its GPU surface allocated,
    // which is what made collapsing a split feel heavy and re-splitting flash.
    DisposableEffect(Unit) {
        onDispose {
            onWebViewDestroyed(webView)
            EditorSurfaceLifecycle.destroy(webView)
        }
    }

    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer(),
        factory = { webView }
    )
}

private fun resolveAssetMimeType(assetPath: String): String = when {
    assetPath.endsWith(".wasm") -> "application/wasm"
    assetPath.endsWith(".scm") -> "text/plain"
    assetPath.endsWith(".js") -> "application/javascript"
    assetPath.endsWith(".css") -> "text/css"
    assetPath.endsWith(".html") -> "text/html"
    assetPath.endsWith(".json") -> "application/json"
    else -> "application/octet-stream"
}
