import { DiagnosticSeverity } from './extHostDiagnostics.js';

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder('utf-8');

function fromLspSeverity(lspSeverity) {
  switch (Number(lspSeverity)) {
    case 1: return DiagnosticSeverity.Error;
    case 2: return DiagnosticSeverity.Warning;
    case 3: return DiagnosticSeverity.Info;
    case 4: return DiagnosticSeverity.Hint;
    default: return DiagnosticSeverity.Error;
  }
}

// ---------------------------------------------------------------------------
// Path <-> file URI conversion (Android contract)
//
// Crest/Mythic document paths are absolute POSIX paths. LSP file URIs are
// derived lexically from those paths: segment-wise percent-encoding, empty
// authority (or `localhost`), no query/fragment. The Android app-private
// prefix is canonicalized from `/data/user/0/...` to `/data/data/...` in both
// directions; RootfsManager bind-mounts the app files directory at both
// prefixes (and at `/files`), so either spelling resolves to the same files
// inside the Rootfs. Non-localhost authorities (UNC shares) have no Crest
// mapping and are rejected instead of being silently mangled into paths.
// ---------------------------------------------------------------------------

export function normalizeAndroidPath(filePath) {
  if (typeof filePath !== 'string') {
    throw new TypeError('Android path must be a string');
  }
  if (filePath === '/data/user/0') return '/data/data';
  if (filePath.startsWith('/data/user/0/')) {
    return `/data/data/${filePath.slice('/data/user/0/'.length)}`;
  }
  return filePath;
}

function encodeUriPathSegment(segment) {
  try {
    return encodeURIComponent(segment);
  } catch {
    throw new TypeError(`Path segment cannot be encoded as a file URI: ${segment}`);
  }
}

function decodeUriPathSegment(segment) {
  let decoded;
  try {
    decoded = decodeURIComponent(segment);
  } catch {
    throw new TypeError(`Invalid percent-encoding in file URI segment: ${segment}`);
  }
  if (decoded.includes('/') || decoded.includes('\0')) {
    throw new TypeError(`Encoded slash or NUL is not allowed in a file URI segment: ${segment}`);
  }
  return decoded;
}

export function pathToFileUri(filePath) {
  if (typeof filePath !== 'string' || filePath.length === 0) {
    throw new TypeError('pathToFileUri requires a non-empty absolute path string');
  }
  const normalized = normalizeAndroidPath(filePath);
  if (!normalized.startsWith('/')) {
    throw new TypeError(`pathToFileUri requires an absolute POSIX path, got: ${filePath}`);
  }
  if (normalized.startsWith('//') && !normalized.startsWith('///')) {
    throw new TypeError(`UNC/authority paths are not supported by Crest file URIs: ${filePath}`);
  }
  return `file://${normalized.split('/').map(encodeUriPathSegment).join('/')}`;
}

export function fileUriToPath(uri) {
  if (typeof uri !== 'string' || uri.length === 0) {
    throw new TypeError('fileUriToPath requires a non-empty file URI string');
  }
  const schemeMatch = /^([A-Za-z][A-Za-z0-9+.-]*):/.exec(uri);
  if (!schemeMatch || schemeMatch[1].toLowerCase() !== 'file') {
    const scheme = schemeMatch ? schemeMatch[1] : '';
    throw new TypeError(`Expected a file URI, got scheme '${scheme || '(none)'}'`);
  }
  const rest = uri.slice(schemeMatch[0].length);
  if (rest.includes('?') || rest.includes('#')) {
    throw new TypeError(`File URI must not contain a query or fragment: ${uri}`);
  }

  let pathPart;
  if (rest.startsWith('//')) {
    const afterAuthorityMarker = rest.slice(2);
    const slashIndex = afterAuthorityMarker.indexOf('/');
    const authority = slashIndex === -1 ? afterAuthorityMarker : afterAuthorityMarker.slice(0, slashIndex);
    if (authority !== '' && authority.toLowerCase() !== 'localhost') {
      throw new TypeError(`Unsupported file URI authority '${authority}' (Crest supports only empty/localhost)`);
    }
    pathPart = slashIndex === -1 ? '' : afterAuthorityMarker.slice(slashIndex);
  } else if (rest.startsWith('/')) {
    pathPart = rest;
  } else {
    throw new TypeError(`File URI must contain an absolute path: ${uri}`);
  }

  if (!pathPart.startsWith('/')) {
    throw new TypeError(`File URI must contain an absolute path: ${uri}`);
  }
  const decoded = pathPart.split('/').map(decodeUriPathSegment).join('/');
  return normalizeAndroidPath(decoded);
}

