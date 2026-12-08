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

export function convertLspDiagnostics(lspDiagnostics) {
  if (!Array.isArray(lspDiagnostics)) return [];
  return lspDiagnostics.map((d) => {
    const start = d?.range?.start || {};
    const end = d?.range?.end || {};
    const startLine = Math.max(1, (Number(start.line) || 0) + 1);
    const startCol = Math.max(1, (Number(start.character) || 0) + 1);
    const endLine = Math.max(startLine, (Number(end.line) || 0) + 1);
    const endCol = Math.max(1, (Number(end.character) || 0) + 1);
    return {
      severity: fromLspSeverity(d?.severity),
      message: String(d?.message || ''),
      startLineNumber: startLine,
      startColumn: startCol,
      endLineNumber: endLine,
      endColumn: endCol,
      source: d?.source ? String(d.source) : '',
      code: d?.code !== undefined && d?.code !== null ? String(d.code) : ''
    };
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

  const parser = createLspStreamParser(
    (msg) => {
      if (msg.id !== undefined && msg.id !== null && !msg.method) {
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
      createClient(processId) {
        return createLspClient(processApi, processId, log);
      }
    });
  }
}
