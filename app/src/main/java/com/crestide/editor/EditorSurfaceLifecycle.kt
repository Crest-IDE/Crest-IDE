package com.crestide.editor

import android.view.ViewGroup
import android.webkit.WebView
import java.util.Collections
import java.util.WeakHashMap

/**
 * Single point of teardown for editor WebViews.
 *
 * Editor surfaces are created and destroyed by composition (`CrestEditorScreen`), but
 * the Activity also drops whatever is still registered when it is destroyed. Both
 * paths go through here so a WebView is never destroyed twice, and never while it is
 * still attached to a view hierarchy (which leaves the platform logging errors and
 * can leak the rendering surface).
 */
object EditorSurfaceLifecycle {

    private val destroyedWebViews =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<WebView, Boolean>()))

    /** Destroys [webView] exactly once; later calls for the same instance are no-ops. */
    fun destroy(webView: WebView?) {
        val wv = webView ?: return
        if (!destroyedWebViews.add(wv)) return
        runCatching {
            wv.stopLoading()
            wv.loadUrl("about:blank")
        }
        runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
        runCatching { wv.destroy() }
    }

    /** True once [webView] went through [destroy] and must not be touched again. */
    fun isDestroyed(webView: WebView?): Boolean =
        webView != null && destroyedWebViews.contains(webView)
}
