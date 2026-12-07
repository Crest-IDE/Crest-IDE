/**
 * Crest-IDE Sandboxed Extension Host Worker
 *
 * Runs extension scripts off the main UI thread and communicates with the
 * Kotlin ExtensionHost via JSON-RPC 2.0 over postMessage.
 */

const activeExtensions = new Map();
const commandCallbacks = new Map();
const pendingRequests = new Map();
const openListeners = new Map();
const changeListeners = new Map();
const saveListeners = new Map();
const processStdoutListeners = new Map();
const processStderrListeners = new Map();
const processExitListeners = new Map();
const ownedProcesses = new Map(); // processId -> extensionId
const completionProviders = new Map(); // handle -> { extensionId, provider }
const activeProviderRequests = new Map(); // rpcRequestId -> { extensionId, cancel }
const ownedDiagnosticCollections = new Map(); // collectionId -> { extensionId, dispose }
let nextRpcId = 1;
let nextListenerId = 1;
let nextProviderHandle = 1;
let nextDiagnosticCollectionId = 1;

const DiagnosticSeverity = Object.freeze({
  Hint: 1,
  Info: 2,
  Warning: 4,
  Error: 8
});

function fromLspSeverity(lspSeverity) {
  switch (Number(lspSeverity)) {
    case 1: return DiagnosticSeverity.Error;
    case 2: return DiagnosticSeverity.Warning;
    case 3: return DiagnosticSeverity.Info;
    case 4: return DiagnosticSeverity.Hint;
    default: return DiagnosticSeverity.Error;
  }
}

function convertLspDiagnostics(lspDiagnostics) {
  if (!Array.isArray(lspDiagnostics)) return [];
  return lspDiagnostics.map((d) => {
    const start = d?.range?.start || {};
    const end = d?.range?.end || {};
    const startLine = Math.max(1, (Number(start.line) || 0) + 1);
    const startCol = Math.max(1, (Number(start.character) || 0) + 1);
    const endLine = Math.max(startLine, (Number(end.line) || 0) + 1);
    const endCol = Math.max(1, (Number(end.character) || 0) + 1);
    return {
      severity: fromLspSeverity(d?.severity),
      message: String(d?.message || ''),
      startLineNumber: startLine,
      startColumn: startCol,
      endLineNumber: endLine,
      endColumn: endCol,
      source: d?.source ? String(d.source) : '',
      code: d?.code !== undefined && d?.code !== null ? String(d.code) : ''
    };
  });
}

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder('utf-8');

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

function createLspClient(processApi, processId) {
  let nextLspId = 1;
  let disposed = false;
  const pending = new Map();
  const notificationHandlers = new Map();

  const parser = createLspStreamParser(
    (msg) => {
      if (msg.id !== undefined && msg.id !== null && !msg.method) {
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
              workerLog('error', `LSP notification handler error (${msg.method}): ${err?.message || err}`);
            }
          }
        }
      }
    },
    (err) => workerLog('warn', `LSP parse error: ${err?.message || err}`)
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
    }
  });

  return Object.freeze({
    sendRequest(method, params, token) {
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
              processApi.writeStdin(
                processId,
                encodeLspMessage({ jsonrpc: '2.0', method: '$/cancelRequest', params: { id } })
              ).catch(() => {});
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
    },
    sendNotification(method, params) {
      if (disposed) return Promise.resolve();
      const frame = encodeLspMessage({ jsonrpc: '2.0', method, params });
      return processApi.writeStdin(processId, frame);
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
    dispose() {
      disposed = true;
      stdoutSub.dispose();
      exitSub.dispose();
      parser.reset();
      for (const entry of pending.values()) {
        entry.reject(new Error('LSP client disposed'));
      }
      pending.clear();
      notificationHandlers.clear();
    }
  });
}

