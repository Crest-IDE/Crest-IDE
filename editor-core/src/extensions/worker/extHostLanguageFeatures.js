import { CancellationTokenSource } from './cancellation.js';
import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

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
    return edits.filter(Boolean).map((e) => ({
      range: e.range,
      newText: String(e.newText ?? '')
    }));
  }
}

function normalizeLanguageIds(languageIds) {
  return Array.isArray(languageIds) ? languageIds : [String(languageIds || '*')];
}

export class ExtHostLanguageFeatures {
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
