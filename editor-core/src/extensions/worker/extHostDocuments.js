/**
 * Worker-side TextDocument mirror modeled after VS Code's
 * `extHostDocuments.ts` & `extHostDocumentData.ts`.
 *
 * Eliminates `MainThreadEditor.getText()` RPC round-trips once a document
 * is opened/synced into the worker.
 */

export class ExtHostDocumentData {
  constructor({ uri, filePath, languageId, version, text }) {
    this.uri = uri || filePath || '';
    this.filePath = filePath || uri || '';
    this.languageId = languageId || 'plaintext';
    this.version = Number(version) || 1;
    this._text = typeof text === 'string' ? text : null;
    this._lines = null;
  }

  get hasContent() {
    return typeof this._text === 'string';
  }

  getText() {
    return this._text ?? '';
  }

  get lineCount() {
    return this._ensureLines().length;
  }

  lineAt(lineNumber) {
    const lines = this._ensureLines();
    const idx = Math.max(0, Math.min(lines.length - 1, (Number(lineNumber) || 1) - 1));
    return {
      lineNumber: idx + 1,
      text: lines[idx] ?? ''
    };
  }

  update({ text, version, languageId }) {
    if (typeof text === 'string') {
      this._text = text;
      this._lines = null;
    }
    if (version !== undefined && version !== null) {
      this.version = Number(version) || this.version;
    }
    if (typeof languageId === 'string' && languageId.length > 0) {
      this.languageId = languageId;
    }
  }

  _ensureLines() {
    if (this._lines === null) {
      this._lines = (this._text ?? '').split(/\r?\n/);
    }
    return this._lines;
  }
}

export class ExtHostDocuments {
  constructor() {
    this._documents = new Map();
    this._activeKey = null;
  }

  onDidOpen(params = {}) {
    const key = this._normalizeKey(params.uri || params.filePath);
    if (!key) return null;
    let doc = this._documents.get(key);
    if (!doc) {
      doc = new ExtHostDocumentData({
        uri: params.uri || params.filePath,
        filePath: params.filePath || params.uri,
        languageId: params.languageId,
        version: params.versionId ?? 1,
        text: params.text
      });
      this._documents.set(key, doc);
    } else {
      doc.update({
        text: params.text,
        version: params.versionId,
        languageId: params.languageId
      });
    }
    this._activeKey = key;
    return doc;
  }

  onDidChange(params = {}) {
    const key = this._normalizeKey(params.uri || params.filePath);
    if (!key) return null;
    let doc = this._documents.get(key);
    if (!doc) {
      doc = new ExtHostDocumentData({
        uri: params.uri || params.filePath,
        filePath: params.filePath || params.uri,
        languageId: params.languageId,
        version: params.versionId ?? 1,
        text: params.text
      });
      this._documents.set(key, doc);
    } else {
      doc.update({
        text: params.text,
        version: params.versionId,
        languageId: params.languageId
      });
    }
    this._activeKey = key;
    return doc;
  }

  getDocument(uriOrPath) {
    const key = this._normalizeKey(uriOrPath);
    return key ? this._documents.get(key) || null : null;
  }

  getActiveDocument() {
    return this._activeKey ? this._documents.get(this._activeKey) || null : null;
  }

  clear() {
    this._documents.clear();
    this._activeKey = null;
  }

  _normalizeKey(raw) {
    if (!raw) return '';
    return String(raw).replace(/^file:\/\//, '');
  }
}
