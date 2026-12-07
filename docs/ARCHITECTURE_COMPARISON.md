# Architecture Comparison: VS Code vs Crest-IDE

This document compares **VS Code** (`/content/vscode`) and **Crest-IDE + Mythic-Editor** (`/content/Crest-IDE`, `/content/Mythic-Editor`) across five core subsystems, identifying reusable architectural patterns, missing capabilities, and debugging improvements—without introducing VS Code API compatibility.

---

## 1. Extension Host RPC

### VS Code Architecture
* **Core implementation:** `RPCProtocol` (`src/vs/workbench/services/extensions/common/rpcProtocol.ts`) over `IMessagePassingProtocol` (binary framed messages).
* **Proxy routing:** `ProxyIdentifier` (`src/vs/workbench/services/extensions/common/proxyIdentifier.ts`) maps typed `MainContext.*` and `ExtHostContext.*` interfaces (`extHost.protocol.ts`).
* **Health & diagnostics:** Built-in `ResponsiveState` (`UNRESPONSIVE_TIME = 3000ms`, `onDidChangeResponsiveState`) and `IRPCProtocolLogger` (`logIncoming` / `logOutgoing` with byte length, request ID, and initiator).
* **Cancellation:** First-class `_cancelInvokedHandlers` map wired to `CancellationToken` on every async RPC call.

### Crest-IDE Architecture
* **Core implementation:** `ExtensionHost` (`app/src/main/java/com/crestide/core/extensions/host/ExtensionHost.kt`) + `WebViewExtensionTransport` (`WebViewExtensionTransport.kt`) communicating with a sandboxed Blob WebWorker (`editor-core/src/extensions/extension-worker.js`) via `MythicBridge.onExtensionRpc` using JSON-RPC 2.0 strings.
* **Proxy routing:** `RpcProxyId` (`RpcProtocol.kt`) mirrors `ProxyIdentifier` (`MAIN_THREAD_*` and `EXT_HOST_*` domains).
* **Security & isolation:** Per-extension `authTokens` and `CapabilityGranter` (`ExtensionCapability`) checked before every privileged MainThread handler executes; WebWorker shadows `fetch`/`WebSocket`/`XMLHttpRequest` unless `NETWORK` capability is granted.

### Comparison & Gaps
| Aspect | VS Code | Crest-IDE |
|---|---|---|
| Domain proxy routing | `ProxyIdentifier` | `RpcProxyId` (aligned) |
| Capability enforcement | Trust / workspace-level | Per-call `authToken` + `ExtensionCapability` |
| Unresponsive worker detection | `ResponsiveState` (3s heartbeat) | Missing (only `onerror` crash reporting) |
| Per-call RPC timing/size logs | `IRPCProtocolLogger` | String-truncated `AppLogger.d` |
| Serialized vs concurrent dispatch | Concurrent per request | Per-extension queue for lifecycle/commands; direct async dispatch for `ExtHostProcess` & `ExtHostLanguageFeatures` |

---

## 2. Language Server Integration

### VS Code Architecture
* **Protocol bridge:** `MainThreadLanguageFeatures` (`src/vs/workbench/api/browser/mainThreadLanguageFeatures.ts`) ↔ `ExtHostLanguageFeatures` (`extHostLanguageFeatures.ts`).
* **Registration pattern:** Numeric `handle`-based registration (`$registerCompletionsProvider`, `$registerHoverProvider`, `$registerDefinitionSupport`, etc.) with `IDocumentFilterDto[]` selectors and `$unregister(handle)`.
* **Transport:** Language extensions run in a Node Extension Host and spawn language servers via `child_process` / IPC / sockets.

### Crest-IDE Architecture
* **Protocol bridge:** `LanguageFeaturesRpcHandler` (`LanguageFeaturesRpcHandler.kt`) ↔ `ExtHostLanguageFeatures` (`extension-worker.js`) ↔ `MythicBridge` (`MythicBridge.kt`) ↔ `window.CrestEditorAPI` (`editor-core/src/main.js`).
* **Registration pattern:** Handle-based `registerCompletionsProvider` / `unregister` wired directly to `EditorView.registerCompletionProvider` in `Mythic-Editor` (`EditorView.ts`).
* **Transport:** `crest.lsp.createClient(processId)` in `extension-worker.js` implements `Content-Length` framed JSON-RPC 2.0 over `MainThreadProcess` (PRoot stdio).

