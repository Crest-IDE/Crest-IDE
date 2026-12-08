/**
 * Typed ProxyIdentifier & JSON-RPC 2.0 Protocol modeled after VS Code's
 * `proxyIdentifier.ts` and `rpcProtocol.ts`.
 */

export class ProxyIdentifier {
  constructor(sid) {
    this.sid = sid;
  }
}

export function createProxyIdentifier(identifier) {
  return new ProxyIdentifier(identifier);
}

export const MAIN_THREAD_PROXIES = Object.freeze({
  Commands: createProxyIdentifier('MainThreadCommands'),
  Window: createProxyIdentifier('MainThreadWindow'),
  Editor: createProxyIdentifier('MainThreadEditor'),
  Workspace: createProxyIdentifier('MainThreadWorkspace'),
  Process: createProxyIdentifier('MainThreadProcess'),
  LanguageFeatures: createProxyIdentifier('MainThreadLanguageFeatures'),
  Diagnostics: createProxyIdentifier('MainThreadDiagnostics')
});

export const EXT_HOST_PROXIES = Object.freeze({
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

export class RpcProtocol {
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
