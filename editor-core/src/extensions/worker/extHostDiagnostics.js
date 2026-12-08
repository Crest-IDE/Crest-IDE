import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export const DiagnosticSeverity = Object.freeze({
  Hint: 1,
  Info: 2,
  Warning: 4,
  Error: 8
});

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

export class ExtHostDiagnostics {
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
