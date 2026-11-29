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

function sendRpcRequest(extensionId, proxy, method, params = {}) {
  const id = `ext_${nextRpcId++}`;
  return new Promise((resolve, reject) => {
    pendingRequests.set(id, { resolve, reject });
    self.postMessage(
      JSON.stringify({
        jsonrpc: '2.0',
        id,
        extensionId,
        proxy,
        method,
        params
      })
    );
  });
}

function createCrestApi(extensionId) {
  return Object.freeze({
    commands: Object.freeze({
      registerCommand(commandId, callback) {
        if (typeof callback !== 'function') {
          throw new TypeError('Command callback must be a function');
        }
        commandCallbacks.set(commandId, { extensionId, callback });
        return {
          dispose() {
            commandCallbacks.delete(commandId);
          }
        };
      },
      executeCommand(commandId, args = {}) {
        return sendRpcRequest(extensionId, 'MainThreadCommands', 'execute', {
          commandId,
          args
        });
      }
    }),
    window: Object.freeze({
      showMessage(message, level = 'info') {
        return sendRpcRequest(extensionId, 'MainThreadWindow', 'showMessage', {
          message: String(message),
          level
        });
      }
    }),
    editor: Object.freeze({
      getText() {
        return sendRpcRequest(extensionId, 'MainThreadEditor', 'getText');
      },
      setText(text) {
        return sendRpcRequest(extensionId, 'MainThreadEditor', 'setText', {
          text: String(text)
        });
      },
      insertText(text) {
        return sendRpcRequest(extensionId, 'MainThreadEditor', 'insertText', {
          text: String(text)
        });
      },
      applyEdits(edits) {
        if (!Array.isArray(edits)) {
          throw new TypeError('applyEdits expects an array of edits');
        }
        return sendRpcRequest(extensionId, 'MainThreadEditor', 'applyEdits', { edits });
      },
      setDecorations(key, items) {
        return sendRpcRequest(extensionId, 'MainThreadEditor', 'setDecorations', {
          key: String(key),
          items: Array.isArray(items) ? items : []
        });
      },
      clearDecorations(key) {
        return sendRpcRequest(extensionId, 'MainThreadEditor', 'clearDecorations', {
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
    })
  });
}

async function loadExtensionModule(extensionPath, mainFile, inlineSource) {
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
  const factory = new Function('module', 'exports', 'crest', source);
  return { factory, module };
}

async function handleIncomingMessage(msg) {
  if (!msg) return;

  // Handle incoming host -> extension lifecycle or command calls
  if (msg.proxy === 'ExtHostLifecycle' && msg.method === 'activate') {
    const { extensionId, params } = msg;
    if (activeExtensions.has(extensionId)) return;

    try {
      const api = createCrestApi(extensionId);
      const { factory, module } = await loadExtensionModule(
        params.extensionPath,
        params.main,
        params.source
      );
      factory(module, module.exports, api);
      const exported = module.exports;
      const context = { subscriptions: [] };
      if (typeof exported.activate === 'function') {
        await exported.activate(context, api);
      }
      activeExtensions.set(extensionId, { exported, context });
      workerLog('info', `Activated extension: ${extensionId}`);
    } catch (err) {
      workerLog('error', `Failed to activate ${extensionId}: ${err?.message || err}`);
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
    for (const [id, entry] of openListeners.entries()) {
      if (entry.extensionId === msg.extensionId) openListeners.delete(id);
    }
    for (const [id, entry] of changeListeners.entries()) {
      if (entry.extensionId === msg.extensionId) changeListeners.delete(id);
    }
    for (const [id, entry] of saveListeners.entries()) {
      if (entry.extensionId === msg.extensionId) saveListeners.delete(id);
    }
    if (typeof entry.exported?.deactivate === 'function') {
      try {
        await entry.exported.deactivate();
      } catch (err) {
        console.error(`[ExtensionWorker] Deactivate error (${msg.extensionId}):`, err);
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

let lifecycleQueue = Promise.resolve();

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

  // Serialize activate/deactivate before command execution, without blocking on async command awaits.
  if (parsed.proxy === 'ExtHostLifecycle') {
    lifecycleQueue = lifecycleQueue
      .then(() => handleIncomingMessage(parsed))
      .catch((err) => workerLog('error', `Lifecycle error: ${err?.message || err}`));
  } else {
    lifecycleQueue
      .then(() => handleIncomingMessage(parsed))
      .catch((err) => workerLog('error', `Dispatch error: ${err?.message || err}`));
  }
};