function createWorkerCancellationTokenSource() {
  let cancelled = false;
  const listeners = new Set();
  const token = Object.freeze({
    get isCancellationRequested() {
      return cancelled;
    },
    onCancellationRequested(listener) {
      if (cancelled) {
        listener();
        return { dispose() {} };
      }
      listeners.add(listener);
      return { dispose: () => listeners.delete(listener) };
    }
  });
  return {
    token,
    cancel() {
      if (cancelled) return;
      cancelled = true;
      for (const listener of Array.from(listeners)) {
        try {
          listener();
        } catch (_) {}
      }
      listeners.clear();
    }
  };
}

function workerLog(level, message) {
  self.postMessage(
    JSON.stringify({
      __workerLog: true,
      level,
      message: String(message)
    })
  );
}

function sendRpcRequest(extensionId, token, proxy, method, params = {}) {
  const id = `ext_${nextRpcId++}`;
  return new Promise((resolve, reject) => {
    pendingRequests.set(id, { resolve, reject });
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
    self.postMessage(JSON.stringify(payload));
  });
}

function sendLifecycleResponse(id, result, errorMessage) {
  if (!id) return;
  const payload = { jsonrpc: '2.0', id };
  if (errorMessage) {
    payload.error = { message: String(errorMessage) };
  } else {
    payload.result = result ?? true;
  }
  self.postMessage(JSON.stringify(payload));
}