// ---------------------------------------------------------------------------
// Position / Range conversion (UTF-16)
// LSP positions are 0-based {line, character}; Crest/Mythic positions are
// 1-based {lineNumber, column} and ranges are flat
// {startLineNumber, startColumn, endLineNumber, endColumn}. Mythic columns
// count UTF-16 code units (see Mythic-Editor Position), which matches the
// LSP default `utf-16` position encoding, so conversion is exactly +/-1
// with no grapheme/code-point translation. Non-UTF-16 negotiated encodings
// would need line-text-aware conversion and are out of scope here.
// Invalid input is tolerated like the existing diagnostic converter:
// non-finite values fall back to the start of the document and fractional
// values are floored, negatives clamp to the first line/column.
// ---------------------------------------------------------------------------

function clampedInteger(value, fallback, minimum) {
  const number = Number(value);
  const integer = Number.isFinite(number) ? Math.floor(number) : fallback;
  return Math.max(minimum, integer);
}

export function lspPositionToCrestPosition(position) {
  return {
    lineNumber: clampedInteger(position?.line, 0, 0) + 1,
    column: clampedInteger(position?.character, 0, 0) + 1
  };
}

export function crestPositionToLspPosition(position) {
  return {
    line: clampedInteger(position?.lineNumber, 1, 1) - 1,
    character: clampedInteger(position?.column, 1, 1) - 1
  };
}

export const convertLspPosition = lspPositionToCrestPosition;
export const convertCrestPosition = crestPositionToLspPosition;

function compareCrestPositions(a, b) {
  return (a.lineNumber - b.lineNumber) || (a.column - b.column);
}

export function lspRangeToCrestRange(range) {
  const start = lspPositionToCrestPosition(range?.start);
  const end = lspPositionToCrestPosition(range?.end);
  const [first, second] = compareCrestPositions(start, end) <= 0 ? [start, end] : [end, start];
  return {
    startLineNumber: first.lineNumber,
    startColumn: first.column,
    endLineNumber: second.lineNumber,
    endColumn: second.column
  };
}

export function crestRangeToLspRange(range) {
  const start = crestPositionToLspPosition({
    lineNumber: range?.startLineNumber,
    column: range?.startColumn
  });
  const end = crestPositionToLspPosition({
    lineNumber: range?.endLineNumber,
    column: range?.endColumn
  });
  const reversed = end.line < start.line || (end.line === start.line && end.character < start.character);
  return reversed ? { start: end, end: start } : { start, end };
}

export const convertLspRange = lspRangeToCrestRange;
export const convertCrestRange = crestRangeToLspRange;

// ---------------------------------------------------------------------------
// Completion enum mapping
// LSP enum values are 1-based. Mythic CompletionItemKind is 0-based and has
// no EnumMember slot, so LSP EnumMember (19) maps to Mythic Enum (12) and
// unknown values fall back to Property on both sides, mirroring VS Code's
// typed-converter fallbacks in extHostTypeConverters.ts.
// ---------------------------------------------------------------------------

const MYTHIC_COMPLETION_PROPERTY = 9;
const LSP_COMPLETION_PROPERTY = 10;

const LSP_TO_MYTHIC_COMPLETION_ITEM_KIND = [
  MYTHIC_COMPLETION_PROPERTY, // 0: unused (LSP kinds start at 1)
  0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18,
  12, // 20 EnumMember -> Mythic Enum (Mythic has no EnumMember value)
  20, 21, 22, 23, 24
];

const MYTHIC_TO_LSP_COMPLETION_ITEM_KIND = [
  1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19,
  LSP_COMPLETION_PROPERTY, // 19: gap in Mythic's enum (would be EnumMember) -> Property fallback
  21, 22, 23, 24, 25
];

