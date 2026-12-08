import { CancellationTokenSource } from './cancellation.js';
import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export class ExtHostLanguageFeatures {
  constructor(rpc, diagnostics) {
    this._rpc = rpc;
    this._diagnostics = diagnostics;
    this._completionProviders = new Map(); // handle -> { extensionId, provider }
    this._activeRequests = new Map(); // rpcRequestId -> { extensionId, cancel }
    this._nextHandle = 1;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.LanguageFeatures, extensionId, token);
    const providers = this._completionProviders;
    const rpc = this._rpc;
    const diagnostics = this._diagnostics;

    return Object.freeze({
      createDiagnosticCollection: (name = 'default') =>
        diagnostics.createDiagnosticCollection(extensionId, token, name),

      registerCompletionProvider: (languageIds, provider, options = {}) => {
        if (!provider || typeof provider.provideCompletionItems !== 'function') {
          throw new TypeError('Completion provider must implement provideCompletionItems');
        }
        const handle = this._nextHandle++;
        const normalizedLangs = Array.isArray(languageIds)
          ? languageIds
          : [String(languageIds || '*')];
        const triggerCharacters = Array.isArray(options.triggerCharacters)
          ? options.triggerCharacters
          : Array.isArray(provider.triggerCharacters)
            ? provider.triggerCharacters
            : [];
        const supportsResolve = typeof provider.resolveCompletionItem === 'function';

        providers.set(handle, { extensionId, provider });
        mainThread
          .registerCompletionsProvider({
            handle,
            languageIds: normalizedLangs,
            triggerCharacters,
            supportsResolve
          })
          .catch((err) => rpc.workerLog('error', `registerCompletionProvider failed: ${err?.message || err}`));

        return {
          dispose() {
            if (providers.delete(handle)) {
              mainThread.unregister({ handle }).catch(() => {});
            }
          }
        };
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
    const { handle, uri, position, context } = msg.params || {};
    const entry = this._completionProviders.get(handle);
    if (!entry) {
      this._rpc.sendResponse(msg.id, null, `Unknown completion provider handle=${handle}`);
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
      const result = await entry.provider.provideCompletionItems(
        { uri, position, context },
        cts.token
      );
      this._rpc.sendResponse(msg.id, result ?? null);
    } catch (err) {
      this._rpc.sendResponse(msg.id, null, err?.message || String(err));
    } finally {
      if (msg.id) this._activeRequests.delete(msg.id);
    }
  }

  async resolveCompletionItem(msg) {
    const { handle, item } = msg.params || {};
    const entry = this._completionProviders.get(handle);
    if (!entry || typeof entry.provider.resolveCompletionItem !== 'function') {
      this._rpc.sendResponse(msg.id, item ?? null);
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
      const resolved = await entry.provider.resolveCompletionItem(item, cts.token);
      this._rpc.sendResponse(msg.id, resolved ?? item ?? null);
    } catch (err) {
      this._rpc.sendResponse(msg.id, null, err?.message || String(err));
    } finally {
      if (msg.id) this._activeRequests.delete(msg.id);
    }
  }

  disposeForExtension(extensionId) {
    for (const [handle, reg] of this._completionProviders.entries()) {
      if (reg.extensionId === extensionId) this._completionProviders.delete(handle);
    }
    for (const [reqId, activeReq] of this._activeRequests.entries()) {
      if (activeReq.extensionId === extensionId) {
        this._activeRequests.delete(reqId);
        activeReq.cancel();
      }
    }
  }
}