function createCrestApi(extensionId, token) {
  const processApi = Object.freeze({
    async spawn(command, args = [], options = {}) {
      const res = await sendRpcRequest(extensionId, token, 'MainThreadProcess', 'spawn', {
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
      return sendRpcRequest(extensionId, token, 'MainThreadProcess', 'writeStdin', {
        processId: String(processId),
        data: String(data)
      });
    },
    kill(processId) {
      ownedProcesses.delete(String(processId));
      return sendRpcRequest(extensionId, token, 'MainThreadProcess', 'kill', {
        processId: String(processId)
      });
    },
    onStdout(listener) {
      if (typeof listener !== 'function') throw new TypeError('onStdout listener must be a function');
      const id = nextListenerId++;
      processStdoutListeners.set(id, { extensionId, listener });
      return { dispose: () => processStdoutListeners.delete(id) };
    },
    onStderr(listener) {
      if (typeof listener !== 'function') throw new TypeError('onStderr listener must be a function');
      const id = nextListenerId++;
      processStderrListeners.set(id, { extensionId, listener });
      return { dispose: () => processStderrListeners.delete(id) };
    },
    onExit(listener) {
      if (typeof listener !== 'function') throw new TypeError('onExit listener must be a function');
      const id = nextListenerId++;
      processExitListeners.set(id, { extensionId, listener });
      return { dispose: () => processExitListeners.delete(id) };
    }
  });

  return Object.freeze({
    commands: Object.freeze({
      registerCommand(commandId, callback) {
        if (typeof callback !== 'function') {
          throw new TypeError('Command callback must be a function');
        }
        const existing = commandCallbacks.get(commandId);
        if (existing && existing.extensionId !== extensionId) {
          throw new Error(`Command '${commandId}' is already registered by '${existing.extensionId}'`);
        }
        commandCallbacks.set(commandId, { extensionId, callback });
        return {
          dispose() {
            const current = commandCallbacks.get(commandId);
            if (current && current.extensionId === extensionId) {
              commandCallbacks.delete(commandId);
            }
          }
        };
      },
      executeCommand(commandId, args = {}) {
        return sendRpcRequest(extensionId, token, 'MainThreadCommands', 'execute', {
          commandId,
          args
        });
      }
    }),
    window: Object.freeze({
      showMessage(message, level = 'info') {
        return sendRpcRequest(extensionId, token, 'MainThreadWindow', 'showMessage', {
          message: String(message),
          level
        });
      }
    }),
    editor: Object.freeze({
      getActiveDocument() {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'getActiveDocument');
      },
      getSelection() {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'getSelection');
      },
      setSelection(startLineNumber, startColumn, endLineNumber, endColumn) {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'setSelection', {
          startLineNumber: Number(startLineNumber) || 1,
          startColumn: Number(startColumn) || 1,
          endLineNumber: Number(endLineNumber ?? startLineNumber) || 1,
          endColumn: Number(endColumn ?? startColumn) || 1
        });
      },
      revealLine(lineNumber, column = 1) {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'revealLine', {
          lineNumber: Number(lineNumber) || 1,
          column: Number(column) || 1
        });
      },
      getText() {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'getText');
      },
      setText(text) {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'setText', {
          text: String(text)
        });
      },
      insertText(text) {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'insertText', {
          text: String(text)
        });
      },
      applyEdits(edits) {
        if (!Array.isArray(edits)) {
          throw new TypeError('applyEdits expects an array of edits');
        }
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'applyEdits', { edits });
      },
      setDecorations(key, items) {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'setDecorations', {
          key: String(key),
          items: Array.isArray(items) ? items : []
        });
      },
      clearDecorations(key) {
        return sendRpcRequest(extensionId, token, 'MainThreadEditor', 'clearDecorations', {
          key: String(key)
        });
      },
      onDidOpen(listener) {
        if (typeof listener !== 'function') {
          throw new TypeError('onDidOpen listener must be a function');
        }
        const id = nextListenerId++;
        openListeners.set(id, { extensionId, listener });
        return { dispose: () => openListeners.delete(id) };
      },
      onDidChange(listener) {
        if (typeof listener !== 'function') {
          throw new TypeError('onDidChange listener must be a function');
        }
        const id = nextListenerId++;
        changeListeners.set(id, { extensionId, listener });
        return { dispose: () => changeListeners.delete(id) };
      },
      onDidSave(listener) {
        if (typeof listener !== 'function') {
          throw new TypeError('onDidSave listener must be a function');
        }
        const id = nextListenerId++;
        saveListeners.set(id, { extensionId, listener });
        return { dispose: () => saveListeners.delete(id) };
      }
    }),
    workspace: Object.freeze({
      getRootPath() {
        return sendRpcRequest(extensionId, token, 'MainThreadWorkspace', 'getRootPath');
      },
      readFile(relativePath) {
        return sendRpcRequest(extensionId, token, 'MainThreadWorkspace', 'readFile', {
          path: String(relativePath)
        });
      },
      writeFile(relativePath, content) {
        return sendRpcRequest(extensionId, token, 'MainThreadWorkspace', 'writeFile', {
          path: String(relativePath),
          content: String(content)
        });
      },
      findFiles(glob = '**/*', maxResults = 200) {
        return sendRpcRequest(extensionId, token, 'MainThreadWorkspace', 'findFiles', {
          glob: String(glob),
          maxResults: Number(maxResults) || 200
        });
      }
    }),
    DiagnosticSeverity,
    process: processApi,
    languages: Object.freeze({
      createDiagnosticCollection(name = 'default') {
        const collectionId = nextDiagnosticCollectionId++;
        const owner = `${String(name || 'default')}#${collectionId}`;
        const data = new Map();
        let disposed = false;

        function normalizeMarker(m) {
          const startLine = Math.max(1, Number(m?.startLineNumber) || 1);
          const startCol = Math.max(1, Number(m?.startColumn) || 1);
          const endLine = Math.max(startLine, Number(m?.endLineNumber) || startLine);
          const endCol = Math.max(1, Number(m?.endColumn) || (startCol + 1));
          return {
            severity: Number(m?.severity) || DiagnosticSeverity.Error,
            message: String(m?.message || ''),
            startLineNumber: startLine,
            startColumn: startCol,
            endLineNumber: endLine,
            endColumn: endCol,
            source: m?.source ? String(m.source) : '',
            code: m?.code !== undefined && m?.code !== null ? String(m.code) : ''
          };
        }

        function syncEntries(uris) {
          if (disposed || uris.length === 0) return;
          const entries = uris.map((u) => ({
            uri: u,
            markers: data.get(u) || []
          }));
          sendRpcRequest(extensionId, token, 'MainThreadDiagnostics', 'changeMany', {
            owner,
            entries
          }).catch((err) => workerLog('error', `Diagnostics.changeMany failed: ${err?.message || err}`));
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
            sendRpcRequest(extensionId, token, 'MainThreadDiagnostics', 'clear', {
              owner
            }).catch((err) => workerLog('error', `Diagnostics.clear failed: ${err?.message || err}`));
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
            ownedDiagnosticCollections.delete(collectionId);
          }
        });

        ownedDiagnosticCollections.set(collectionId, {
          extensionId,
          dispose: () => collection.dispose()
        });
        return collection;
      },
      registerCompletionProvider(languageIds, provider, options = {}) {
        if (!provider || typeof provider.provideCompletionItems !== 'function') {
          throw new TypeError('Completion provider must implement provideCompletionItems');
        }
        const handle = nextProviderHandle++;
        const normalizedLangs = Array.isArray(languageIds)
          ? languageIds
          : [String(languageIds || '*')];
        const triggerCharacters = Array.isArray(options.triggerCharacters)
          ? options.triggerCharacters
          : Array.isArray(provider.triggerCharacters)
            ? provider.triggerCharacters
            : [];
        const supportsResolve = typeof provider.resolveCompletionItem === 'function';

        completionProviders.set(handle, { extensionId, provider });
        sendRpcRequest(extensionId, token, 'MainThreadLanguageFeatures', 'registerCompletionsProvider', {
          handle,
          languageIds: normalizedLangs,
          triggerCharacters,
          supportsResolve
        }).catch((err) => workerLog('error', `registerCompletionProvider failed: ${err?.message || err}`));

        return {
          dispose() {
            if (completionProviders.delete(handle)) {
              sendRpcRequest(extensionId, token, 'MainThreadLanguageFeatures', 'unregister', {
                handle
              }).catch(() => {});
            }
          }
        };
      }
    }),
    lsp: Object.freeze({
      encodeMessage: encodeLspMessage,
      createStreamParser: createLspStreamParser,
      convertDiagnostics: convertLspDiagnostics,
      createClient(processId) {
        return createLspClient(processApi, processId);
      }
    })
  });
}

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

