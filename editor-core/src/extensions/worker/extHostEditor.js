import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export class ExtHostEditor {
  constructor(rpc) {
    this._rpc = rpc;
    this._openListeners = new Map();
    this._changeListeners = new Map();
    this._saveListeners = new Map();
    this._nextListenerId = 1;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Editor, extensionId, token);
    const addListener = (map, listener, name) => {
      if (typeof listener !== 'function') {
        throw new TypeError(`${name} listener must be a function`);
      }
      const id = this._nextListenerId++;
      map.set(id, { extensionId, listener });
      return { dispose: () => map.delete(id) };
    };

    return Object.freeze({
      getActiveDocument: () => mainThread.getActiveDocument(),
      getSelection: () => mainThread.getSelection(),
      setSelection: (startLineNumber, startColumn, endLineNumber, endColumn) =>
        mainThread.setSelection({
          startLineNumber: Number(startLineNumber) || 1,
          startColumn: Number(startColumn) || 1,
          endLineNumber: Number(endLineNumber ?? startLineNumber) || 1,
          endColumn: Number(endColumn ?? startColumn) || 1
        }),
      revealLine: (lineNumber, column = 1) =>
        mainThread.revealLine({
          lineNumber: Number(lineNumber) || 1,
          column: Number(column) || 1
        }),
      getText: () => mainThread.getText(),
      setText: (text) => mainThread.setText({ text: String(text) }),
      insertText: (text) => mainThread.insertText({ text: String(text) }),
      applyEdits(edits) {
        if (!Array.isArray(edits)) {
          throw new TypeError('applyEdits expects an array of edits');
        }
        return mainThread.applyEdits({ edits });
      },
      setDecorations: (key, items) =>
        mainThread.setDecorations({
          key: String(key),
          items: Array.isArray(items) ? items : []
        }),
      clearDecorations: (key) => mainThread.clearDecorations({ key: String(key) }),
      onDidOpen: (listener) => addListener(this._openListeners, listener, 'onDidOpen'),
      onDidChange: (listener) => addListener(this._changeListeners, listener, 'onDidChange'),
      onDidSave: (listener) => addListener(this._saveListeners, listener, 'onDidSave')
    });
  }

  async onDidOpen(msg) {
    await this._dispatchListeners(this._openListeners, msg, 'onDidOpen');
  }

  async onDidChange(msg) {
    await this._dispatchListeners(this._changeListeners, msg, 'onDidChange');
  }

  async onDidSave(msg) {
    await this._dispatchListeners(this._saveListeners, msg, 'onDidSave');
  }

  async _dispatchListeners(map, msg, eventName) {
    for (const entry of map.values()) {
      if (entry.extensionId === msg.extensionId) {
        try {
          await entry.listener(msg.params || {});
        } catch (err) {
          this._rpc.workerLog('error', `${eventName} error: ${err?.message || err}`);
        }
      }
    }
  }

  disposeForExtension(extensionId) {
    for (const map of [this._openListeners, this._changeListeners, this._saveListeners]) {
      for (const [id, entry] of map.entries()) {
        if (entry.extensionId === extensionId) map.delete(id);
      }
    }
  }
}
