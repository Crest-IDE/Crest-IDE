package com.crestide.core.extensions.host

import com.crestide.core.diagnostics.MarkerData
import com.crestide.core.diagnostics.MarkerService
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.logger.AppLogger
import org.json.JSONArray

/**
 * Bridges `MainThreadDiagnostics` RPC (`changeMany`, `clear`) to [MarkerService],
 * scoping marker ownership per extension (mirroring VS Code's `MainThreadDiagnostics`).
 */
class DiagnosticsRpcHandler(
    private val markerService: MarkerService
) {
    fun register(host: ExtensionHost) {
        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_DIAGNOSTICS,
            method = "changeMany",
            requiredCapability = ExtensionCapability.EDITOR_DECORATIONS
        ) { extId, params ->
            val rawOwner = params.optString("owner", "default").ifBlank { "default" }
            val scopedOwner = scopeOwner(extId, rawOwner)
            val entriesArr = params.optJSONArray("entries") ?: JSONArray()
            val entries = buildList(entriesArr.length()) {
                for (i in 0 until entriesArr.length()) {
                    val entryObj = entriesArr.optJSONObject(i) ?: continue
                    val uri = entryObj.optString("uri", "")
                    if (uri.isEmpty()) continue
                    val markersArr = entryObj.optJSONArray("markers") ?: JSONArray()
                    val markers = buildList(markersArr.length()) {
                        for (j in 0 until markersArr.length()) {
                            val mObj = markersArr.optJSONObject(j) ?: continue
                            add(MarkerData.fromJson(mObj))
                        }
                    }
                    add(uri to markers)
                }
            }
            markerService.changeMany(scopedOwner, entries)
            AppLogger.d(TAG, "changeMany owner='$scopedOwner' entries=${entries.size}")
            true
        }

        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_DIAGNOSTICS,
            method = "clear",
            requiredCapability = ExtensionCapability.EDITOR_DECORATIONS
        ) { extId, params ->
            val rawOwner = params.optString("owner", "default").ifBlank { "default" }
            val scopedOwner = scopeOwner(extId, rawOwner)
            markerService.clearOwner(scopedOwner)
            AppLogger.d(TAG, "clear owner='$scopedOwner'")
            true
        }
    }

    fun disposeForExtension(extensionId: String) {
        markerService.clearOwnersByPrefix("$extensionId:")
    }

    private fun scopeOwner(extensionId: String, owner: String): String = "$extensionId:$owner"

    private companion object {
        const val TAG = "DiagnosticsRpc"
    }
}