async function handleIncomingMessage(msg) {
  if (!msg) return;

  // Handle incoming host -> extension lifecycle or command calls
  if (msg.proxy === 'ExtHostLifecycle' && msg.method === 'activate') {
    const { extensionId, params = {} } = msg;
    if (activeExtensions.has(extensionId)) {
      sendLifecycleResponse(msg.id, { ok: true });
      return;
    }

    try {
      const api = createCrestApi(extensionId, params.token);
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
      activeExtensions.set(extensionId, { exported, context });
      workerLog('info', `Activated extension: ${extensionId}`);
      sendLifecycleResponse(msg.id, { ok: true });
    } catch (err) {
      const message = err?.message || String(err);
      workerLog('error', `Failed to activate ${extensionId}: ${message}`);
      sendLifecycleResponse(msg.id, null, message);
    }
    return;
  }

  if (msg.proxy === 'ExtHostLifecycle' && msg.method === 'deactivate') {
    const entry = activeExtensions.get(msg.extensionId);
    if (!entry) return;
    activeExtensions.delete(msg.extensionId);

    for (const [cmdId, cmdEntry] of commandCallbacks.entries()) {
      if (cmdEntry.extensionId === msg.extensionId) {
        commandCallbacks.delete(cmdId);
      }
    }
    for (const [id, listenerEntry] of openListeners.entries()) {
      if (listenerEntry.extensionId === msg.extensionId) openListeners.delete(id);
    }
    for (const [id, listenerEntry] of changeListeners.entries()) {
      if (listenerEntry.extensionId === msg.extensionId) changeListeners.delete(id);
    }
    for (const [id, listenerEntry] of saveListeners.entries()) {
      if (listenerEntry.extensionId === msg.extensionId) saveListeners.delete(id);
    }
    for (const [id, listenerEntry] of processStdoutListeners.entries()) {
      if (listenerEntry.extensionId === msg.extensionId) processStdoutListeners.delete(id);
    }
    for (const [id, listenerEntry] of processStderrListeners.entries()) {
      if (listenerEntry.extensionId === msg.extensionId) processStderrListeners.delete(id);
    }
    for (const [id, listenerEntry] of processExitListeners.entries()) {
      if (listenerEntry.extensionId === msg.extensionId) processExitListeners.delete(id);
    }
    for (const [procId, ownerId] of ownedProcesses.entries()) {
      if (ownerId === msg.extensionId) ownedProcesses.delete(procId);
    }
    for (const [handle, reg] of completionProviders.entries()) {
      if (reg.extensionId === msg.extensionId) completionProviders.delete(handle);
    }
    for (const [reqId, activeReq] of activeProviderRequests.entries()) {
      if (activeReq.extensionId === msg.extensionId) {
        activeProviderRequests.delete(reqId);
        activeReq.cancel();
      }
    }
    // Dispose context.subscriptions in reverse order (VS Code DisposableStore pattern).
    const subs = Array.isArray(entry.context?.subscriptions) ? entry.context.subscriptions : [];
    for (let i = subs.length - 1; i >= 0; i--) {
      try {
        if (subs[i] && typeof subs[i].dispose === 'function') {
          const maybePromise = subs[i].dispose();
          if (maybePromise && typeof maybePromise.catch === 'function') {
            maybePromise.catch((err) => {
              workerLog('warn', `Async subscription dispose (${msg.extensionId}): ${err?.message || err}`);
            });
          }
        }
      } catch (err) {
        workerLog('error', `Subscription dispose error (${msg.extensionId}): ${err?.message || err}`);
      }
    }
    for (const [colId, col] of ownedDiagnosticCollections.entries()) {
      if (col.extensionId === msg.extensionId) {
        ownedDiagnosticCollections.delete(colId);
        col.dispose();
      }
    }
    if (typeof entry.exported?.deactivate === 'function') {
      try {
        await entry.exported.deactivate();
      } catch (err) {
        workerLog('error', `Deactivate error (${msg.extensionId}): ${err?.message || err}`);
      }
    }
    return;
  }

  if (msg.proxy === 'ExtHostEditor' && msg.method === 'onDidOpen') {
    for (const entry of openListeners.values()) {
      if (entry.extensionId === msg.extensionId) {
        try {
          await entry.listener(msg.params || {});
        } catch (err) {
          console.error('[ExtensionWorker] onDidOpen error:', err);
        }
      }
    }
    return;
  }

  if (msg.proxy === 'ExtHostEditor' && msg.method === 'onDidChange') {
    for (const entry of changeListeners.values()) {
      if (entry.extensionId === msg.extensionId) {
        try {
          await entry.listener(msg.params || {});
        } catch (err) {
          workerLog('error', `onDidChange error: ${err?.message || err}`);
        }
      }
    }
    return;
  }

  if (msg.proxy === 'ExtHostEditor' && msg.method === 'onDidSave') {
    for (const entry of saveListeners.values()) {
      if (entry.extensionId === msg.extensionId) {
        try {
          await entry.listener(msg.params || {});
        } catch (err) {
          console.error('[ExtensionWorker] onDidSave error:', err);
        }
      }
    }
    return;
  }

  if (msg.proxy === 'ExtHostCommands' && msg.method === 'execute') {
    const commandId = msg.params?.commandId;
    const entry = commandCallbacks.get(commandId);
    if (entry) {
      workerLog('info', `Executing command: ${commandId}`);
      try {
        await entry.callback(msg.params?.args);
      } catch (err) {
        workerLog('error', `Command '${commandId}' error: ${err?.message || err}`);
      }
    } else {
      workerLog('warn', `No callback registered for command: ${commandId}`);
    }
    return;
  }

  if (msg.proxy === 'ExtHostProcess') {
    const map = msg.method === 'onStdout'
      ? processStdoutListeners
      : msg.method === 'onStderr'
        ? processStderrListeners
        : msg.method === 'onExit'
          ? processExitListeners
          : null;
    if (msg.method === 'onExit' && msg.params?.processId) {
      ownedProcesses.delete(msg.params.processId);
    }
    if (map) {
      for (const entry of map.values()) {
        if (entry.extensionId === msg.extensionId) {
          try {
            await entry.listener(msg.params || {});
          } catch (err) {
            workerLog('error', `ExtHostProcess.${msg.method} error: ${err?.message || err}`);
          }
        }
      }
    }
    return;
  }

  if (msg.proxy === 'ExtHostLanguageFeatures' && msg.method === 'cancelRequest') {
    const targetReqId = msg.params?.requestId;
    const activeReq = targetReqId ? activeProviderRequests.get(targetReqId) : null;
    if (activeReq) {
      activeProviderRequests.delete(targetReqId);
      activeReq.cancel();
    }
    return;
  }

  if (msg.proxy === 'ExtHostLanguageFeatures' && msg.method === 'provideCompletionItems') {
    const { handle, uri, position, context } = msg.params || {};
    const entry = completionProviders.get(handle);
    if (!entry) {
      sendLifecycleResponse(msg.id, null, `Unknown completion provider handle=${handle}`);
      return;
    }
    const cts = createWorkerCancellationTokenSource();
    if (msg.id) {
      activeProviderRequests.set(msg.id, { extensionId: msg.extensionId, cancel: cts.cancel });
    }
    try {
      const result = await entry.provider.provideCompletionItems(
        { uri, position, context },
        cts.token
      );
      sendLifecycleResponse(msg.id, result ?? null);
    } catch (err) {
      sendLifecycleResponse(msg.id, null, err?.message || String(err));
    } finally {
      if (msg.id) activeProviderRequests.delete(msg.id);
    }
    return;
  }

  if (msg.proxy === 'ExtHostLanguageFeatures' && msg.method === 'resolveCompletionItem') {
    const { handle, item } = msg.params || {};
    const entry = completionProviders.get(handle);
    if (!entry || typeof entry.provider.resolveCompletionItem !== 'function') {
      sendLifecycleResponse(msg.id, item ?? null);
      return;
    }
    const cts = createWorkerCancellationTokenSource();
    if (msg.id) {
      activeProviderRequests.set(msg.id, { extensionId: msg.extensionId, cancel: cts.cancel });
    }
    try {
      const resolved = await entry.provider.resolveCompletionItem(item, cts.token);
      sendLifecycleResponse(msg.id, resolved ?? item ?? null);
    } catch (err) {
      sendLifecycleResponse(msg.id, null, err?.message || String(err));
    } finally {
      if (msg.id) activeProviderRequests.delete(msg.id);
    }
    return;
  }
}

