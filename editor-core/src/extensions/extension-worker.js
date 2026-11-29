/**
 * Crest-IDE Sandboxed Extension Host Worker
 *
 * Runs extension scripts off the main UI thread and communicates with the
 * Kotlin ExtensionHost via JSON-RPC 2.0 over postMessage.
 */

const activeExtensions = new Map();
const commandCallbacks = new Map();
const pendingRequests = new Map();
let nextRpcId = 1;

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

async function handleIncomingMessage(rawJson) {
  let msg;
  try {
    msg = JSON.parse(rawJson);
  } catch (err) {
    console.error('[ExtensionWorker] Invalid JSON:', err);
    return;
  }

  // Handle RPC response to a request initiated by an extension
  if (msg.id && !msg.method && pendingRequests.has(msg.id)) {
    const { resolve, reject } = pendingRequests.get(msg.id);
    pendingRequests.delete(msg.id);
    if (msg.error) {
      reject(new Error(msg.error.message || 'RPC Error'));
    } else {
      resolve(msg.result);
    }
    return;
  }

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
    } catch (err) {
      console.error(`[ExtensionWorker] Failed to activate ${extensionId}:`, err);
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
    if (typeof entry.exported?.deactivate === 'function') {
      try {
        await entry.exported.deactivate();
      } catch (err) {
        console.error(`[ExtensionWorker] Deactivate error (${msg.extensionId}):`, err);
      }
    }
    return;
  }

  if (msg.proxy === 'ExtHostCommands' && msg.method === 'execute') {
    const commandId = msg.params?.commandId;
    const entry = commandCallbacks.get(commandId);
    if (entry) {
      try {
        await entry.callback(msg.params?.args);
      } catch (err) {
        console.error(`[ExtensionWorker] Command '${commandId}' error:`, err);
      }
    }
  }
}

let messageQueue = Promise.resolve();

self.onmessage = (event) => {
  messageQueue = messageQueue
    .then(() => handleIncomingMessage(event.data))
    .catch((err) => console.error('[ExtensionWorker] Queue error:', err));
};