### Comparison & Gaps
* **Aligned:** Handle-based provider registration, `CancellationToken` forwarding (`$/cancelRequest`), and language-agnostic `ICompletionProvider` in `Mythic-Editor`.
* **Missing in Crest-IDE:**
  * Additional `MainThreadLanguageFeatures` handlers: **Hover**, **Definition / Declaration**, **SignatureHelp**, **DocumentFormatting**, **CodeActions**, and **Rename**.
  * **Document sync delta/content:** `ExtensionSystemManager.notifyDocumentChanged(filePath, versionId)` currently broadcasts only `{ filePath, versionId }` without incremental edits or text, forcing extensions to re-read via `getText()` for `textDocument/didChange`.
  * **URI normalization:** No shared `file://` ↔ PRoot path (`/files`, `/sdcard`) mapper for workspaces outside `/files`.

---

## 3. Debug Adapter Protocol (DAP)

### VS Code Architecture
* **Protocol bridge:** `MainThreadDebugService` (`src/vs/workbench/api/browser/mainThreadDebugService.ts`) ↔ `ExtHostDebugServiceBase` (`extHostDebugService.ts`).
* **Session & transport:** `RawDebugSession` (`src/vs/workbench/contrib/debug/browser/rawDebugSession.ts`) manages DAP `seq` request/response/event correlation; `StreamDebugAdapter` (`src/vs/workbench/contrib/debug/node/debugAdapter.ts`) handles `Content-Length` framed JSON-RPC over stdio/sockets/named pipes.
* **Inspection:** `IDebugAdapterTrackerFactory` observes all incoming/outgoing DAP messages for debugging adapters.

### Crest-IDE Architecture
* **Current state:** DAP is not yet implemented.
* **Reusable foundation already present:** `ProcessRpcHandler` + `encodeLspMessage` / `createLspStreamParser` in `extension-worker.js` already implement `Content-Length` framed JSON-RPC over PRoot stdio—the exact wire framing DAP uses.

### Missing Capabilities for DAP
1. `MainThreadDebug` / `ExtHostDebug` RPC proxies (`startSession`, `stopSession`, `sendDapMessage`, `onDapEvent`).
2. `ViewGutter` / `ViewDecorations` hooks in `Mythic-Editor` for breakpoint gutter icons and active execution line highlight.
3. Breakpoint persistence store + debug state UI (call stack, variables, console) in the Android Compose shell.

---

## 4. Process Lifecycle

### VS Code Architecture
* **Adapter/server processes:** Spawned in Node via `child_process` (`debugAdapter.ts`), terminated cleanly with `killTree` (`src/vs/base/node/processes.ts`) so child subprocesses spawned by wrapper scripts do not orphan.
* **Separation from Terminal UI:** Interactive shells use `MainThreadTerminalService` / `ExtHostTerminalService` (PTY), completely separate from background language/debug server processes.

### Crest-IDE Architecture
* **Process management:** `ProcessRpcHandler` (`ProcessRpcHandler.kt`) uses `ExtensionProcessLauncher` (`RootfsManager.createProcessBuilder` in Void PRoot), strictly separated from `TerminalService` / `TerminalView`.
* **Streaming & isolation:** Dedicated daemon `InputStreamReader` pumps (`stdout`, `stderr`) + `waitFor()` exit watcher; `processes` map enforces `extensionId` ownership; `disposeForExtension(extId)` and `disposeAll()` run on deactivation, reload, and `ExtensionSystemManager.dispose()`.

### Comparison & Gaps
* **Aligned:** Clean separation from Terminal UI, capability gating (`TERMINAL_EXEC`), and automatic deactivation cleanup.
* **Missing / Risks in Crest-IDE:**
  * **Process tree termination:** `Process.destroy()` / `destroyForcibly()` only signals the direct `libcrest-chroot.so` / PRoot child; if a server wrapper spawns grandchildren inside PRoot, they can survive unless killed by process group (`setsid` / negative PID or PRoot `--kill-on-exit`).
  * **Graceful shutdown timeout:** `destroyManagedProcess` immediately destroys without a brief `SIGTERM` grace window.
  * **Stdout backpressure:** Rapid high-volume `stdout` bursts post individual `evaluateJavascript` calls per 4KB chunk; batching or coalescing chunks per 8-16ms would reduce WebView bridge overhead.

