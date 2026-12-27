/**
 * Crest-IDE Sandboxed Extension Host Worker
 *
 * GENERATED FILE — DO NOT EDIT DIRECTLY.
 * Edit modules under src/extensions/worker/ and run: npm run build:worker
 */
(() => {
  'use strict';

// --- cancellation.js ---
/**
 * Cancellation & Disposable primitives modeled after VS Code's
 * `CancellationTokenSource` and `DisposableStore`.
 */
function toDisposable(fn) {
  let disposed = false;
  return {
    dispose() {
      if (disposed) return;
      disposed = true;
      fn();
    }
  };
}
class DisposableStore {
  constructor(onError = null) {
    this._toDispose = [];
    this._isDisposed = false;
    this._onError = onError;
  }

  get isDisposed() {
    return this._isDisposed;
  }

  add(disposable) {
    if (!disposable || typeof disposable.dispose !== 'function') {
      return disposable;
    }
    if (this._isDisposed) {
      this._safeDispose(disposable);
      return disposable;
    }
    this._toDispose.push(disposable);
    return disposable;
  }

  dispose() {
    if (this._isDisposed) return;
    this._isDisposed = true;
    // Dispose in reverse registration order (VS Code DisposableStore pattern).
    for (let i = this._toDispose.length - 1; i >= 0; i--) {
      this._safeDispose(this._toDispose[i]);
    }
    this._toDispose.length = 0;
  }

  _safeDispose(disposable) {
    try {
      const maybePromise = disposable.dispose();
      if (maybePromise && typeof maybePromise.catch === 'function') {
        maybePromise.catch((err) => {
          if (this._onError) this._onError(err, true);
        });
      }
    } catch (err) {
      if (this._onError) this._onError(err, false);
    }
  }
}
class CancellationTokenSource {
  constructor() {
    this._cancelled = false;
    this._listeners = new Set();
    const selfSource = this;

    this.token = Object.freeze({
      get isCancellationRequested() {
        return selfSource._cancelled;
      },
      onCancellationRequested(listener) {
        if (typeof listener !== 'function') {
          throw new TypeError('Cancellation listener must be a function');
        }
        if (selfSource._cancelled) {
          listener();
          return { dispose() {} };
        }
        selfSource._listeners.add(listener);
        return {
          dispose: () => selfSource._listeners.delete(listener)
        };
      }
    });
  }

  cancel() {
    if (this._cancelled) return;
    this._cancelled = true;
    for (const listener of Array.from(this._listeners)) {
      try {
        listener();
      } catch (_) {}
    }
    this._listeners.clear();
  }

  dispose() {
    this.cancel();
  }
}

// --- rpcProtocol.js ---
/**
 * Typed ProxyIdentifier & JSON-RPC 2.0 Protocol modeled after VS Code's
 * `proxyIdentifier.ts` and `rpcProtocol.ts`.
 */
class ProxyIdentifier {
  constructor(sid) {
    this.sid = sid;
  }
}
function createProxyIdentifier(identifier) {
  return new ProxyIdentifier(identifier);
}
const MAIN_THREAD_PROXIES = Object.freeze({
  Commands: createProxyIdentifier('MainThreadCommands'),
  Window: createProxyIdentifier('MainThreadWindow'),
  Editor: createProxyIdentifier('MainThreadEditor'),
  Workspace: createProxyIdentifier('MainThreadWorkspace'),
  Process: createProxyIdentifier('MainThreadProcess'),
  LanguageFeatures: createProxyIdentifier('MainThreadLanguageFeatures'),
  Diagnostics: createProxyIdentifier('MainThreadDiagnostics')
});
const EXT_HOST_PROXIES = Object.freeze({
  Lifecycle: createProxyIdentifier('ExtHostLifecycle'),
  Commands: createProxyIdentifier('ExtHostCommands'),
  Editor: createProxyIdentifier('ExtHostEditor'),
  Process: createProxyIdentifier('ExtHostProcess'),
  LanguageFeatures: createProxyIdentifier('ExtHostLanguageFeatures')
});

const CONCURRENT_PROXIES = new Set([
  EXT_HOST_PROXIES.Process.sid,
  EXT_HOST_PROXIES.LanguageFeatures.sid
]);
class RpcProtocol {
  constructor(transport = null) {
    this._transport = transport || ((msg) => self.postMessage(msg));
    this._locals = new Map();
    this._pendingRequests = new Map();
    this._extensionQueues = new Map();
    this._nextRpcId = 1;
  }

  set(identifier, instance) {
    const sid = identifier instanceof ProxyIdentifier ? identifier.sid : String(identifier);
    this._locals.set(sid, instance);
    return instance;
  }

  getProxy(identifier, extensionId, authToken) {
    const sid = identifier instanceof ProxyIdentifier ? identifier.sid : String(identifier);
    const protocol = this;
    return new Proxy(Object.create(null), {
      get(_target, prop) {
        if (typeof prop !== 'string') return undefined;
        return (params = {}) => protocol.sendRequest(extensionId, authToken, sid, prop, params);
      }
    });
  }

  workerLog(level, message) {
    this._transport(
      JSON.stringify({
        __workerLog: true,
        level,
        message: String(message)
      })
    );
  }

  sendRequest(extensionId, token, proxy, method, params = {}) {
    const id = `ext_${this._nextRpcId++}`;
    return new Promise((resolve, reject) => {
      this._pendingRequests.set(id, { resolve, reject });
      const payload = {
        jsonrpc: '2.0',
        id,
        extensionId,
        proxy,
        method,
        params
      };
      if (token) {
        payload.token = token;
      }
      this._transport(JSON.stringify(payload));
    });
  }

  sendResponse(id, result, errorMessage) {
    if (!id) return;
    const payload = { jsonrpc: '2.0', id };
    if (errorMessage) {
      payload.error = { message: String(errorMessage) };
    } else {
      payload.result = result ?? true;
    }
    this._transport(JSON.stringify(payload));
  }

  handleRawMessage(rawData) {
    let parsed = null;
    try {
      parsed = typeof rawData === 'string' ? JSON.parse(rawData) : rawData;
    } catch (err) {
      this.workerLog('error', `Invalid JSON message: ${err?.message || err}`);
      return;
    }
    if (!parsed) return;

    // Support batched RPC frames from WebViewExtensionTransport.
    if (Array.isArray(parsed)) {
      for (const item of parsed) {
        this.handleRawMessage(item);
      }
      return;
    }

    // Resolve pending extension -> host RPC responses immediately (never queue behind callbacks).
    if (parsed.id && !parsed.method && this._pendingRequests.has(parsed.id)) {
      const { resolve, reject } = this._pendingRequests.get(parsed.id);
      this._pendingRequests.delete(parsed.id);
      if (parsed.error) {
        reject(new Error(parsed.error.message || 'RPC Error'));
      } else {
        resolve(parsed.result);
      }
      return;
    }

    // Process I/O and language feature requests must not queue behind each other
    // (otherwise an in-flight completion awaiting stdout would deadlock).
    if (CONCURRENT_PROXIES.has(parsed.proxy)) {
      this._dispatchIncoming(parsed).catch((err) =>
        this.workerLog('error', `Async dispatch error (${parsed.proxy}.${parsed.method}): ${err?.message || err}`)
      );
      return;
    }

    // Serialize lifecycle/commands/editor events per extension so one slow extension doesn't stall others.
    this._enqueueForExtension(parsed.extensionId, () => this._dispatchIncoming(parsed));
  }

  _enqueueForExtension(extensionId, task) {
    const key = extensionId || '__global__';
    const prev = this._extensionQueues.get(key) || Promise.resolve();
    const next = prev
      .then(task)
      .catch((err) => this.workerLog('error', `Dispatch error (${key}): ${err?.message || err}`));
    this._extensionQueues.set(key, next);
  }

  async _dispatchIncoming(msg) {
    if (!msg || !msg.proxy || !msg.method) return;
    const target = this._locals.get(msg.proxy);
    if (!target || typeof target[msg.method] !== 'function') {
      if (msg.id) {
        this.sendResponse(msg.id, null, `No handler for ${msg.proxy}.${msg.method}`);
      }
      return;
    }
    await target[msg.method](msg);
  }
}

// --- extHostCommands.js ---
class ExtHostCommands {
  constructor(rpc) {
    this._rpc = rpc;
    this._callbacks = new Map();
  }

  createApi(extensionId, token) {
    const rpc = this._rpc;
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Commands, extensionId, token);
    const callbacks = this._callbacks;

    return Object.freeze({
      registerCommand(commandId, callback) {
        if (typeof commandId !== 'string' || commandId.length === 0) {
          throw new TypeError('Command id must be a non-empty string');
        }
        if (typeof callback !== 'function') {
          throw new TypeError('Command callback must be a function');
        }
        const existing = callbacks.get(commandId);
        if (existing && existing.extensionId !== extensionId) {
          throw new Error(`Command '${commandId}' is already registered by '${existing.extensionId}'`);
        }
        // Same extension re-registers: replace the callback, like VS Code.
        const entry = { extensionId, callback, disposed: false };
        callbacks.set(commandId, entry);

        // The main thread is the authority on ownership: it rejects ids owned by
        // another extension (manifest or runtime) instead of silently overwriting.
        Promise.resolve()
          .then(() => mainThread.register({ commandId }))
          .catch((err) => {
            if (callbacks.get(commandId) === entry) {
              callbacks.delete(commandId);
            }
            rpc.workerLog(
              'error',
              `Failed to register command '${commandId}': ${err?.message || err}`
            );
          });

        return {
          dispose() {
            if (entry.disposed) return;
            entry.disposed = true;
            if (callbacks.get(commandId) === entry) {
              callbacks.delete(commandId);
            }
            Promise.resolve()
              .then(() => mainThread.unregister({ commandId }))
              .catch((err) => {
                rpc.workerLog(
                  'warn',
                  `Failed to unregister command '${commandId}': ${err?.message || err}`
                );
              });
          }
        };
      },
      executeCommand(commandId, args = {}) {
        return mainThread.execute({ commandId, args });
      }
    });
  }

  /**
   * Invoked by the main thread as `ExtHostCommands.execute`. Must always reply so
   * the caller's pending request settles with the real callback result or error.
   */
  async execute(msg) {
    const commandId = msg.params?.commandId;
    if (!commandId) {
      this._rpc.sendResponse(msg.id, null, "Missing 'commandId'");
      return;
    }
    const entry = this._callbacks.get(commandId);
    if (!entry) {
      this._rpc.sendResponse(msg.id, null, `No command '${commandId}' is registered`);
      return;
    }
    try {
      this._rpc.workerLog('info', `Executing command: ${commandId}`);
      const result = await entry.callback(msg.params?.args);
      this._rpc.sendResponse(msg.id, result ?? null);
    } catch (err) {
      const message = err?.message || String(err);
      this._rpc.workerLog('error', `Command '${commandId}' error: ${message}`);
      this._rpc.sendResponse(msg.id, null, message);
    }
  }

  hasCallback(commandId) {
    return this._callbacks.has(commandId);
  }

  disposeForExtension(extensionId) {
    for (const [cmdId, cmdEntry] of this._callbacks.entries()) {
      if (cmdEntry.extensionId === extensionId) {
        this._callbacks.delete(cmdId);
      }
    }
  }
}

// --- extHostWindow.js ---
class ExtHostWindow {
  constructor(rpc) {
    this._rpc = rpc;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Window, extensionId, token);
    return Object.freeze({
      showMessage(message, level = 'info') {
        return mainThread.showMessage({
          message: String(message),
          level
        });
      }
    });
  }
}