function integerKindOrNull(kind) {
  const number = Number(kind);
  return Number.isInteger(number) ? number : null;
}

export function lspCompletionItemKindToMythic(kind) {
  const value = integerKindOrNull(kind);
  if (value === null || value < 1 || value >= LSP_TO_MYTHIC_COMPLETION_ITEM_KIND.length) {
    return MYTHIC_COMPLETION_PROPERTY;
  }
  return LSP_TO_MYTHIC_COMPLETION_ITEM_KIND[value];
}

export function mythicCompletionItemKindToLsp(kind) {
  const value = integerKindOrNull(kind);
  if (value === null || value < 0 || value >= MYTHIC_TO_LSP_COMPLETION_ITEM_KIND.length) {
    return LSP_COMPLETION_PROPERTY;
  }
  return MYTHIC_TO_LSP_COMPLETION_ITEM_KIND[value];
}

export const convertLspCompletionItemKind = lspCompletionItemKindToMythic;
export const convertMythicCompletionItemKind = mythicCompletionItemKindToLsp;

export function lspCompletionTriggerKindToMythic(kind) {
  switch (integerKindOrNull(kind)) {
    case 2: return 1; // TriggerCharacter
    case 3: return 2; // TriggerForIncompleteCompletions
    case 1: return 0; // Invoked
    default: return 0;
  }
}

export function mythicCompletionTriggerKindToLsp(kind) {
  switch (integerKindOrNull(kind)) {
    case 1: return 2;
    case 2: return 3;
    case 0: return 1;
    default: return 1;
  }
}

export const convertLspCompletionTriggerKind = lspCompletionTriggerKindToMythic;
export const convertMythicCompletionTriggerKind = mythicCompletionTriggerKindToLsp;

function convertDiagnosticCode(code) {
  if (typeof code === 'string' || typeof code === 'number') return String(code);
  if (code && typeof code === 'object' && (typeof code.value === 'string' || typeof code.value === 'number')) {
    return String(code.value);
  }
  return '';
}

function convertDiagnosticTags(tags) {
  if (!Array.isArray(tags)) return undefined;
  const result = [];
  for (const tag of tags) {
    const value = integerKindOrNull(tag);
    if ((value === 1 || value === 2) && !result.includes(value)) result.push(value);
  }
  return result.length > 0 ? result : undefined;
}

function convertDiagnosticCodeDescription(codeDescription) {
  const href = codeDescription?.href;
  return typeof href === 'string' && href.length > 0 ? { href } : undefined;
}

function convertDiagnosticRelatedInformation(relatedInformation) {
  if (!Array.isArray(relatedInformation)) return undefined;
  const result = [];
  for (const item of relatedInformation) {
    const uri = item?.location?.uri;
    if (typeof uri !== 'string' || !item?.location?.range) continue;
    let crestUri;
    try {
      crestUri = fileUriToPath(uri);
    } catch {
      crestUri = uri;
    }
    result.push({
      uri: crestUri,
      range: lspRangeToCrestRange(item.location.range),
      message: String(item?.message || '')
    });
  }
  return result.length > 0 ? result : undefined;
}

export function convertLspDiagnostics(lspDiagnostics) {
  if (!Array.isArray(lspDiagnostics)) return [];
  return lspDiagnostics.map((d) => {
    const marker = {
      severity: fromLspSeverity(d?.severity),
      message: String(d?.message || ''),
      ...lspRangeToCrestRange(d?.range),
      source: d?.source ? String(d.source) : '',
      code: convertDiagnosticCode(d?.code)
    };
    const tags = convertDiagnosticTags(d?.tags);
    if (tags) marker.tags = tags;
    const codeDescription = convertDiagnosticCodeDescription(d?.codeDescription);
    if (codeDescription) marker.codeDescription = codeDescription;
    const relatedInformation = convertDiagnosticRelatedInformation(d?.relatedInformation);
    if (relatedInformation) marker.relatedInformation = relatedInformation;
    return marker;
  });
}