---

## 5. Diagnostics and Completion

### VS Code Architecture
* **Diagnostics:** `MainThreadDiagnostics` (`src/vs/workbench/api/browser/mainThreadDiagnostics.ts`) ↔ `ExtHostDiagnostics` (`extHostDiagnostics.ts`). Extensions push owner-scoped markers via `$changeMany(owner, entries)` / `$clear(owner)` into `IMarkerService` (tagged with `origin` to avoid echo loops).
* **Completion:** `SuggestModel` + `CompletionProviderRegistry` orders providers by specificity descending (language-specific before wildcard `*`), supports `CancellationToken`, `triggerCharacters`, and lazy `resolveCompletionItem`.

### Crest-IDE Architecture
* **Completion:** `Mythic-Editor` already implements specificity-grouped `CompletionProviderRegistry` (`src/core/suggest/CompletionTypes.ts`), `SuggestModel` (`SuggestModel.ts`), `CancellationToken`, and `resolveCompletionItem`. End-to-end completion works through `LanguageFeaturesRpcHandler` + `MythicBridge` + `main.js`.
* **Diagnostics:** Not yet implemented. `EditorRpcHandler` provides generic `setDecorations` / `clearDecorations`, and `Mythic-Editor` has `ViewDecorations.ts`, but there is no owner-scoped diagnostics store, squiggle underline renderer, or Problems panel.

---

## 6. Reusable Patterns, Missing Capabilities & Debugging Improvements

### Reusable Architectural Patterns (from VS Code, adapted for Crest)
1. **Handle-based feature proxies (`MainThreadLanguageFeatures`):** Register numeric handles instead of serializing callbacks across WebView; extend the same pattern to Hover, Definition, Formatting, and Diagnostics.
2. **Owner-scoped marker service (`MainThreadDiagnostics`):** Keep a central Kotlin `DiagnosticsRegistry` keyed by `(ownerExtensionId, uri)` so disabling an extension clears only its diagnostics cleanly.
3. **Protocol tracker hook (`IDebugAdapterTracker`-style):** A lightweight message tap on `crest.lsp` / `ProcessRpcHandler` to log raw JSON-RPC frames on demand without modifying extensions.
4. **Unresponsive worker watchdog (`ResponsiveState`):** Track oldest unacknowledged `pendingOutgoingRequests` timestamp in `ExtensionHost` and surface a warning if the WebWorker stalls.

### Prioritized Missing Capabilities
1. **Diagnostics pipeline:** `MainThreadDiagnostics` (`changeMany` / `clear`) + `Mythic-Editor` squiggle decoration type + Problems list.
2. **Incremental `onDidChange` content/edits:** Include `versionId` and `changes` (or debounced text) in `ExtHostEditor.onDidChange` for real-time `textDocument/didChange`.
3. **Additional LSP providers:** `Hover`, `Definition`, `DocumentFormatting` via `LanguageFeaturesRpcHandler` and `EditorView`.
4. **Process-group cleanup & `stdout` chunk batching** in `ProcessRpcHandler` for PRoot stability.
5. **DAP (`MainThreadDebug` / `ExtHostDebug`)** built on top of `ProcessRpcHandler` + `Content-Length` framing.

### Debugging Improvements
* **Structured RPC trace toggle:** Add a debug flag on `ExtensionHost` and `ProcessRpcHandler` to log `(proxy, method, requestId, latencyMs, payloadBytes)` cleanly in `AppLogger` (similar to `IRPCProtocolLogger`).
* **Worker console forwarding:** Currently `console.log` inside extension code goes to Chromium `WebChromeClient`, while `workerLog` goes to `AppLogger` (`ExtWorker`); forwarding `console.warn`/`error` inside the worker sandbox to `workerLog` makes `adb logcat -s ExtWorker:D` self-contained.
* **Extension inspector state dump:** Expose active processes (`processId`, `extensionId`, alive state), registered provider handles, and pending outgoing RPCs in `ExtensionSystemManager` for UI/logcat diagnostics.