// --- extHostDocuments.js ---
/**
 * Worker-side TextDocument mirror modeled after VS Code's
 * `extHostDocuments.ts` & `extHostDocumentData.ts`.
 *
 * Eliminates `MainThreadEditor.getText()` RPC round-trips once a document
 * is opened/synced into the worker.
 */
class ExtHostDocumentData {
  constructor({ uri, filePath, languageId, version, text }) {
    this.uri = uri || filePath || '';
    this.filePath = filePath || uri || '';
    this.languageId = languageId || 'plaintext';
    this.version = Number(version) || 1;
    this._text = typeof text === 'string' ? text : null;
    this._lines = null;
  }

  get hasContent() {
    return typeof this._text === 'string';
  }

  getText() {
    return this._text ?? '';
  }

  get lineCount() {
    return this._ensureLines().length;
  }

  lineAt(lineNumber) {
    const lines = this._ensureLines();
    const idx = Math.max(0, Math.min(lines.length - 1, (Number(lineNumber) || 1) - 1));
    return {
      lineNumber: idx + 1,
      text: lines[idx] ?? ''
    };
  }

  update({ text, version, languageId }) {
    if (typeof text === 'string') {
      this._text = text;
      this._lines = null;
    }
    if (version !== undefined && version !== null) {
      this.version = Number(version) || this.version;
    }
    if (typeof languageId === 'string' && languageId.length > 0) {
      this.languageId = languageId;
    }
  }

  _ensureLines() {
    if (this._lines === null) {
      this._lines = (this._text ?? '').split(/\r?\n/);
    }
    return this._lines;
  }
}
class ExtHostDocuments {
  constructor() {
    this._documents = new Map();
    this._activeKey = null;
  }

  onDidOpen(params = {}) {
    const key = this._normalizeKey(params.uri || params.filePath);
    if (!key) return null;
    let doc = this._documents.get(key);
    if (!doc) {
      doc = new ExtHostDocumentData({
        uri: params.uri || params.filePath,
        filePath: params.filePath || params.uri,
        languageId: params.languageId,
        version: params.versionId ?? 1,
        text: params.text
      });
      this._documents.set(key, doc);
    } else {
      doc.update({
        text: params.text,
        version: params.versionId,
        languageId: params.languageId
      });
    }
    this._activeKey = key;
    return doc;
  }

  onDidChange(params = {}) {
    const key = this._normalizeKey(params.uri || params.filePath);
    if (!key) return null;
    let doc = this._documents.get(key);
    if (!doc) {
      doc = new ExtHostDocumentData({
        uri: params.uri || params.filePath,
        filePath: params.filePath || params.uri,
        languageId: params.languageId,
        version: params.versionId ?? 1,
        text: params.text
      });
      this._documents.set(key, doc);
    } else {
      doc.update({
        text: params.text,
        version: params.versionId,
        languageId: params.languageId
      });
    }
    this._activeKey = key;
    return doc;
  }

  getDocument(uriOrPath) {
    const key = this._normalizeKey(uriOrPath);
    return key ? this._documents.get(key) || null : null;
  }

  getActiveDocument() {
    return this._activeKey ? this._documents.get(this._activeKey) || null : null;
  }

  clear() {
    this._documents.clear();
    this._activeKey = null;
  }

  _normalizeKey(raw) {
    if (!raw) return '';
    return String(raw).replace(/^file:\/\//, '');
  }
}

// --- extHostEditor.js ---
class ExtHostEditor {
  constructor(rpc, documents = null) {
    this._rpc = rpc;
    this._documents = documents;
    this._openListeners = new Map();
    this._changeListeners = new Map();
    this._saveListeners = new Map();
    this._nextListenerId = 1;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Editor, extensionId, token);
    const documents = this._documents;
    const addListener = (map, listener, name) => {
      if (typeof listener !== 'function') {
        throw new TypeError(`${name} listener must be a function`);
      }
      const id = this._nextListenerId++;
      map.set(id, { extensionId, listener });
      return { dispose: () => map.delete(id) };
    };

    return Object.freeze({
      getActiveDocument: () => mainThread.getActiveDocument(),
      getMirroredDocument: (uriOrPath) => {
        if (!documents) return null;
        return uriOrPath ? documents.getDocument(uriOrPath) : documents.getActiveDocument();
      },
      getSelection: () => mainThread.getSelection(),
      setSelection: (startLineNumber, startColumn, endLineNumber, endColumn) =>
        mainThread.setSelection({
          startLineNumber: Number(startLineNumber) || 1,
          startColumn: Number(startColumn) || 1,
          endLineNumber: Number(endLineNumber ?? startLineNumber) || 1,
          endColumn: Number(endColumn ?? startColumn) || 1
        }),
      revealLine: (lineNumber, column = 1) =>
        mainThread.revealLine({
          lineNumber: Number(lineNumber) || 1,
          column: Number(column) || 1
        }),
      getText: () => {
        const active = documents ? documents.getActiveDocument() : null;
        if (active && active.hasContent) {
          return Promise.resolve(active.getText());
        }
        return mainThread.getText();
      },
      getLine: (lineNumber) => {
        const active = documents ? documents.getActiveDocument() : null;
        if (active && active.hasContent) {
          return Promise.resolve(active.lineAt(lineNumber));
        }
        return mainThread.getText().then((text) => {
          const lines = String(text ?? '').split(/\r?\n/);
          const idx = Math.max(0, Math.min(lines.length - 1, (Number(lineNumber) || 1) - 1));
          return { lineNumber: idx + 1, text: lines[idx] ?? '' };
        });
      },
      setText: (text) => mainThread.setText({ text: String(text) }),
      insertText: (text) => mainThread.insertText({ text: String(text) }),
      applyEdits(edits) {
        if (!Array.isArray(edits)) {
          throw new TypeError('applyEdits expects an array of edits');
        }
        return mainThread.applyEdits({ edits });
      },
      setDecorations: (key, items) =>
        mainThread.setDecorations({
          key: String(key),
          items: Array.isArray(items) ? items : []
        }),
      clearDecorations: (key) => mainThread.clearDecorations({ key: String(key) }),
      onDidOpen: (listener) => addListener(this._openListeners, listener, 'onDidOpen'),
      onDidChange: (listener) => addListener(this._changeListeners, listener, 'onDidChange'),
      onDidSave: (listener) => addListener(this._saveListeners, listener, 'onDidSave')
    });
  }

  async onDidOpen(msg) {
    if (this._documents) {
      this._documents.onDidOpen(msg.params || {});
    }
    await this._dispatchListeners(this._openListeners, msg, 'onDidOpen');
  }

  async onDidChange(msg) {
    if (this._documents) {
      this._documents.onDidChange(msg.params || {});
    }
    await this._dispatchListeners(this._changeListeners, msg, 'onDidChange');
  }

  async onDidSave(msg) {
    await this._dispatchListeners(this._saveListeners, msg, 'onDidSave');
  }

  async _dispatchListeners(map, msg, eventName) {
    for (const entry of map.values()) {
      if (entry.extensionId === msg.extensionId) {
        try {
          await entry.listener(msg.params || {});
        } catch (err) {
          this._rpc.workerLog('error', `${eventName} error: ${err?.message || err}`);
        }
      }
    }
  }

  disposeForExtension(extensionId) {
    for (const map of [this._openListeners, this._changeListeners, this._saveListeners]) {
      for (const [id, entry] of map.entries()) {
        if (entry.extensionId === extensionId) map.delete(id);
      }
    }
  }
}

// --- extHostWorkspace.js ---
class ExtHostWorkspace {
  constructor(rpc) {
    this._rpc = rpc;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Workspace, extensionId, token);
    return Object.freeze({
      getRootPath: () => mainThread.getRootPath(),
      readFile: (relativePath) => mainThread.readFile({ path: String(relativePath) }),
      writeFile: (relativePath, content) =>
        mainThread.writeFile({
          path: String(relativePath),
          content: String(content)
        }),
      findFiles: (glob = '**/*', maxResults = 200) =>
        mainThread.findFiles({
          glob: String(glob),
          maxResults: Number(maxResults) || 200
        })
    });
  }
}

// --- extHostProcess.js ---
class ExtHostProcess {
  constructor(rpc) {
    this._rpc = rpc;
    this._stdoutListeners = new Map();
    this._stderrListeners = new Map();
    this._exitListeners = new Map();
    this._ownedProcesses = new Map(); // processId -> extensionId
    this._nextListenerId = 1;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Process, extensionId, token);
    const ownedProcesses = this._ownedProcesses;
    const addListener = (map, listener, name) => {
      if (typeof listener !== 'function') {
        throw new TypeError(`${name} listener must be a function`);
      }
      const id = this._nextListenerId++;
      map.set(id, { extensionId, listener });
      return { dispose: () => map.delete(id) };
    };

    return Object.freeze({
      async spawn(command, args = [], options = {}) {
        const res = await mainThread.spawn({
          command: String(command),
          args: Array.isArray(args) ? args.map(String) : [],
          cwd: options.cwd ? String(options.cwd) : '',
          env: options.env && typeof options.env === 'object' ? options.env : {}
        });
        if (res && res.processId) {
          ownedProcesses.set(res.processId, extensionId);
        }
        return res;
      },
      writeStdin(processId, data) {
        return mainThread.writeStdin({
          processId: String(processId),
          data: String(data)
        });
      },
      kill(processId) {
        ownedProcesses.delete(String(processId));
        return mainThread.kill({
          processId: String(processId)
        });
      },
      onStdout: (listener) => addListener(this._stdoutListeners, listener, 'onStdout'),
      onStderr: (listener) => addListener(this._stderrListeners, listener, 'onStderr'),
      onExit: (listener) => addListener(this._exitListeners, listener, 'onExit')
    });
  }

  async onStdout(msg) {
    await this._dispatchListeners(this._stdoutListeners, msg, 'onStdout');
  }

  async onStderr(msg) {
    await this._dispatchListeners(this._stderrListeners, msg, 'onStderr');
  }

  async onExit(msg) {
    if (msg.params?.processId) {
      this._ownedProcesses.delete(msg.params.processId);
    }
    await this._dispatchListeners(this._exitListeners, msg, 'onExit');
  }

  async _dispatchListeners(map, msg, method) {
    for (const entry of map.values()) {
      if (entry.extensionId === msg.extensionId) {
        try {
          await entry.listener(msg.params || {});
        } catch (err) {
          this._rpc.workerLog('error', `ExtHostProcess.${method} error: ${err?.message || err}`);
        }
      }
    }
  }

  disposeForExtension(extensionId) {
    for (const map of [this._stdoutListeners, this._stderrListeners, this._exitListeners]) {
      for (const [id, entry] of map.entries()) {
        if (entry.extensionId === extensionId) map.delete(id);
      }
    }
    for (const [procId, ownerId] of this._ownedProcesses.entries()) {
      if (ownerId === extensionId) this._ownedProcesses.delete(procId);
    }
  }
}

// --- extHostDiagnostics.js ---
const DiagnosticSeverity = Object.freeze({
  Hint: 1,
  Info: 2,
  Warning: 4,
  Error: 8
});

function finiteFloor(value, fallback) {
  const number = Number(value);
  return Number.isFinite(number) ? Math.floor(number) : fallback;
}

function normalizeMarkerRange(m) {
  let startLineNumber = Math.max(1, finiteFloor(m?.startLineNumber, 1));
  let startColumn = Math.max(1, finiteFloor(m?.startColumn, 1));
  let endLineNumber = Math.max(1, finiteFloor(m?.endLineNumber, startLineNumber));
  let endColumn = Math.max(1, finiteFloor(m?.endColumn, startColumn + 1));
  if (endLineNumber < startLineNumber || (endLineNumber === startLineNumber && endColumn < startColumn)) {
    [startLineNumber, endLineNumber] = [endLineNumber, startLineNumber];
    [startColumn, endColumn] = [endColumn, startColumn];
  }
  return { startLineNumber, startColumn, endLineNumber, endColumn };
}