export function encodeLspMessage(payload) {
  const json = typeof payload === 'string' ? payload : JSON.stringify(payload);
  const bodyBytes = utf8Encoder.encode(json);
  return `Content-Length: ${bodyBytes.byteLength}\r\n\r\n${json}`;
}

export function createLspStreamParser(onMessage, onError) {
  let buffer = new Uint8Array(0);
  const headerDelimiter = new Uint8Array([13, 10, 13, 10]); // \r\n\r\n

  function findHeaderEnd(bytes) {
    for (let i = 0; i <= bytes.length - 4; i++) {
      if (
        bytes[i] === headerDelimiter[0] &&
        bytes[i + 1] === headerDelimiter[1] &&
        bytes[i + 2] === headerDelimiter[2] &&
        bytes[i + 3] === headerDelimiter[3]
      ) {
        return i;
      }
    }
    return -1;
  }

  return {
    push(chunkStr) {
      const chunk = utf8Encoder.encode(String(chunkStr));
      const combined = new Uint8Array(buffer.length + chunk.length);
      combined.set(buffer, 0);
      combined.set(chunk, buffer.length);
      buffer = combined;

      while (true) {
        const headerEnd = findHeaderEnd(buffer);
        if (headerEnd === -1) break;

        const headerText = utf8Decoder.decode(buffer.subarray(0, headerEnd));
        const match = /Content-Length:\s*(\d+)/i.exec(headerText);
        if (!match) {
          buffer = buffer.subarray(headerEnd + 4);
          if (onError) onError(new Error(`Missing Content-Length header: ${headerText}`));
          continue;
        }
        const contentLength = Number(match[1]);
        const bodyStart = headerEnd + 4;
        if (buffer.length < bodyStart + contentLength) {
          break;
        }
        const bodyBytes = buffer.subarray(bodyStart, bodyStart + contentLength);
        buffer = buffer.subarray(bodyStart + contentLength);
        try {
          const msg = JSON.parse(utf8Decoder.decode(bodyBytes));
          onMessage(msg);
        } catch (err) {
          if (onError) onError(err);
        }
      }
    },
    reset() {
      buffer = new Uint8Array(0);
    }
  };
}

