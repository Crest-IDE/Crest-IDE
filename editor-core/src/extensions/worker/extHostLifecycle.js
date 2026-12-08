import { DisposableStore } from './cancellation.js';

export async function loadExtensionModule(extensionPath, mainFile, inlineSource, hasNetwork) {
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

export class ExtHostLifecycle {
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