function normalizeDiagnosticTags(tags) {
  if (!Array.isArray(tags)) return undefined;
  const result = [];
  for (const tag of tags) {
    const value = Number(tag);
    if ((value === 1 || value === 2) && !result.includes(value)) result.push(value);
  }
  return result.length > 0 ? result : undefined;
}

function normalizeCodeDescription(m) {
  const href = m?.codeDescription?.href ?? m?.codeDescriptionHref;
  return typeof href === 'string' && href.length > 0 ? { href } : undefined;
}

function normalizeRelatedInformation(relatedInformation) {
  if (!Array.isArray(relatedInformation)) return undefined;
  const result = [];
  for (const item of relatedInformation) {
    const uri = item?.uri ?? item?.resource ?? item?.location?.uri;
    const rangeSource = item?.range ?? item?.location?.range ?? item;
    if (typeof uri !== 'string' || !rangeSource || typeof rangeSource !== 'object') continue;
    const range = rangeSource.startLineNumber !== undefined || rangeSource.startColumn !== undefined
      ? normalizeMarkerRange(rangeSource)
      : normalizeMarkerRange({
          startLineNumber: finiteFloor(rangeSource.start?.line, 0) + 1,
          startColumn: finiteFloor(rangeSource.start?.character, 0) + 1,
          endLineNumber: finiteFloor(rangeSource.end?.line, finiteFloor(rangeSource.start?.line, 0)) + 1,
          endColumn: finiteFloor(rangeSource.end?.character, finiteFloor(rangeSource.start?.character, 0)) + 1
        });
    result.push({ uri: String(uri), range, message: String(item?.message || '') });
  }
  return result.length > 0 ? result : undefined;
}

function normalizeMarker(m) {
  const marker = {
    severity: Number(m?.severity) || DiagnosticSeverity.Error,
    message: String(m?.message || ''),
    ...normalizeMarkerRange(m),
    source: m?.source ? String(m.source) : '',
    code: m?.code !== undefined && m?.code !== null
      ? String(typeof m.code === 'object' ? m.code.value ?? '' : m.code)
      : ''
  };
  const tags = normalizeDiagnosticTags(m?.tags);
  if (tags) marker.tags = tags;
  const codeDescription = normalizeCodeDescription(m);
  if (codeDescription) marker.codeDescription = codeDescription;
  const relatedInformation = normalizeRelatedInformation(m?.relatedInformation);
  if (relatedInformation) marker.relatedInformation = relatedInformation;
  return marker;
}
class ExtHostDiagnostics {
  constructor(rpc) {
    this._rpc = rpc;
    this._ownedCollections = new Map(); // collectionId -> { extensionId, dispose }
    this._nextCollectionId = 1;
  }

  createDiagnosticCollection(extensionId, token, name = 'default') {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Diagnostics, extensionId, token);
    const collectionId = this._nextCollectionId++;
    const owner = `${String(name || 'default')}#${collectionId}`;
    const data = new Map();
    const ownedCollections = this._ownedCollections;
    const rpc = this._rpc;
    let disposed = false;

    function syncEntries(uris) {
      if (disposed || uris.length === 0) return;
      const entries = uris.map((u) => ({
        uri: u,
        markers: data.get(u) || []
      }));
      mainThread.changeMany({ owner, entries }).catch((err) =>
        rpc.workerLog('error', `Diagnostics.changeMany failed: ${err?.message || err}`)
      );
    }

    const collection = Object.freeze({
      name: String(name || 'default'),
      set(first, diagnostics) {
        if (disposed) throw new Error('DiagnosticCollection is disposed');
        if (!first) {
          this.clear();
          return;
        }
        const touched = [];
        if (typeof first === 'string') {
          if (!diagnostics) {
            this.delete(first);
            return;
          }
          const list = Array.isArray(diagnostics) ? diagnostics.map(normalizeMarker) : [];
          if (list.length === 0) data.delete(first);
          else data.set(first, list);
          touched.push(first);
        } else if (Array.isArray(first)) {
          for (const tuple of first) {
            if (!Array.isArray(tuple) || typeof tuple[0] !== 'string') continue;
            const [u, items] = tuple;
            const list = Array.isArray(items) ? items.map(normalizeMarker) : [];
            if (list.length === 0) data.delete(u);
            else data.set(u, list);
            if (!touched.includes(u)) touched.push(u);
          }
        }
        syncEntries(touched);
      },
      delete(uri) {
        if (disposed) return;
        if (data.delete(String(uri))) {
          syncEntries([String(uri)]);
        }
      },
      clear() {
        if (disposed) return;
        data.clear();
        mainThread.clear({ owner }).catch((err) =>
          rpc.workerLog('error', `Diagnostics.clear failed: ${err?.message || err}`)
        );
      },
      get(uri) {
        return data.get(String(uri));
      },
      has(uri) {
        return data.has(String(uri));
      },
      forEach(cb) {
        for (const [u, items] of data.entries()) {
          cb(u, items, collection);
        }
      },
      dispose() {
        if (disposed) return;
        collection.clear();
        disposed = true;
        ownedCollections.delete(collectionId);
      }
    });

    ownedCollections.set(collectionId, {
      extensionId,
      dispose: () => collection.dispose()
    });
    return collection;
  }

  disposeForExtension(extensionId) {
    for (const [colId, col] of this._ownedCollections.entries()) {
      if (col.extensionId === extensionId) {
        this._ownedCollections.delete(colId);
        col.dispose();
      }
    }
  }
}

// --- extHostLanguageFeatures.js ---
/**
 * VS Code-style Language Feature Adapters (`extHostLanguageFeatures.ts`).
 * Each provider type is wrapped in a dedicated Adapter class so registration,
 * cancellation, normalization, and disposal follow a uniform lifecycle.
 */

class CompletionAdapter {
  constructor(documents, provider) {
    this._documents = documents;
    this._provider = provider;
  }

  provideCompletionItems(uri, position, context, token) {
    const doc = this._documents ? this._documents.getDocument(uri) : null;
    return Promise.resolve(
      this._provider.provideCompletionItems({ uri, document: doc, position, context }, token)
    );
  }

  resolveCompletionItem(item, token) {
    if (typeof this._provider.resolveCompletionItem !== 'function') {
      return Promise.resolve(item);
    }
    return Promise.resolve(this._provider.resolveCompletionItem(item, token));
  }
}

class HoverAdapter {
  constructor(documents, provider) {
    this._documents = documents;
    this._provider = provider;
  }

  async provideHover(uri, position, token) {
    const doc = this._documents ? this._documents.getDocument(uri) : null;
    const res = await this._provider.provideHover({ uri, document: doc, position }, token);
    if (!res) return null;
    const rawContents = Array.isArray(res.contents) ? res.contents : [res.contents];
    const contents = rawContents
      .filter((c) => c !== null && c !== undefined)
      .map((c) => (typeof c === 'string' ? { value: c } : c));
    if (contents.length === 0) return null;
    return {
      contents,
      range: res.range || null
    };
  }
}

class DefinitionAdapter {
  constructor(documents, provider) {
    this._documents = documents;
    this._provider = provider;
  }

  async provideDefinition(uri, position, token) {
    const doc = this._documents ? this._documents.getDocument(uri) : null;
    const res = await this._provider.provideDefinition({ uri, document: doc, position }, token);
    if (!res) return [];
    const list = Array.isArray(res) ? res : [res];
    return list.filter(Boolean).map((item) => {
      if (item.targetUri) {
        return {
          originSelectionRange: item.originSelectionRange || null,
          targetUri: String(item.targetUri),
          targetRange: item.targetRange || item.range || null,
          targetSelectionRange: item.targetSelectionRange || item.targetRange || item.range || null
        };
      }
      return {
        targetUri: String(item.uri || uri),
        targetRange: item.range || null,
        targetSelectionRange: item.range || null
      };
    });
  }
}

class DocumentFormattingAdapter {
  constructor(documents, provider) {
    this._documents = documents;
    this._provider = provider;
  }

  async provideDocumentFormattingEdits(uri, options, token) {
    const doc = this._documents ? this._documents.getDocument(uri) : null;
    const edits = await this._provider.provideDocumentFormattingEdits(
      { uri, document: doc },
      options || { tabSize: 4, insertSpaces: true },
      token
    );
    if (!Array.isArray(edits)) return [];
    return lspTextEditsToMythicTextEdits(edits);
  }
}

function normalizeLanguageIds(languageIds) {
  return Array.isArray(languageIds) ? languageIds : [String(languageIds || '*')];
}
class ExtHostLanguageFeatures {
  constructor(rpc, diagnostics, documents = null) {
    this._rpc = rpc;
    this._diagnostics = diagnostics;
    this._documents = documents;
    this._adapters = new Map(); // handle -> { extensionId, adapter }
    this._activeRequests = new Map(); // rpcRequestId -> { extensionId, cancel }
    this._nextHandle = 1;
  }

  _addNewAdapter(adapter, extensionId) {
    const handle = this._nextHandle++;
    this._adapters.set(handle, { extensionId, adapter });
    return handle;
  }

  _createDisposable(handle, mainThread) {
    const adapters = this._adapters;
    return {
      dispose() {
        if (adapters.delete(handle)) {
          mainThread.unregister({ handle }).catch(() => {});
        }
      }
    };
  }

  async _withAdapter(msg, AdapterCtor, callback, fallbackValue) {
    const handle = msg.params?.handle;
    const entry = this._adapters.get(handle);
    if (!entry || !(entry.adapter instanceof AdapterCtor)) {
      this._rpc.sendResponse(msg.id, null, `Unknown provider adapter handle=${handle}`);
      return;
    }
    const cts = new CancellationTokenSource();
    if (msg.id) {
      this._activeRequests.set(msg.id, {
        extensionId: msg.extensionId,
        cancel: () => cts.cancel()
      });
    }
    try {
      if (cts.token.isCancellationRequested) {
        this._rpc.sendResponse(msg.id, fallbackValue);
        return;
      }
      const result = await callback(entry.adapter, cts.token);
      this._rpc.sendResponse(msg.id, result ?? fallbackValue);
    } catch (err) {
      this._rpc.sendResponse(msg.id, null, err?.message || String(err));
    } finally {
      if (msg.id) this._activeRequests.delete(msg.id);
    }
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.LanguageFeatures, extensionId, token);
    const rpc = this._rpc;
    const diagnostics = this._diagnostics;