export function createLspClient(processApi, processId, log = null) {
  let nextLspId = 1;
  let disposed = false;
  const pending = new Map();
  const notificationHandlers = new Map();
  const requestHandlers = new Map();

  function handleServerRequest(id, method, params) {
    let responded = false;
    const respond = (payload) => {
      if (responded) return;
      responded = true;
      if (disposed) return;
      try {
        const written = processApi.writeStdin(processId, encodeLspMessage(payload));
        if (written && typeof written.catch === 'function') {
          written.catch((err) => {
            if (log) log('warn', `Failed to send LSP response for '${method}': ${err?.message || err}`);
          });
        }
      } catch (err) {
        if (log) log('warn', `Failed to send LSP response for '${method}': ${err?.message || err}`);
      }
    };

    const handler = requestHandlers.get(method);
    if (typeof handler !== 'function') {
      respond({
        jsonrpc: '2.0',
        id,
        error: { code: -32601, message: `Method not found: ${String(method)}` }
      });
      return;
    }

    Promise.resolve()
      .then(() => handler(params))
      .then((result) => respond({ jsonrpc: '2.0', id, result: result ?? null }))
      .catch((err) => respond({
        jsonrpc: '2.0',
        id,
        error: {
          code: -32603,
          message: err?.message || (typeof err === 'string' ? err : 'Internal error')
        }
      }));
  }

  const parser = createLspStreamParser(
    (msg) => {
      const hasId = msg.id !== undefined && msg.id !== null;
      if (hasId && msg.method) {
        handleServerRequest(msg.id, msg.method, msg.params);
        return;
      }
      if (hasId) {
        const entry = pending.get(msg.id);
        if (!entry) return;
        pending.delete(msg.id);
        if (msg.error) {
          entry.reject(new Error(msg.error.message || 'LSP error'));
        } else {
          entry.resolve(msg.result);
        }
        return;
      }
      if (msg.method) {
        const handlers = notificationHandlers.get(msg.method);
        if (handlers) {
          for (const handler of handlers) {
            try {
              handler(msg.params);
            } catch (err) {
              if (log) log('error', `LSP notification handler error (${msg.method}): ${err?.message || err}`);
            }
          }
        }
      }
    },
    (err) => {
      if (log) log('warn', `LSP parse error: ${err?.message || err}`);
    }
  );

  const stdoutSub = processApi.onStdout((ev) => {
    if (ev && ev.processId === processId && typeof ev.data === 'string') {
      parser.push(ev.data);
    }
  });

  const exitSub = processApi.onExit((ev) => {
    if (ev && ev.processId === processId) {
      for (const entry of pending.values()) {
        entry.reject(new Error(`LSP process exited (${ev.exitCode})`));
      }
      pending.clear();
    }
  });

  return Object.freeze({
    sendRequest(method, params, token) {
      if (disposed) return Promise.reject(new Error('LSP client disposed'));
      const id = nextLspId++;
      return new Promise((resolve, reject) => {
        if (token && token.isCancellationRequested) {
          reject(new Error('Cancelled'));
          return;
        }
        let cancelSub = null;
        pending.set(id, {
          resolve: (res) => {
            if (cancelSub) cancelSub.dispose();
            resolve(res);
          },
          reject: (err) => {
            if (cancelSub) cancelSub.dispose();
            reject(err);
          }
        });
        if (token && typeof token.onCancellationRequested === 'function') {
          cancelSub = token.onCancellationRequested(() => {
            if (pending.has(id)) {
              pending.delete(id);
              processApi
                .writeStdin(
                  processId,
                  encodeLspMessage({ jsonrpc: '2.0', method: '$/cancelRequest', params: { id } })
                )
                .catch(() => {});
              reject(new Error('Cancelled'));
            }
          });
        }
        const frame = encodeLspMessage({ jsonrpc: '2.0', id, method, params });
        processApi.writeStdin(processId, frame).catch((err) => {
          if (pending.delete(id)) {
            if (cancelSub) cancelSub.dispose();
            reject(err);
          }
        });
      });
    },
    sendNotification(method, params) {
      if (disposed) return Promise.resolve();
      const frame = encodeLspMessage({ jsonrpc: '2.0', method, params });
      return processApi.writeStdin(processId, frame);
    },
    onNotification(method, handler) {
      let set = notificationHandlers.get(method);
      if (!set) {
        set = new Set();
        notificationHandlers.set(method, set);
      }
      set.add(handler);
      return {
        dispose() {
          set.delete(handler);
        }
      };
    },
    onRequest(method, handler) {
      if (typeof method !== 'string' || method.length === 0) {
        throw new TypeError('LSP request method must be a non-empty string');
      }
      if (typeof handler !== 'function') {
        throw new TypeError('LSP request handler must be a function');
      }
      requestHandlers.set(method, handler);
      let handlerDisposed = false;
      return {
        dispose() {
          if (handlerDisposed) return;
          handlerDisposed = true;
          if (requestHandlers.get(method) === handler) {
            requestHandlers.delete(method);
          }
        }
      };
    },
    dispose() {
      disposed = true;
      stdoutSub.dispose();
      exitSub.dispose();
      parser.reset();
      for (const entry of pending.values()) {
        entry.reject(new Error('LSP client disposed'));
      }
      pending.clear();
      notificationHandlers.clear();
      requestHandlers.clear();
    }
  });
}

export class ExtHostLsp {
  constructor(rpc) {
    this._rpc = rpc;
  }

  createApi(processApi) {
    const log = (level, message) => this._rpc.workerLog(level, message);
    return Object.freeze({
      encodeMessage: encodeLspMessage,
      createStreamParser: createLspStreamParser,
      convertDiagnostics: convertLspDiagnostics,
      pathToFileUri,
      fileUriToPath,
      normalizeAndroidPath,
      lspPositionToCrestPosition,
      crestPositionToLspPosition,
      lspRangeToCrestRange,
      crestRangeToLspRange,
      lspCompletionItemKindToMythic,
      mythicCompletionItemKindToLsp,
      lspCompletionTriggerKindToMythic,
      mythicCompletionTriggerKindToLsp,
      createClient(processId) {
        return createLspClient(processApi, processId, log);
      }
    });
  }
}
