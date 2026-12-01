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
let nextRpcId = 1;
let nextListenerId = 1;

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
      const context = { subscriptions: [] };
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
    // Dispose context.subscriptions in reverse order (VS Code DisposableStore pattern).
    const subs = Array.isArray(entry.context?.subscriptions) ? entry.context.subscriptions : [];
    for (let i = subs.length - 1; i >= 0; i--) {
      try {
        if (subs[i] && typeof subs[i].dispose === 'function') {
          subs[i].dispose();
        }
      } catch (err) {
        workerLog('error', `Subscription dispose error (${msg.extensionId}): ${err?.message || err}`);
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

  // Serialize lifecycle/commands per extension so one slow extension doesn't stall others.
  enqueueForExtension(parsed.extensionId, () => handleIncomingMessage(parsed));
};