    return Object.freeze({
      createDiagnosticCollection: (name = 'default') =>
        diagnostics.createDiagnosticCollection(extensionId, token, name),

      registerCompletionProvider: (languageIds, provider, options = {}) => {
        if (!provider || typeof provider.provideCompletionItems !== 'function') {
          throw new TypeError('Completion provider must implement provideCompletionItems');
        }
        const handle = this._addNewAdapter(new CompletionAdapter(this._documents, provider), extensionId);
        const normalizedLangs = normalizeLanguageIds(languageIds);
        const triggerCharacters = Array.isArray(options.triggerCharacters)
          ? options.triggerCharacters
          : Array.isArray(provider.triggerCharacters)
            ? provider.triggerCharacters
            : [];
        const supportsResolve = typeof provider.resolveCompletionItem === 'function';

        mainThread
          .registerCompletionsProvider({
            handle,
            languageIds: normalizedLangs,
            triggerCharacters,
            supportsResolve
          })
          .catch((err) => rpc.workerLog('error', `registerCompletionProvider failed: ${err?.message || err}`));

        return this._createDisposable(handle, mainThread);
      },

      registerHoverProvider: (languageIds, provider) => {
        if (!provider || typeof provider.provideHover !== 'function') {
          throw new TypeError('Hover provider must implement provideHover');
        }
        const handle = this._addNewAdapter(new HoverAdapter(this._documents, provider), extensionId);
        mainThread
          .registerHoverProvider({
            handle,
            languageIds: normalizeLanguageIds(languageIds)
          })
          .catch((err) => rpc.workerLog('error', `registerHoverProvider failed: ${err?.message || err}`));

        return this._createDisposable(handle, mainThread);
      },

      registerDefinitionProvider: (languageIds, provider) => {
        if (!provider || typeof provider.provideDefinition !== 'function') {
          throw new TypeError('Definition provider must implement provideDefinition');
        }
        const handle = this._addNewAdapter(new DefinitionAdapter(this._documents, provider), extensionId);
        mainThread
          .registerDefinitionProvider({
            handle,
            languageIds: normalizeLanguageIds(languageIds)
          })
          .catch((err) => rpc.workerLog('error', `registerDefinitionProvider failed: ${err?.message || err}`));

        return this._createDisposable(handle, mainThread);
      },

      registerDocumentFormattingEditProvider: (languageIds, provider) => {
        if (!provider || typeof provider.provideDocumentFormattingEdits !== 'function') {
          throw new TypeError('DocumentFormattingEditProvider must implement provideDocumentFormattingEdits');
        }
        const handle = this._addNewAdapter(new DocumentFormattingAdapter(this._documents, provider), extensionId);
        mainThread
          .registerDocumentFormattingProvider({
            handle,
            languageIds: normalizeLanguageIds(languageIds)
          })
          .catch((err) => rpc.workerLog('error', `registerDocumentFormattingEditProvider failed: ${err?.message || err}`));

        return this._createDisposable(handle, mainThread);
      }
    });
  }

  async cancelRequest(msg) {
    const targetReqId = msg.params?.requestId;
    const activeReq = targetReqId ? this._activeRequests.get(targetReqId) : null;
    if (activeReq) {
      this._activeRequests.delete(targetReqId);
      activeReq.cancel();
    }
  }

  async provideCompletionItems(msg) {
    const { uri, position, context } = msg.params || {};
    await this._withAdapter(
      msg,
      CompletionAdapter,
      (adapter, token) => adapter.provideCompletionItems(uri, position, context, token),
      null
    );
  }

  async resolveCompletionItem(msg) {
    const { item } = msg.params || {};
    await this._withAdapter(
      msg,
      CompletionAdapter,
      (adapter, token) => adapter.resolveCompletionItem(item, token),
      item ?? null
    );
  }

  async provideHover(msg) {
    const { uri, position } = msg.params || {};
    await this._withAdapter(
      msg,
      HoverAdapter,
      (adapter, token) => adapter.provideHover(uri, position, token),
      null
    );
  }

  async provideDefinition(msg) {
    const { uri, position } = msg.params || {};
    await this._withAdapter(
      msg,
      DefinitionAdapter,
      (adapter, token) => adapter.provideDefinition(uri, position, token),
      []
    );
  }

  async provideDocumentFormattingEdits(msg) {
    const { uri, options } = msg.params || {};
    await this._withAdapter(
      msg,
      DocumentFormattingAdapter,
      (adapter, token) => adapter.provideDocumentFormattingEdits(uri, options, token),
      []
    );
  }

  disposeForExtension(extensionId) {
    for (const [handle, reg] of this._adapters.entries()) {
      if (reg.extensionId === extensionId) this._adapters.delete(handle);
    }
    for (const [reqId, activeReq] of this._activeRequests.entries()) {
      if (activeReq.extensionId === extensionId) {
        this._activeRequests.delete(reqId);
        activeReq.cancel();
      }
    }
  }
}

// --- extHostLsp.js ---
const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder('utf-8');

function fromLspSeverity(lspSeverity) {
  switch (Number(lspSeverity)) {
    case 1: return DiagnosticSeverity.Error;
    case 2: return DiagnosticSeverity.Warning;
    case 3: return DiagnosticSeverity.Info;
    case 4: return DiagnosticSeverity.Hint;
    default: return DiagnosticSeverity.Error;
  }
}

// ---------------------------------------------------------------------------
// Path <-> file URI conversion (Android contract)
//
// Crest/Mythic document paths are absolute POSIX paths. LSP file URIs are
// derived lexically from those paths: segment-wise percent-encoding, empty
// authority (or `localhost`), no query/fragment. The Android app-private
// prefix is canonicalized from `/data/user/0/...` to `/data/data/...` in both
// directions; RootfsManager bind-mounts the app files directory at both
// prefixes (and at `/files`), so either spelling resolves to the same files
// inside the Rootfs. Non-localhost authorities (UNC shares) have no Crest
// mapping and are rejected instead of being silently mangled into paths.
// ---------------------------------------------------------------------------
function normalizeAndroidPath(filePath) {
  if (typeof filePath !== 'string') {
    throw new TypeError('Android path must be a string');
  }
  if (filePath === '/data/user/0') return '/data/data';
  if (filePath.startsWith('/data/user/0/')) {
    return `/data/data/${filePath.slice('/data/user/0/'.length)}`;
  }
  return filePath;
}

function encodeUriPathSegment(segment) {
  try {
    return encodeURIComponent(segment);
  } catch {
    throw new TypeError(`Path segment cannot be encoded as a file URI: ${segment}`);
  }
}

function decodeUriPathSegment(segment) {
  let decoded;
  try {
    decoded = decodeURIComponent(segment);
  } catch {
    throw new TypeError(`Invalid percent-encoding in file URI segment: ${segment}`);
  }
  if (decoded.includes('/') || decoded.includes('\0')) {
    throw new TypeError(`Encoded slash or NUL is not allowed in a file URI segment: ${segment}`);
  }
  return decoded;
}
function pathToFileUri(filePath) {
  if (typeof filePath !== 'string' || filePath.length === 0) {
    throw new TypeError('pathToFileUri requires a non-empty absolute path string');
  }
  const normalized = normalizeAndroidPath(filePath);
  if (!normalized.startsWith('/')) {
    throw new TypeError(`pathToFileUri requires an absolute POSIX path, got: ${filePath}`);
  }
  if (normalized.startsWith('//') && !normalized.startsWith('///')) {
    throw new TypeError(`UNC/authority paths are not supported by Crest file URIs: ${filePath}`);
  }
  return `file://${normalized.split('/').map(encodeUriPathSegment).join('/')}`;
}
function fileUriToPath(uri) {
  if (typeof uri !== 'string' || uri.length === 0) {
    throw new TypeError('fileUriToPath requires a non-empty file URI string');
  }
  const schemeMatch = /^([A-Za-z][A-Za-z0-9+.-]*):/.exec(uri);
  if (!schemeMatch || schemeMatch[1].toLowerCase() !== 'file') {
    const scheme = schemeMatch ? schemeMatch[1] : '';
    throw new TypeError(`Expected a file URI, got scheme '${scheme || '(none)'}'`);
  }
  const rest = uri.slice(schemeMatch[0].length);
  if (rest.includes('?') || rest.includes('#')) {
    throw new TypeError(`File URI must not contain a query or fragment: ${uri}`);
  }

  let pathPart;
  if (rest.startsWith('//')) {
    const afterAuthorityMarker = rest.slice(2);
    const slashIndex = afterAuthorityMarker.indexOf('/');
    const authority = slashIndex === -1 ? afterAuthorityMarker : afterAuthorityMarker.slice(0, slashIndex);
    if (authority !== '' && authority.toLowerCase() !== 'localhost') {
      throw new TypeError(`Unsupported file URI authority '${authority}' (Crest supports only empty/localhost)`);
    }
    pathPart = slashIndex === -1 ? '' : afterAuthorityMarker.slice(slashIndex);
  } else if (rest.startsWith('/')) {
    pathPart = rest;
  } else {
    throw new TypeError(`File URI must contain an absolute path: ${uri}`);
  }

  if (!pathPart.startsWith('/')) {
    throw new TypeError(`File URI must contain an absolute path: ${uri}`);
  }
  const decoded = pathPart.split('/').map(decodeUriPathSegment).join('/');
  return normalizeAndroidPath(decoded);
}

// ---------------------------------------------------------------------------
// Position / Range conversion (UTF-16)
// LSP positions are 0-based {line, character}; Crest/Mythic positions are
// 1-based {lineNumber, column} and ranges are flat
// {startLineNumber, startColumn, endLineNumber, endColumn}. Mythic columns
// count UTF-16 code units (see Mythic-Editor Position), which matches the
// LSP default `utf-16` position encoding, so conversion is exactly +/-1
// with no grapheme/code-point translation. Non-UTF-16 negotiated encodings
// would need line-text-aware conversion and are out of scope here.
// Invalid input is tolerated like the existing diagnostic converter:
// non-finite values fall back to the start of the document and fractional
// values are floored, negatives clamp to the first line/column.
// ---------------------------------------------------------------------------

function clampedInteger(value, fallback, minimum) {
  const number = Number(value);
  const integer = Number.isFinite(number) ? Math.floor(number) : fallback;
  return Math.max(minimum, integer);
}
function lspPositionToCrestPosition(position) {
  return {
    lineNumber: clampedInteger(position?.line, 0, 0) + 1,
    column: clampedInteger(position?.character, 0, 0) + 1
  };
}
function crestPositionToLspPosition(position) {
  return {
    line: clampedInteger(position?.lineNumber, 1, 1) - 1,
    character: clampedInteger(position?.column, 1, 1) - 1
  };
}
const convertLspPosition = lspPositionToCrestPosition;
const convertCrestPosition = crestPositionToLspPosition;

function compareCrestPositions(a, b) {
  return (a.lineNumber - b.lineNumber) || (a.column - b.column);
}
function lspRangeToCrestRange(range) {
  const start = lspPositionToCrestPosition(range?.start);
  const end = lspPositionToCrestPosition(range?.end);
  const [first, second] = compareCrestPositions(start, end) <= 0 ? [start, end] : [end, start];
  return {
    startLineNumber: first.lineNumber,
    startColumn: first.column,
    endLineNumber: second.lineNumber,
    endColumn: second.column
  };
}
function crestRangeToLspRange(range) {
  const start = crestPositionToLspPosition({
    lineNumber: range?.startLineNumber,
    column: range?.startColumn
  });
  const end = crestPositionToLspPosition({
    lineNumber: range?.endLineNumber,
    column: range?.endColumn
  });
  const reversed = end.line < start.line || (end.line === start.line && end.character < start.character);
  return reversed ? { start: end, end: start } : { start, end };
}
const convertLspRange = lspRangeToCrestRange;
const convertCrestRange = crestRangeToLspRange;

// ---------------------------------------------------------------------------
// TextEdit conversion (LSP -> Mythic)
// LSP edits are {range: {start:{line,character}, end:{...}}, newText};
// Mythic edits are {range: {startLineNumber,...}, text}. Mirrors upstream
// protocolConverter.asTextEdit / asTextEditsSync, with stricter validation:
// malformed edits throw instead of silently producing empty replacement
// text (which would delete the target range). The current Crest formatting
// provider contract uses flat Crest ranges with `newText`, so flat ranges
// are accepted too and normalized through the range converters above.
// Inputs are never mutated.
// ---------------------------------------------------------------------------