const extensionQueues = new Map();

function enqueueForExtension(extensionId, task) {
  const key = extensionId || '__global__';
  const prev = extensionQueues.get(key) || Promise.resolve();
  const next = prev
    .then(task)
    .catch((err) => workerLog('error', `Dispatch error (${key}): ${err?.message || err}`));
  extensionQueues.set(key, next);
}

self.onmessage = (event) => {
  let parsed = null;
  try {
    parsed = JSON.parse(event.data);
  } catch (err) {
    workerLog('error', `Invalid JSON message: ${err?.message || err}`);
    return;
  }

  // Resolve pending extension->host RPC responses immediately (never queue behind callbacks!)
  if (parsed.id && !parsed.method && pendingRequests.has(parsed.id)) {
    const { resolve, reject } = pendingRequests.get(parsed.id);
    pendingRequests.delete(parsed.id);
    if (parsed.error) {
      reject(new Error(parsed.error.message || 'RPC Error'));
    } else {
      resolve(parsed.result);
    }
    return;
  }

  // Process I/O and language feature requests must not queue behind each other
  // (otherwise an in-flight completion awaiting stdout would deadlock).
  if (parsed.proxy === 'ExtHostProcess' || parsed.proxy === 'ExtHostLanguageFeatures') {
    handleIncomingMessage(parsed).catch((err) =>
      workerLog('error', `Async dispatch error (${parsed.proxy}.${parsed.method}): ${err?.message || err}`)
    );
    return;
  }

  // Serialize lifecycle/commands per extension so one slow extension doesn't stall others.
  enqueueForExtension(parsed.extensionId, () => handleIncomingMessage(parsed));
};
