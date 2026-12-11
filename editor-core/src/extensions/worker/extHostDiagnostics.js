import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export const DiagnosticSeverity = Object.freeze({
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