function isFiniteRangeComponent(value) {
  return typeof value === 'number' && Number.isFinite(value);
}
function lspTextEditToMythicTextEdit(edit) {
  if (!edit || typeof edit !== 'object' || Array.isArray(edit)) {
    throw new TypeError('TextEdit must be an object with range and newText');
  }
  if (typeof edit.newText !== 'string') {
    throw new TypeError('TextEdit newText must be a string');
  }
  const range = edit.range;
  if (!range || typeof range !== 'object' || Array.isArray(range)) {
    throw new TypeError('TextEdit range must be an object');
  }
  let crestRange;
  if ('startLineNumber' in range || 'startColumn' in range || 'endLineNumber' in range || 'endColumn' in range) {
    if (
      !isFiniteRangeComponent(range.startLineNumber) || !isFiniteRangeComponent(range.startColumn)
      || !isFiniteRangeComponent(range.endLineNumber) || !isFiniteRangeComponent(range.endColumn)
    ) {
      throw new TypeError('TextEdit range must have finite startLineNumber/startColumn/endLineNumber/endColumn');
    }
    crestRange = lspRangeToCrestRange(crestRangeToLspRange(range));
  } else {
    if (
      !isFiniteRangeComponent(range.start?.line) || !isFiniteRangeComponent(range.start?.character)
      || !isFiniteRangeComponent(range.end?.line) || !isFiniteRangeComponent(range.end?.character)
    ) {
      throw new TypeError('TextEdit range must have finite start/end line and character');
    }
    crestRange = lspRangeToCrestRange(range);
  }
  return { range: crestRange, text: edit.newText };
}
function lspTextEditsToMythicTextEdits(edits) {
  if (!Array.isArray(edits)) {
    throw new TypeError('TextEdits must be an array');
  }
  return edits.map((edit) => lspTextEditToMythicTextEdit(edit));
}
const convertLspTextEdit = lspTextEditToMythicTextEdit;
const convertLspTextEdits = lspTextEditsToMythicTextEdits;

// ---------------------------------------------------------------------------
// Completion enum mapping
// LSP enum values are 1-based. Mythic CompletionItemKind is 0-based and has
// no EnumMember slot, so LSP EnumMember (19) maps to Mythic Enum (12) and
// unknown values fall back to Property on both sides, mirroring VS Code's
// typed-converter fallbacks in extHostTypeConverters.ts.
// ---------------------------------------------------------------------------

const MYTHIC_COMPLETION_PROPERTY = 9;
const LSP_COMPLETION_PROPERTY = 10;

const LSP_TO_MYTHIC_COMPLETION_ITEM_KIND = [
  MYTHIC_COMPLETION_PROPERTY, // 0: unused (LSP kinds start at 1)
  0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18,
  12, // 20 EnumMember -> Mythic Enum (Mythic has no EnumMember value)
  20, 21, 22, 23, 24
];

const MYTHIC_TO_LSP_COMPLETION_ITEM_KIND = [
  1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19,
  LSP_COMPLETION_PROPERTY, // 19: gap in Mythic's enum (would be EnumMember) -> Property fallback
  21, 22, 23, 24, 25
];

function integerKindOrNull(kind) {
  const number = Number(kind);
  return Number.isInteger(number) ? number : null;
}
function lspCompletionItemKindToMythic(kind) {
  const value = integerKindOrNull(kind);
  if (value === null || value < 1 || value >= LSP_TO_MYTHIC_COMPLETION_ITEM_KIND.length) {
    return MYTHIC_COMPLETION_PROPERTY;
  }
  return LSP_TO_MYTHIC_COMPLETION_ITEM_KIND[value];
}
function mythicCompletionItemKindToLsp(kind) {
  const value = integerKindOrNull(kind);
  if (value === null || value < 0 || value >= MYTHIC_TO_LSP_COMPLETION_ITEM_KIND.length) {
    return LSP_COMPLETION_PROPERTY;
  }
  return MYTHIC_TO_LSP_COMPLETION_ITEM_KIND[value];
}
const convertLspCompletionItemKind = lspCompletionItemKindToMythic;
const convertMythicCompletionItemKind = mythicCompletionItemKindToLsp;
function lspCompletionTriggerKindToMythic(kind) {
  switch (integerKindOrNull(kind)) {
    case 2: return 1; // TriggerCharacter
    case 3: return 2; // TriggerForIncompleteCompletions
    case 1: return 0; // Invoked
    default: return 0;
  }
}
function mythicCompletionTriggerKindToLsp(kind) {
  switch (integerKindOrNull(kind)) {
    case 1: return 2;
    case 2: return 3;
    case 0: return 1;
    default: return 1;
  }
}
const convertLspCompletionTriggerKind = lspCompletionTriggerKindToMythic;
const convertMythicCompletionTriggerKind = mythicCompletionTriggerKindToLsp;

// ---------------------------------------------------------------------------
// CompletionItem / CompletionList conversion (LSP -> Mythic)
// Mirrors upstream protocolConverter.asCompletionItem / asCompletionResult
// field logic, targeting Mythic's plain-object contract
// (ICompletionItem: label, kind, tags, detail, documentation, sortText,
// filterText, preselect, insertText, insertTextRules, range {insert,replace},
// commitCharacters, additionalTextEdits {range,text}). InsertTextFormat
// Snippet maps to Mythic's InsertTextRule.InsertAsSnippet (4), which
// SuggestController honors via its SnippetSession. `data` is preserved by
// reference without mutation so completionItem/resolve round-trips work.
// `command` and `insertTextMode` are intentionally not carried: Crest has no
// post-accept command execution or adjustIndentation support yet.
// ---------------------------------------------------------------------------

const MYTHIC_INSERT_AS_SNIPPET = 4;

function escapeMarkdownText(value) {
  return value.replace(/([\\`*_{}\[\]()#+\-.!|<>])/g, '\\$1');
}

function convertCompletionDocumentation(documentation) {
  if (typeof documentation === 'string') return documentation;
  if (documentation && typeof documentation === 'object' && typeof documentation.value === 'string') {
    if (documentation.kind === 'markdown') return { value: documentation.value };
    if (documentation.kind === 'plaintext') return { value: escapeMarkdownText(documentation.value) };
    return `Unsupported Markup content received. Kind is: ${String(documentation.kind)}`;
  }
  return undefined;
}

function convertCompletionRange(range) {
  if (!range || typeof range !== 'object' || Array.isArray(range)) {
    throw new TypeError('Completion range must be an object');
  }
  if ('startLineNumber' in range || 'startColumn' in range || 'endLineNumber' in range || 'endColumn' in range) {
    if (
      !isFiniteRangeComponent(range.startLineNumber) || !isFiniteRangeComponent(range.startColumn)
      || !isFiniteRangeComponent(range.endLineNumber) || !isFiniteRangeComponent(range.endColumn)
    ) {
      throw new TypeError('Completion range must have finite startLineNumber/startColumn/endLineNumber/endColumn');
    }
    return lspRangeToCrestRange(crestRangeToLspRange(range));
  }
  if (
    !isFiniteRangeComponent(range.start?.line) || !isFiniteRangeComponent(range.start?.character)
    || !isFiniteRangeComponent(range.end?.line) || !isFiniteRangeComponent(range.end?.character)
  ) {
    throw new TypeError('Completion range must have finite start/end line and character');
  }
  return lspRangeToCrestRange(range);
}

function validateCommitCharacters(value, label) {
  if (!Array.isArray(value) || value.some((c) => typeof c !== 'string')) {
    throw new TypeError(`${label} must be an array of strings`);
  }
  return value;
}

function applyCompletionCommitCharacters(itemCommitCharacters, defaultCommitCharacters, applyKind) {
  if (applyKind === 2) {
    if (itemCommitCharacters === undefined && defaultCommitCharacters === undefined) return undefined;
    const merged = new Set();
    if (defaultCommitCharacters !== undefined) {
      for (const c of validateCommitCharacters(defaultCommitCharacters, 'CompletionList itemDefaults.commitCharacters')) merged.add(c);
    }
    if (itemCommitCharacters !== undefined) {
      for (const c of validateCommitCharacters(itemCommitCharacters, 'CompletionItem commitCharacters')) merged.add(c);
    }
    return [...merged];
  }
  if (itemCommitCharacters !== undefined) {
    return validateCommitCharacters(itemCommitCharacters, 'CompletionItem commitCharacters');
  }
  return defaultCommitCharacters;
}

function applyCompletionData(itemData, defaultData, applyKind) {
  if (applyKind === 2) {
    const bothObjects = itemData && typeof itemData === 'object' && !Array.isArray(itemData)
      && defaultData && typeof defaultData === 'object' && !Array.isArray(defaultData);
    if (bothObjects) {
      const merged = { ...defaultData };
      for (const [key, value] of Object.entries(itemData)) {
        if (value !== undefined && value !== null) merged[key] = value;
      }
      return merged;
    }
    return itemData ?? defaultData;
  }
  return itemData ?? defaultData;
}
function getCompletionItemDefaults(list) {
  const itemDefaults = list?.itemDefaults;
  const applyKindRaw = list?.applyKind;
  const applyKinds = applyKindRaw && typeof applyKindRaw === 'object' && !Array.isArray(applyKindRaw) ? applyKindRaw : {};
  const result = {
    defaultRange: undefined,
    commitCharacters: undefined,
    insertTextFormat: undefined,
    data: undefined,
    applyKinds: {
      commitCharacters: applyKinds.commitCharacters,
      data: applyKinds.data
    }
  };
  if (itemDefaults === undefined || itemDefaults === null) {
    return result;
  }
  if (typeof itemDefaults !== 'object' || Array.isArray(itemDefaults)) {
    throw new TypeError('CompletionList itemDefaults must be an object');
  }
  if (itemDefaults.commitCharacters !== undefined) {
    validateCommitCharacters(itemDefaults.commitCharacters, 'CompletionList itemDefaults.commitCharacters');
    result.commitCharacters = itemDefaults.commitCharacters;
  }
  if (itemDefaults.editRange !== undefined) {
    const editRange = itemDefaults.editRange;
    if (editRange && typeof editRange === 'object' && 'insert' in editRange && 'replace' in editRange) {
      result.defaultRange = {
        insert: convertCompletionRange(editRange.insert),
        replace: convertCompletionRange(editRange.replace)
      };
    } else {
      result.defaultRange = convertCompletionRange(editRange);
    }
  }
  result.insertTextFormat = itemDefaults.insertTextFormat;
  result.data = itemDefaults.data;
  return result;
}
function lspCompletionItemToMythic(item, defaults) {
  if (!item || typeof item !== 'object' || Array.isArray(item)) {
    throw new TypeError('CompletionItem must be an object');
  }
  if (typeof item.label !== 'string') {
    throw new TypeError('CompletionItem label must be a string');
  }

  const result = {};

  const labelDetails = item.labelDetails;
  if (labelDetails && typeof labelDetails === 'object') {
    const label = { label: item.label };
    if (typeof labelDetails.detail === 'string') label.detail = labelDetails.detail;
    if (typeof labelDetails.description === 'string') label.description = labelDetails.description;
    result.label = label;
  } else {
    result.label = item.label;
  }

  if (item.kind !== undefined) {
    result.kind = lspCompletionItemKindToMythic(item.kind);
  }
  if (typeof item.detail === 'string') {
    result.detail = item.detail;
  }
  const documentation = convertCompletionDocumentation(item.documentation);
  if (documentation !== undefined) {
    result.documentation = documentation;
  }
  if (typeof item.sortText === 'string') {
    result.sortText = item.sortText;
  }
  if (typeof item.filterText === 'string') {
    result.filterText = item.filterText;
  }
  if (typeof item.preselect === 'boolean') {
    result.preselect = item.preselect;
  }

  const effectiveInsertTextFormat = item.insertTextFormat !== undefined
    ? item.insertTextFormat
    : defaults?.insertTextFormat;
  const isSnippet = effectiveInsertTextFormat === 2;
  let insertText;
  let range;
  if (item.textEdit !== undefined && item.textEdit !== null) {
    const textEdit = item.textEdit;
    if (textEdit && typeof textEdit === 'object' && 'insert' in textEdit && 'replace' in textEdit) {
      if (typeof textEdit.newText !== 'string') {
        throw new TypeError('TextEdit newText must be a string');
      }
      range = {
        insert: convertCompletionRange(textEdit.insert),
        replace: convertCompletionRange(textEdit.replace)
      };
      insertText = textEdit.newText;
    } else {
      const converted = lspTextEditToMythicTextEdit(textEdit);
      range = converted.range;
      insertText = converted.text;
    }
  } else if (defaults?.defaultRange) {
    if (item.textEditText !== undefined && typeof item.textEditText !== 'string') {
      throw new TypeError('CompletionItem textEditText must be a string');
    }
    insertText = item.textEditText !== undefined ? item.textEditText : item.label;
    range = defaults.defaultRange;
  } else if (item.insertText !== undefined) {
    if (typeof item.insertText !== 'string') {
      throw new TypeError('CompletionItem insertText must be a string');
    }
    insertText = item.insertText;
  } else if (item.textEditText !== undefined) {
    if (typeof item.textEditText !== 'string') {
      throw new TypeError('CompletionItem textEditText must be a string');
    }
    insertText = item.textEditText;
  }
  if (insertText !== undefined) {
    result.insertText = insertText;
    if (range) result.range = range;
    if (isSnippet) result.insertTextRules = MYTHIC_INSERT_AS_SNIPPET;
  }

  if (item.additionalTextEdits !== undefined) {
    result.additionalTextEdits = lspTextEditsToMythicTextEdits(item.additionalTextEdits);
  }

  const effectiveCommitCharacters = applyCompletionCommitCharacters(
    item.commitCharacters,
    defaults?.commitCharacters,
    defaults?.applyKinds?.commitCharacters
  );
  if (effectiveCommitCharacters !== undefined) {
    result.commitCharacters = effectiveCommitCharacters.slice();
  }

  const tags = new Set();
  if (Array.isArray(item.tags)) {
    for (const tag of item.tags) {
      if (integerKindOrNull(tag) === 1) tags.add(1);
    }
  }
  if (item.deprecated === true) {
    tags.add(1);
  }
  if (tags.size > 0) {
    result.tags = [...tags];
  }

  const effectiveData = defaults
    ? applyCompletionData(item.data, defaults.data, defaults.applyKinds?.data)
    : item.data;
  if (effectiveData !== undefined) {
    result.data = effectiveData;
  }

  return result;
}
function lspCompletionResultToMythic(result) {
  if (result === null || result === undefined) {
    return undefined;
  }
  if (Array.isArray(result)) {
    return result.map((item) => lspCompletionItemToMythic(item));
  }
  if (typeof result !== 'object') {
    throw new TypeError('Completion result must be an array, a CompletionList, null or undefined');
  }
  if (!Array.isArray(result.items)) {
    throw new TypeError('CompletionList items must be an array');
  }
  const defaults = getCompletionItemDefaults(result);
  return {
    suggestions: result.items.map((item) => lspCompletionItemToMythic(item, defaults)),
    incomplete: result.isIncomplete === true
  };
}
const convertLspCompletionItem = lspCompletionItemToMythic;
const convertLspCompletionResult = lspCompletionResultToMythic;

function convertDiagnosticCode(code) {
  if (typeof code === 'string' || typeof code === 'number') return String(code);
  if (code && typeof code === 'object' && (typeof code.value === 'string' || typeof code.value === 'number')) {
    return String(code.value);
  }
  return '';
}

function convertDiagnosticTags(tags) {
  if (!Array.isArray(tags)) return undefined;
  const result = [];
  for (const tag of tags) {
    const value = integerKindOrNull(tag);
    if ((value === 1 || value === 2) && !result.includes(value)) result.push(value);
  }
  return result.length > 0 ? result : undefined;
}

function convertDiagnosticCodeDescription(codeDescription) {
  const href = codeDescription?.href;
  return typeof href === 'string' && href.length > 0 ? { href } : undefined;
}

function convertDiagnosticRelatedInformation(relatedInformation) {
  if (!Array.isArray(relatedInformation)) return undefined;
  const result = [];
  for (const item of relatedInformation) {
    const uri = item?.location?.uri;
    if (typeof uri !== 'string' || !item?.location?.range) continue;
    let crestUri;
    try {
      crestUri = fileUriToPath(uri);
    } catch {
      crestUri = uri;
    }
    result.push({
      uri: crestUri,
      range: lspRangeToCrestRange(item.location.range),
      message: String(item?.message || '')
    });
  }
  return result.length > 0 ? result : undefined;
}
function convertLspDiagnostics(lspDiagnostics) {
  if (!Array.isArray(lspDiagnostics)) return [];
  return lspDiagnostics.map((d) => {
    const marker = {
      severity: fromLspSeverity(d?.severity),
      message: String(d?.message || ''),
      ...lspRangeToCrestRange(d?.range),
      source: d?.source ? String(d.source) : '',
      code: convertDiagnosticCode(d?.code)
    };
    const tags = convertDiagnosticTags(d?.tags);
    if (tags) marker.tags = tags;
    const codeDescription = convertDiagnosticCodeDescription(d?.codeDescription);
    if (codeDescription) marker.codeDescription = codeDescription;
    const relatedInformation = convertDiagnosticRelatedInformation(d?.relatedInformation);
    if (relatedInformation) marker.relatedInformation = relatedInformation;
    return marker;
  });
}
function encodeLspMessage(payload) {
  const json = typeof payload === 'string' ? payload : JSON.stringify(payload);
  const bodyBytes = utf8Encoder.encode(json);
  return `Content-Length: ${bodyBytes.byteLength}\r\n\r\n${json}`;
}
function createLspStreamParser(onMessage, onError) {
  let buffer = new Uint8Array(0);
  const headerDelimiter = new Uint8Array([13, 10, 13, 10]); // \r\n\r\n

  function findHeaderEnd(bytes) {
    for (let i = 0; i <= bytes.length - 4; i++) {
      if (
        bytes[i] === headerDelimiter[0] &&
        bytes[i + 1] === headerDelimiter[1] &&
        bytes[i + 2] === headerDelimiter[2] &&
        bytes[i + 3] === headerDelimiter[3]
      ) {
        return i;
      }
    }
    return -1;
  }

  return {
    push(chunkStr) {
      const chunk = utf8Encoder.encode(String(chunkStr));
      const combined = new Uint8Array(buffer.length + chunk.length);
      combined.set(buffer, 0);
      combined.set(chunk, buffer.length);
      buffer = combined;

      while (true) {
        const headerEnd = findHeaderEnd(buffer);
        if (headerEnd === -1) break;

        const headerText = utf8Decoder.decode(buffer.subarray(0, headerEnd));
        const match = /Content-Length:\s*(\d+)/i.exec(headerText);
        if (!match) {
          buffer = buffer.subarray(headerEnd + 4);
          if (onError) onError(new Error(`Missing Content-Length header: ${headerText}`));
          continue;
        }
        const contentLength = Number(match[1]);
        const bodyStart = headerEnd + 4;
        if (buffer.length < bodyStart + contentLength) {
          break;
        }
        const bodyBytes = buffer.subarray(bodyStart, bodyStart + contentLength);
        buffer = buffer.subarray(bodyStart + contentLength);
        try {
          const msg = JSON.parse(utf8Decoder.decode(bodyBytes));
          onMessage(msg);
        } catch (err) {
          if (onError) onError(err);
        }
      }
    },
    reset() {
      buffer = new Uint8Array(0);
    }
  };
}

// ---------------------------------------------------------------------------
// Managed initialization helpers
//
// Capabilities advertised here are deliberately limited to what Crest's
// current stack actually handles end-to-end: UTF-16 positions, full-text
// document sync notifications sent by extensions (didSave advertised, no
// willSave), Mythic completion items, and publishDiagnostics with tags /
// related information / codeDescription (preserved by the Commit 2
// converters). Features without a working Crest pipeline (configuration,
// applyEdit, progress, dynamic registration, watched files, executeCommand)
// are not claimed. Extensions may add sections via the `capabilities`
// override in initialize options, but position encodings are always forced
// to UTF-16 only because that is the only encoding Crest/Mythic supports.
// ---------------------------------------------------------------------------
function buildLspClientCapabilities(overrides) {
  const capabilities = {
    general: {
      positionEncodings: ['utf-16']
    },
    workspace: {
      workspaceFolders: true
    },
    textDocument: {
      synchronization: {
        dynamicRegistration: false,
        willSave: false,
        willSaveWaitUntil: false,
        didSave: true
      },
      completion: {
        dynamicRegistration: false,
        contextSupport: true,
        completionItem: {
          snippetSupport: true,
          commitCharactersSupport: true,
          documentationFormat: ['plaintext', 'markdown'],
          deprecatedSupport: true,
          preselectSupport: true,
          tagSupport: { valueSet: [1] },
          resolveSupport: { properties: ['documentation', 'detail', 'additionalTextEdits'] }
        },
        completionList: {
          itemDefaults: ['commitCharacters', 'editRange', 'insertTextFormat', 'data'],
          applyKindSupport: true
        }
      },
      publishDiagnostics: {
        relatedInformation: true,
        tagSupport: { valueSet: [1, 2] },
        versionSupport: false,
        codeDescriptionSupport: true
      }
    }
  };

  if (overrides && typeof overrides === 'object' && !Array.isArray(overrides)) {
    for (const key of Object.keys(overrides)) {
      const overrideValue = overrides[key];
      const defaultValue = capabilities[key];
      const bothObjects = overrideValue && typeof overrideValue === 'object' && !Array.isArray(overrideValue)
        && defaultValue && typeof defaultValue === 'object' && !Array.isArray(defaultValue);
      capabilities[key] = bothObjects ? { ...defaultValue, ...overrideValue } : overrideValue;
    }
  }

  const general = capabilities.general && typeof capabilities.general === 'object' && !Array.isArray(capabilities.general)
    ? capabilities.general
    : {};
  capabilities.general = { ...general, positionEncodings: ['utf-16'] };
  return capabilities;
}

function workspaceFolderNameFromUri(uri) {
  try {
    const path = fileUriToPath(uri);
    if (path === '/') return '/';
    const lastSlash = path.lastIndexOf('/');
    return lastSlash >= 0 && lastSlash < path.length - 1 ? path.slice(lastSlash + 1) : 'workspace';
  } catch {
    return 'workspace';
  }
}

function toFileUri(value) {
  if (typeof value !== 'string' || value.length === 0) {
    throw new TypeError('Workspace folder/root URI must be a non-empty string');
  }
  return /^file:/i.test(value) ? value : pathToFileUri(value);
}

function normalizeWorkspaceFoldersInput(input) {
  if (input === null) return null;
  if (!Array.isArray(input)) {
    throw new TypeError('workspaceFolders must be an array or null');
  }
  return input.map((folder) => {
    if (typeof folder === 'string') {
      const uri = toFileUri(folder);
      return { uri, name: workspaceFolderNameFromUri(uri) };
    }
    if (folder && typeof folder === 'object' && typeof folder.uri === 'string') {
      const uri = toFileUri(folder.uri);
      return {
        uri,
        name: typeof folder.name === 'string' && folder.name.length > 0 ? folder.name : workspaceFolderNameFromUri(uri)
      };
    }
    throw new TypeError('workspaceFolders entries must be paths or {uri, name} objects');
  });
}
function buildLspInitializeParams(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};

  let rootUri = null;
  if (typeof opts.rootUri === 'string' && opts.rootUri.length > 0) {
    rootUri = toFileUri(opts.rootUri);
  } else if (typeof opts.rootPath === 'string' && opts.rootPath.length > 0) {
    rootUri = pathToFileUri(opts.rootPath);
  }

  let workspaceFolders;
  if (opts.workspaceFolders !== undefined) {
    workspaceFolders = normalizeWorkspaceFoldersInput(opts.workspaceFolders);
  } else if (rootUri) {
    workspaceFolders = [{ uri: rootUri, name: workspaceFolderNameFromUri(rootUri) }];
  } else {
    workspaceFolders = null;
  }

  const clientInfo = opts.clientInfo && typeof opts.clientInfo === 'object' && typeof opts.clientInfo.name === 'string' && opts.clientInfo.name.length > 0
    ? {
        name: opts.clientInfo.name,
        ...(typeof opts.clientInfo.version === 'string' ? { version: opts.clientInfo.version } : {})
      }
    : { name: 'Crest-IDE', version: '1.0.0' };

  const params = {
    processId: Number.isInteger(opts.processId) ? opts.processId : null,
    clientInfo,
    rootUri,
    workspaceFolders,
    capabilities: buildLspClientCapabilities(opts.capabilities)
  };
  if (opts.initializationOptions !== undefined) {
    params.initializationOptions = opts.initializationOptions;
  }
  return params;
}
function parseTextDocumentSyncCapability(capabilities) {
  const sync = capabilities?.textDocumentSync;
  if (sync === undefined || sync === null) {
    return { kind: 0, openClose: false, save: false };
  }
  if (typeof sync === 'number') {
    return { kind: sync, openClose: sync !== 0, save: false };
  }
  if (typeof sync === 'object') {
    return {
      kind: sync.change,
      openClose: sync.openClose === true,
      save: sync.save ?? false
    };
  }
  return { kind: sync, openClose: false, save: false };
}
function createLspClient(processApi, processId, log = null) {
  let nextLspId = 1;
  let disposed = false;
  const pending = new Map();
  const notificationHandlers = new Map();
  const requestHandlers = new Map();
  let initializationState = 'uninitialized';
  let serverCapabilities = null;
  let negotiatedPositionEncoding = null;
  let lastInitializeResult = null;
  let initializePromise = null;
  let initializedNotificationSent = false;
  let initializedNotificationPromise = null;
  // Managed document-sync tracking only: normalized key -> {uri, languageId, version}.
  // No document text is stored here; Mythic/editor remains the source of truth
  // and callers supply text/ranges explicitly.
  const openDocuments = new Map();

  function handleServerRequest(id, method, params) {
    let responded = false;
    const respond = (payload) => {
      if (responded) return;
      responded = true;
      if (disposed) return;
      try {
        const written = processApi.writeStdin(processId, encodeLspMessage(payload));
        if (written && typeof written.catch === 'function') {
          written.catch((err) => {
            if (log) log('warn', `Failed to send LSP response for '${method}': ${err?.message || err}`);
          });
        }
      } catch (err) {
        if (log) log('warn', `Failed to send LSP response for '${method}': ${err?.message || err}`);
      }
    };

    const handler = requestHandlers.get(method);
    if (typeof handler !== 'function') {
      respond({
        jsonrpc: '2.0',
        id,
        error: { code: -32601, message: `Method not found: ${String(method)}` }
      });
      return;
    }

    Promise.resolve()
      .then(() => handler(params))
      .then((result) => respond({ jsonrpc: '2.0', id, result: result ?? null }))
      .catch((err) => respond({
        jsonrpc: '2.0',
        id,
        error: {
          code: -32603,
          message: err?.message || (typeof err === 'string' ? err : 'Internal error')
        }
      }));
  }

  function sendRequestInternal(method, params, token) {
    if (disposed) return Promise.reject(new Error('LSP client disposed'));
    const id = nextLspId++;
    return new Promise((resolve, reject) => {
      if (token && token.isCancellationRequested) {
        reject(new Error('Cancelled'));
        return;
      }
      let cancelSub = null;
      pending.set(id, {
        resolve: (res) => {
          if (cancelSub) cancelSub.dispose();
          resolve(res);
        },
        reject: (err) => {
          if (cancelSub) cancelSub.dispose();
          reject(err);
        }
      });
      if (token && typeof token.onCancellationRequested === 'function') {
        cancelSub = token.onCancellationRequested(() => {
          if (pending.has(id)) {
            pending.delete(id);
            processApi
              .writeStdin(
                processId,
                encodeLspMessage({ jsonrpc: '2.0', method: '$/cancelRequest', params: { id } })
              )
              .catch(() => {});
            reject(new Error('Cancelled'));
          }
        });
      }
      const frame = encodeLspMessage({ jsonrpc: '2.0', id, method, params });
      processApi.writeStdin(processId, frame).catch((err) => {
        if (pending.delete(id)) {
          if (cancelSub) cancelSub.dispose();
          reject(err);
        }
      });
    });
  }

  function sendNotificationInternal(method, params) {
    if (disposed) return Promise.resolve();
    const frame = encodeLspMessage({ jsonrpc: '2.0', method, params });
    return processApi.writeStdin(processId, frame);
  }

  function performInitialize(params, token) {
    if (disposed) return Promise.reject(new Error('LSP client disposed'));
    if (initializePromise) return initializePromise;
    initializationState = 'initializing';
    const promise = sendRequestInternal('initialize', params, token)
      .then((result) => {
        const capabilities = result?.capabilities;
        if (!capabilities || typeof capabilities !== 'object') {
          throw new Error('Invalid initialize result: missing server capabilities');
        }
        const encoding = capabilities.positionEncoding;
        if (encoding !== undefined && encoding !== null && encoding !== 'utf-16') {
          throw new Error(`Unsupported LSP position encoding '${String(encoding)}'; Crest supports only 'utf-16'`);
        }
        serverCapabilities = capabilities;
        // Absent positionEncoding means the LSP default (utf-16), which is
        // also the only encoding we ever advertise.
        negotiatedPositionEncoding = 'utf-16';
        lastInitializeResult = result;
        if (!disposed) initializationState = 'initialized';
        return result;
      })
      .catch((err) => {
        initializePromise = null;
        initializationState = disposed ? 'disposed' : 'failed';
        throw err;
      });
    initializePromise = promise;
    return promise;
  }

  function ensureInitializedNotification() {
    if (initializedNotificationSent) return Promise.resolve();
    if (initializedNotificationPromise) return initializedNotificationPromise;
    initializedNotificationPromise = sendNotificationInternal('initialized', {})
      .then(() => {
        initializedNotificationSent = true;
      })
      .catch((err) => {
        initializedNotificationPromise = null;
        throw err;
      });
    return initializedNotificationPromise;
  }

  function resolveDocumentIdentity(input) {
    const raw = typeof input === 'string' ? input : input?.uri ?? input?.path;
    if (typeof raw !== 'string' || raw.length === 0) {
      throw new TypeError('Document must be identified by a uri or path string');
    }
    if (/^file:/i.test(raw)) {
      try {
        const path = fileUriToPath(raw);
        return { key: path, uri: pathToFileUri(path) };
      } catch {
        return { key: raw, uri: raw };
      }
    }
    const uri = pathToFileUri(raw);
    return { key: fileUriToPath(uri), uri };
  }

  function assertCanOpenDocument() {
    if (disposed) throw new Error('LSP client disposed');
    if (initializationState !== 'initialized') {
      throw new Error('LSP client is not initialized');
    }
    const sync = parseTextDocumentSyncCapability(serverCapabilities);
    if (![0, 1, 2].includes(sync.kind)) {
      throw new Error(`Unsupported text document synchronization kind: ${String(sync.kind)}`);
    }
    return sync;
  }

  function isFiniteNumber(value) {
    return typeof value === 'number' && Number.isFinite(value);
  }

  function convertSyncChange(change) {
    const range = change?.range;
    const text = typeof change?.text === 'string'
      ? change.text
      : (typeof change?.newText === 'string' ? change.newText : undefined);
    if (!range || text === undefined) {
      throw new TypeError('Incremental changes require {range, text}');
    }
    let lspRange;
    if (
      isFiniteNumber(range.startLineNumber) && isFiniteNumber(range.startColumn)
      && isFiniteNumber(range.endLineNumber) && isFiniteNumber(range.endColumn)
    ) {
      lspRange = crestRangeToLspRange(range);
    } else if (
      isFiniteNumber(range.start?.line) && isFiniteNumber(range.start?.character)
      && isFiniteNumber(range.end?.line) && isFiniteNumber(range.end?.character)
    ) {
      lspRange = crestRangeToLspRange(lspRangeToCrestRange(range));
    } else {
      throw new TypeError('Incremental change range is missing line/character components');
    }
    return { range: lspRange, text };
  }

  const parser = createLspStreamParser(
    (msg) => {
      const hasId = msg.id !== undefined && msg.id !== null;
      if (hasId && msg.method) {
        handleServerRequest(msg.id, msg.method, msg.params);
        return;
      }
      if (hasId) {
        const entry = pending.get(msg.id);
        if (!entry) return;
        pending.delete(msg.id);
        if (msg.error) {
          entry.reject(new Error(msg.error.message || 'LSP error'));
        } else {
          entry.resolve(msg.result);
        }
        return;
      }
      if (msg.method) {
        const handlers = notificationHandlers.get(msg.method);
        if (handlers) {
          for (const handler of handlers) {
            try {
              handler(msg.params);
            } catch (err) {
              if (log) log('error', `LSP notification handler error (${msg.method}): ${err?.message || err}`);
            }
          }
        }
      }
    },
    (err) => {
      if (log) log('warn', `LSP parse error: ${err?.message || err}`);
    }
  );

  const stdoutSub = processApi.onStdout((ev) => {
    if (ev && ev.processId === processId && typeof ev.data === 'string') {
      parser.push(ev.data);
    }
  });

  const exitSub = processApi.onExit((ev) => {
    if (ev && ev.processId === processId) {
      for (const entry of pending.values()) {
        entry.reject(new Error(`LSP process exited (${ev.exitCode})`));
      }
      pending.clear();
      openDocuments.clear();
    }
  });

  return Object.freeze({
    get initializationState() {
      return initializationState;
    },
    get serverCapabilities() {
      return serverCapabilities;
    },
    get positionEncoding() {
      return negotiatedPositionEncoding;
    },
    get isInitialized() {
      return initializationState === 'initialized';
    },
    initialize(options = {}) {
      if (disposed) return Promise.reject(new Error('LSP client disposed'));
      let params;
      try {
        params = buildLspInitializeParams(options);
      } catch (err) {
        return Promise.reject(err);
      }
      return performInitialize(params).then(async (result) => {
        await ensureInitializedNotification();
        return result.capabilities;
      });
    },
    isDocumentOpen(input) {
      try {
        return openDocuments.has(resolveDocumentIdentity(input).key);
      } catch {
        return false;
      }
    },
    async openDocument(doc) {
      const sync = assertCanOpenDocument();
      const { key, uri } = resolveDocumentIdentity(doc);
      if (openDocuments.has(key)) return false;
      if (!sync.openClose || sync.kind === 0) return false;
      const languageId = doc?.languageId;
      const text = doc?.text;
      if (typeof languageId !== 'string' || languageId.length === 0) {
        throw new TypeError('openDocument requires a languageId');
      }
      if (typeof text !== 'string') {
        throw new TypeError('openDocument requires text from the editor (Mythic remains the source of truth)');
      }
      const tracked = { uri, languageId, version: 1 };
      openDocuments.set(key, tracked);
      try {
        await sendNotificationInternal('textDocument/didOpen', {
          textDocument: { uri, languageId, version: 1, text }
        });
      } catch (err) {
        if (openDocuments.get(key) === tracked) openDocuments.delete(key);
        throw err;
      }
      return true;
    },
    async changeDocument(doc) {
      if (disposed) throw new Error('LSP client disposed');
      if (initializationState !== 'initialized') {
        throw new Error('LSP client is not initialized');
      }
      const { key } = resolveDocumentIdentity(doc);
      const tracked = openDocuments.get(key);
      if (!tracked) {
        throw new Error(`Document is not open: ${tracked?.uri ?? key}`);
      }
      const sync = parseTextDocumentSyncCapability(serverCapabilities);
      if (![1, 2].includes(sync.kind)) {
        throw new Error(`Unsupported text document synchronization kind: ${String(sync.kind)}`);
      }
      let contentChanges;
      if (sync.kind === 1) {
        if (typeof doc?.text !== 'string') {
          throw new TypeError('Full synchronization requires text for changeDocument');
        }
        contentChanges = [{ text: doc.text }];
      } else {
        if (!Array.isArray(doc?.changes) || doc.changes.length === 0) {
          throw new TypeError('Incremental synchronization requires a non-empty changes array');
        }
        contentChanges = doc.changes.map(convertSyncChange);
      }
      const nextVersion = tracked.version + 1;
      tracked.version = nextVersion;
      try {
        await sendNotificationInternal('textDocument/didChange', {
          textDocument: { uri: tracked.uri, version: nextVersion },
          contentChanges
        });
      } catch (err) {
        if (tracked.version === nextVersion) tracked.version = nextVersion - 1;
        throw err;
      }
      return true;
    },
    async saveDocument(doc) {
      if (disposed) throw new Error('LSP client disposed');
      if (initializationState !== 'initialized') {
        throw new Error('LSP client is not initialized');
      }
      const { key } = resolveDocumentIdentity(doc);
      const tracked = openDocuments.get(key);
      if (!tracked) {
        throw new Error(`Document is not open: ${key}`);
      }
      const sync = parseTextDocumentSyncCapability(serverCapabilities);
      if (![0, 1, 2].includes(sync.kind)) {
        throw new Error(`Unsupported text document synchronization kind: ${String(sync.kind)}`);
      }
      const save = sync.save;
      if (save === false || save === undefined || save === null) return false;
      const includeText = save && typeof save === 'object' && save.includeText === true;
      const params = { textDocument: { uri: tracked.uri } };
      if (includeText) {
        if (typeof doc?.text !== 'string') {
          throw new TypeError('Server save option includeText requires text for saveDocument');
        }
        params.text = doc.text;
      }
      await sendNotificationInternal('textDocument/didSave', params);
      return true;
    },
    async closeDocument(input) {
      const { key } = resolveDocumentIdentity(input);
      const tracked = openDocuments.get(key);
      if (!tracked) return false;
      openDocuments.delete(key);
      await sendNotificationInternal('textDocument/didClose', {
        textDocument: { uri: tracked.uri }
      });
      return true;
    },
    sendRequest(method, params, token) {
      if (method === 'initialize') {
        return performInitialize(params, token);
      }
      if (!disposed && initializationState === 'initializing') {
        return Promise.reject(new Error(`LSP client is initializing; '${method}' request is not allowed yet`));
      }
      if (!disposed && initializationState === 'failed') {
        return Promise.reject(new Error(`LSP client initialization failed; '${method}' request is not allowed`));
      }
      return sendRequestInternal(method, params, token);
    },
    sendNotification(method, params) {
      const written = sendNotificationInternal(method, params);
      if (method === 'initialized' && !disposed) {
        initializedNotificationSent = true;
      }
      return written;
    },
    onNotification(method, handler) {
      let set = notificationHandlers.get(method);
      if (!set) {
        set = new Set();
        notificationHandlers.set(method, set);
      }
      set.add(handler);
      return {
        dispose() {
          set.delete(handler);
        }
      };
    },
    onRequest(method, handler) {
      if (typeof method !== 'string' || method.length === 0) {
        throw new TypeError('LSP request method must be a non-empty string');
      }
      if (typeof handler !== 'function') {
        throw new TypeError('LSP request handler must be a function');
      }
      requestHandlers.set(method, handler);
      let handlerDisposed = false;
      return {
        dispose() {
          if (handlerDisposed) return;
          handlerDisposed = true;
          if (requestHandlers.get(method) === handler) {
            requestHandlers.delete(method);
          }
        }
      };
    },
    dispose() {
      disposed = true;
      initializationState = 'disposed';
      stdoutSub.dispose();
      exitSub.dispose();
      parser.reset();
      for (const entry of pending.values()) {
        entry.reject(new Error('LSP client disposed'));
      }
      pending.clear();
      notificationHandlers.clear();
      requestHandlers.clear();
      openDocuments.clear();
      initializePromise = null;
      initializedNotificationPromise = null;
    }
  });
}
class ExtHostLsp {
  constructor(rpc) {
    this._rpc = rpc;
  }

  createApi(processApi) {
    const log = (level, message) => this._rpc.workerLog(level, message);
    return Object.freeze({
      encodeMessage: encodeLspMessage,
      createStreamParser: createLspStreamParser,
      convertDiagnostics: convertLspDiagnostics,
      pathToFileUri,
      fileUriToPath,
      normalizeAndroidPath,
      lspPositionToCrestPosition,
      crestPositionToLspPosition,
      lspRangeToCrestRange,
      crestRangeToLspRange,
      lspTextEditToMythicTextEdit,
      lspTextEditsToMythicTextEdits,
      lspCompletionItemToMythic,
      lspCompletionResultToMythic,
      getCompletionItemDefaults,
      lspCompletionItemKindToMythic,
      mythicCompletionItemKindToLsp,
      lspCompletionTriggerKindToMythic,
      mythicCompletionTriggerKindToLsp,
      buildClientCapabilities: buildLspClientCapabilities,
      buildInitializeParams: buildLspInitializeParams,
      createClient(processId) {
        return createLspClient(processApi, processId, log);
      }
    });
  }
}

// --- extHostLifecycle.js ---
async function loadExtensionModule(extensionPath, mainFile, inlineSource, hasNetwork) {
  let source = inlineSource;
  if (typeof source !== 'string') {
    const normalizedBase = extensionPath.replace(/\/+$/, '');
    const normalizedMain = mainFile.replace(/^\/+/, '');
    const url = normalizedBase.startsWith('file://') || normalizedBase.startsWith('http')
      ? `${normalizedBase}/${normalizedMain}`
      : `file://${normalizedBase}/${normalizedMain}`;

    const response = await fetch(url);
    if (!response.ok && response.status !== 0) {
      throw new Error(`Failed to fetch extension entry '${url}' (${response.status})`);
    }
    source = await response.text();
  }
  const module = { exports: {} };
  // Shadow worker globals so extensions cannot bypass RPC or network capability checks.
  const argNames = ['module', 'exports', 'crest', 'self', 'postMessage', 'importScripts'];
  if (!hasNetwork) {
    argNames.push('fetch', 'WebSocket', 'XMLHttpRequest');
  }
  const factory = new Function(...argNames, source);
  return { factory, module };
}
class ExtHostLifecycle {
  constructor({ rpc, createCrestApi, extensionServices }) {
    this._rpc = rpc;
    this._createCrestApi = createCrestApi;
    this._extensionServices = extensionServices;
    this._activeExtensions = new Map();
  }

  async activate(msg) {
    const { extensionId, params = {} } = msg;
    if (this._activeExtensions.has(extensionId)) {
      this._rpc.sendResponse(msg.id, { ok: true });
      return;
    }

    try {
      const api = this._createCrestApi(extensionId, params.token);
      const { factory, module } = await loadExtensionModule(
        params.extensionPath,
        params.main,
        params.source,
        Boolean(params.hasNetwork)
      );
      factory(module, module.exports, api);
      const exported = module.exports;
      const context = {
        subscriptions: [],
        extensionPath: params.extensionPath || ''
      };
      if (typeof exported.activate === 'function') {
        await exported.activate(context, api);
      }
      this._activeExtensions.set(extensionId, { exported, context });
      this._rpc.workerLog('info', `Activated extension: ${extensionId}`);
      this._rpc.sendResponse(msg.id, { ok: true });
    } catch (err) {
      const message = err?.message || String(err);
      this._rpc.workerLog('error', `Failed to activate ${extensionId}: ${message}`);
      this._rpc.sendResponse(msg.id, null, message);
    }
  }

  async deactivate(msg) {
    const entry = this._activeExtensions.get(msg.extensionId);
    if (!entry) return;
    this._activeExtensions.delete(msg.extensionId);

    for (const service of this._extensionServices) {
      if (typeof service.disposeForExtension === 'function') {
        service.disposeForExtension(msg.extensionId);
      }
    }

    // Dispose context.subscriptions in reverse order via DisposableStore.
    const store = new DisposableStore((err, isAsync) => {
      const prefix = isAsync ? 'Async subscription dispose' : 'Subscription dispose error';
      this._rpc.workerLog('error', `${prefix} (${msg.extensionId}): ${err?.message || err}`);
    });
    const subs = Array.isArray(entry.context?.subscriptions) ? entry.context.subscriptions : [];
    for (const sub of subs) {
      store.add(sub);
    }
    store.dispose();

    if (typeof entry.exported?.deactivate === 'function') {
      try {
        await entry.exported.deactivate();
      } catch (err) {
        this._rpc.workerLog('error', `Deactivate error (${msg.extensionId}): ${err?.message || err}`);
      }
    }
  }
}

// --- workerMain.js ---
function createExtensionWorkerHost(transport = null) {
  const rpc = new RpcProtocol(transport);
  const commands = new ExtHostCommands(rpc);
  const windowService = new ExtHostWindow(rpc);
  const documents = new ExtHostDocuments();
  const editor = new ExtHostEditor(rpc, documents);
  const workspace = new ExtHostWorkspace(rpc);
  const processService = new ExtHostProcess(rpc);
  const diagnostics = new ExtHostDiagnostics(rpc);
  const languageFeatures = new ExtHostLanguageFeatures(rpc, diagnostics, documents);
  const lsp = new ExtHostLsp(rpc);

  function createCrestApi(extensionId, token) {
    const processApi = processService.createApi(extensionId, token);
    return Object.freeze({
      commands: commands.createApi(extensionId, token),
      window: windowService.createApi(extensionId, token),
      editor: editor.createApi(extensionId, token),
      workspace: workspace.createApi(extensionId, token),
      DiagnosticSeverity,
      process: processApi,
      languages: languageFeatures.createApi(extensionId, token),
      lsp: lsp.createApi(processApi)
    });
  }

  const lifecycle = new ExtHostLifecycle({
    rpc,
    createCrestApi,
    extensionServices: [commands, editor, processService, languageFeatures, diagnostics]
  });

  rpc.set(EXT_HOST_PROXIES.Lifecycle, lifecycle);
  rpc.set(EXT_HOST_PROXIES.Commands, commands);
  rpc.set(EXT_HOST_PROXIES.Editor, editor);
  rpc.set(EXT_HOST_PROXIES.Process, processService);
  rpc.set(EXT_HOST_PROXIES.LanguageFeatures, languageFeatures);

  return rpc;
}

const workerRpc = createExtensionWorkerHost();
self.onmessage = (event) => {
  workerRpc.handleRawMessage(event.data);
};
})();
