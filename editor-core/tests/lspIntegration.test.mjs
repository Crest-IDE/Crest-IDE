import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { StringDecoder } from 'node:string_decoder';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const workerPath = path.resolve(__dirname, '../src/extensions/extension-worker.js');

function createWorkerHarness() {
  const workerSource = fs.readFileSync(workerPath, 'utf8');
  const outListeners = [];
  const selfObj = {
    onmessage: null,
    postMessage(raw) {
      for (const listener of outListeners) {
        listener(String(raw));
      }
    }
  };
  const fn = new Function('self', workerSource);
  fn(selfObj);

  return {
    sendToWorker(obj) {
      selfObj.onmessage({ data: JSON.stringify(obj) });
    },
    onWorkerMessage(listener) {
      outListeners.push(listener);
    }
  };
}

/**
 * Full-featured mock Content-Length JSON-RPC 2.0 LSP server script (Node).
 * Implements: initialize, initialized, textDocument/didOpen, textDocument/completion,
 * $/cancelRequest, shutdown, exit, and server-initiated requests after initialize.
 */
const MOCK_LSP_SERVER_SCRIPT = `
  let buf = Buffer.alloc(0);
  const lifecycleLog = [];
  const serverRequestResponses = [];
  const syncEvents = [];
  const openedDocs = new Map();
  let lastInitializeParams = null;
  let shutdownRequested = false;

  function send(obj) {
    const body = Buffer.from(JSON.stringify(obj), 'utf8');
    const header = Buffer.from('Content-Length: ' + body.length + '\\r\\n\\r\\n', 'ascii');
    process.stdout.write(Buffer.concat([header, body]));
  }

  function offsetOf(text, pos) {
    const lines = text.split('\\n');
    let offset = 0;
    for (let i = 0; i < pos.line; i++) offset += (lines[i] || '').length + 1;
    return offset + pos.character;
  }

  function applySyncChanges(text, changes) {
    let result = text;
    for (const change of changes || []) {
      if (!change.range) {
        result = change.text || '';
      } else {
        const start = offsetOf(result, change.range.start);
        const end = offsetOf(result, change.range.end);
        result = result.slice(0, start) + (change.text || '') + result.slice(end);
      }
    }
    return result;
  }

  process.stdin.on('data', (chunk) => {
    buf = Buffer.concat([buf, chunk]);
    while (true) {
      const idx = buf.indexOf('\\r\\n\\r\\n');
      if (idx === -1) break;
      const header = buf.subarray(0, idx).toString('ascii');
      const m = /Content-Length:\\s*(\\d+)/i.exec(header);
      const len = m ? Number(m[1]) : 0;
      if (buf.length < idx + 4 + len) break;
      const body = buf.subarray(idx + 4, idx + 4 + len).toString('utf8');
      buf = buf.subarray(idx + 4 + len);
      const msg = JSON.parse(body);

      if (!msg.method) {
        // Response to a server-initiated request. Record the exact id type
        // (including 0 and strings) so tests can assert the client preserves it
        // and replies exactly once per request.
        const record = { id: msg.id };
        if ('result' in msg) record.result = msg.result;
        if (msg.error) record.error = msg.error;
        serverRequestResponses.push(record);
        continue;
      }

      lifecycleLog.push(msg.method);

      if (msg.method === 'initialize') {
        lastInitializeParams = msg.params || null;
        const testMode = msg.params?.initializationOptions?.testMode;
        const respondInitialize = () => {
          if (testMode === 'fail-initialize') {
            send({ jsonrpc: '2.0', id: msg.id, error: { code: -32002, message: 'mock initialize failed' } });
            return;
          }
          const capabilities = { completionProvider: { triggerCharacters: ['.'] } };
          if (testMode !== 'no-position-encoding') {
            capabilities.positionEncoding = testMode === 'utf8' ? 'utf-8' : 'utf-16';
          }
          const syncModes = {
            'sync-full': { openClose: true, change: 1, save: true },
            'sync-full-save-text': { openClose: true, change: 1, save: { includeText: true } },
            'sync-full-save-false': { openClose: true, change: 1, save: false },
            'sync-incremental': { openClose: true, change: 2, save: true },
            'sync-none': { openClose: false, change: 0, save: false },
            'sync-invalid': { openClose: true, change: 3 },
            'sync-numeric': 1
          };
          if (testMode in syncModes) capabilities.textDocumentSync = syncModes[testMode];
          send({
            jsonrpc: '2.0',
            id: msg.id,
            result: { capabilities }
          });
          // Server-initiated requests: a known handler, an unknown method, a
          // failing handler, and a disposed handler (with falsy-but-valid id 0).
          send({ jsonrpc: '2.0', id: 9001, method: 'workspace/configuration', params: { items: [{ scopeUri: 'file:///ws/main.py', section: 'python' }] } });
          send({ jsonrpc: '2.0', id: 'srv-unknown', method: 'crest/unknownMethod', params: { probe: 'unknown' } });
          send({ jsonrpc: '2.0', id: 777, method: 'crest/failingMethod', params: { section: 'python' } });
          send({ jsonrpc: '2.0', id: 0, method: 'crest/disposedMethod', params: { probe: 'disposed' } });
        };
        if (testMode === 'delay-initialize') {
          setTimeout(respondInitialize, 80);
        } else {
          respondInitialize();
        }
      } else if (msg.method === 'initialized') {
        // notification, no response
      } else if (msg.method === 'textDocument/didOpen') {
        syncEvents.push({ method: msg.method, params: msg.params });
        const td = msg.params?.textDocument;
        if (td?.uri) {
          openedDocs.set(td.uri, td.text || '');
          if (td.uri.includes('diag')) {
            send({
              jsonrpc: '2.0',
              method: 'textDocument/publishDiagnostics',
              params: {
                uri: td.uri,
                diagnostics: [
                  {
                    range: { start: { line: 0, character: 4 }, end: { line: 0, character: 9 } },
                    severity: 1,
                    source: 'mock-lsp',
                    code: 'E001',
                    message: 'Mock syntax error'
                  },
                  {
                    range: { start: { line: 1, character: 0 }, end: { line: 1, character: 6 } },
                    severity: 2,
                    source: 'mock-lsp',
                    message: 'Mock warning'
                  }
                ]
              }
            });
          }
        }
      } else if (msg.method === 'textDocument/didChange') {
        syncEvents.push({ method: msg.method, params: msg.params });
        const td = msg.params?.textDocument;
        if (td?.uri) {
          openedDocs.set(td.uri, applySyncChanges(openedDocs.get(td.uri) || '', msg.params.contentChanges));
        }
      } else if (msg.method === 'textDocument/didSave') {
        syncEvents.push({ method: msg.method, params: msg.params });
      } else if (msg.method === 'textDocument/didClose') {
        syncEvents.push({ method: msg.method, params: msg.params });
        const td = msg.params?.textDocument;
        if (td?.uri) openedDocs.delete(td.uri);
      } else if (msg.method === 'completionItem/resolve') {
        send({
          jsonrpc: '2.0',
          id: msg.id,
          result: {
            ...(msg.params || {}),
            documentation: { kind: 'plaintext', value: String(msg.params?.label || '') + ': float' }
          }
        });
      } else if (msg.method === 'textDocument/completion') {
        const delayMs = msg.params?.delayMs || 0;
        const tag = msg.params?.tag || 'default';
        const uri = msg.params?.textDocument?.uri || '';
        const docText = openedDocs.get(uri) || '';
        const respond = () => {
          const pyrightItems = uri.includes('test_audit') ? [
            {
              label: 'sqrt',
              kind: 3,
              sortText: '1.sqrt',
              data: { uri: 'file:///ws/test_audit.py', position: { line: 1, character: 5 }, symbolLabel: 'sqrt' },
              textEdit: {
                range: { start: { line: 1, character: 5 }, end: { line: 1, character: 5 } },
                newText: 'sqrt'
              },
              additionalTextEdits: [
                {
                  range: { start: { line: 0, character: 0 }, end: { line: 0, character: 0 } },
                  newText: 'from math import sqrt\\n'
                }
              ]
            },
            {
              label: 'sin',
              kind: 3,
              sortText: '1.sin',
              data: { uri: 'file:///ws/test_audit.py', position: { line: 1, character: 5 }, symbolLabel: 'sin' }
            }
          ] : null;
          const payload = JSON.stringify({
            jsonrpc: '2.0',
            id: msg.id,
            result: {
              isIncomplete: false,
              items: pyrightItems || [
                { label: 'item_' + tag + '_✓_🚀_नमस्ते', kind: 2, detail: docText, lifecycle: lifecycleLog.slice(), serverRequestResponses: serverRequestResponses.slice(), initializeParams: lastInitializeParams, syncEvents: syncEvents.slice() }
              ]
            }
          });
          const b = Buffer.from(payload, 'utf8');
          const frame = Buffer.concat([Buffer.from('Content-Length: ' + b.length + '\\r\\n\\r\\n', 'ascii'), b]);
          if (msg.params?.splitChunks) {
            // Split right inside multi-byte UTF-8 and header to stress-test parser
            process.stdout.write(frame.subarray(0, 10));
            setTimeout(() => process.stdout.write(frame.subarray(10, 45)), 5);
            setTimeout(() => process.stdout.write(frame.subarray(45)), 10);
          } else {
            process.stdout.write(frame);
          }
        };
        if (delayMs > 0) {
          setTimeout(respond, delayMs);
        } else {
          respond();
        }
      } else if (msg.method === '$/cancelRequest') {
        process.stderr.write('cancelled:' + msg.params.id + '\\n');
      } else if (msg.method === 'shutdown') {
        shutdownRequested = true;
        send({ jsonrpc: '2.0', id: msg.id, result: null });
      } else if (msg.method === 'exit') {
        process.exit(shutdownRequested ? 0 : 1);
      }
    }
  });
`;

function createMockHost(harness) {
  const childProcesses = new Map(); // pid -> { extensionId, child }
  const registeredProviders = new Map(); // handle -> { extensionId, languageIds, triggerCharacters }
  const diagnosticsStore = new Map(); // owner -> Map<uri, markers>
  const responseWaiters = new Map(); // id -> { resolve, reject }
  const stderrLog = [];
  let nextPid = 1;

  harness.onWorkerMessage((raw) => {
    const msg = JSON.parse(raw);
    if (msg.__workerLog) return;

    if (msg.proxy === 'MainThreadProcess' && msg.method === 'spawn') {
      const pid = `p_${nextPid++}`;
      const child = spawn(process.execPath, ['-e', MOCK_LSP_SERVER_SCRIPT], { stdio: ['pipe', 'pipe', 'pipe'] });
      childProcesses.set(pid, { extensionId: msg.extensionId, child });
      const stdoutDecoder = new StringDecoder('utf8');
      const stderrDecoder = new StringDecoder('utf8');

      child.stdout.on('data', (d) => {
        const text = stdoutDecoder.write(d);
        if (!text) return;
        harness.sendToWorker({
          jsonrpc: '2.0',
          extensionId: msg.extensionId,
          proxy: 'ExtHostProcess',
          method: 'onStdout',
          params: { processId: pid, data: text }
        });
      });
      child.stderr.on('data', (d) => {
        const text = stderrDecoder.write(d);
        if (!text) return;
        stderrLog.push({ extensionId: msg.extensionId, pid, text });
        harness.sendToWorker({
          jsonrpc: '2.0',
          extensionId: msg.extensionId,
          proxy: 'ExtHostProcess',
          method: 'onStderr',
          params: { processId: pid, data: text }
        });
      });
      child.on('exit', (code) => {
        const remOut = stdoutDecoder.end();
        if (remOut) {
          harness.sendToWorker({
            jsonrpc: '2.0',
            extensionId: msg.extensionId,
            proxy: 'ExtHostProcess',
            method: 'onStdout',
            params: { processId: pid, data: remOut }
          });
        }
        childProcesses.delete(pid);
        harness.sendToWorker({
          jsonrpc: '2.0',
          extensionId: msg.extensionId,
          proxy: 'ExtHostProcess',
          method: 'onExit',
          params: { processId: pid, exitCode: code ?? 0 }
        });
      });
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: { processId: pid } });
      return;
    }

    if (msg.proxy === 'MainThreadProcess' && msg.method === 'writeStdin') {
      const entry = childProcesses.get(msg.params.processId);
      if (!entry || entry.extensionId !== msg.extensionId) {
        harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, error: { message: 'Unknown process' } });
        return;
      }
      entry.child.stdin.write(msg.params.data, 'utf8');
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadProcess' && msg.method === 'kill') {
      const entry = childProcesses.get(msg.params.processId);
      if (!entry || entry.extensionId !== msg.extensionId) {
        harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, error: { message: 'Unknown process' } });
        return;
      }
      entry.child.kill();
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadLanguageFeatures' && msg.method === 'registerCompletionsProvider') {
      registeredProviders.set(msg.params.handle, {
        extensionId: msg.extensionId,
        languageIds: msg.params.languageIds,
        triggerCharacters: msg.params.triggerCharacters
      });
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadLanguageFeatures' && msg.method === 'unregister') {
      const existing = registeredProviders.get(msg.params.handle);
      if (existing && existing.extensionId === msg.extensionId) {
        registeredProviders.delete(msg.params.handle);
      }
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadDiagnostics' && msg.method === 'changeMany') {
      const scopedOwner = `${msg.extensionId}:${msg.params.owner}`;
      let ownerMap = diagnosticsStore.get(scopedOwner);
      if (!ownerMap) {
        ownerMap = new Map();
        diagnosticsStore.set(scopedOwner, ownerMap);
      }
      for (const entry of msg.params.entries || []) {
        if (!entry.markers || entry.markers.length === 0) ownerMap.delete(entry.uri);
        else ownerMap.set(entry.uri, entry.markers);
      }
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadDiagnostics' && msg.method === 'clear') {
      const scopedOwner = `${msg.extensionId}:${msg.params.owner}`;
      diagnosticsStore.delete(scopedOwner);
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadWorkspace' && msg.method === 'getRootPath') {
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: '/ws' });
      return;
    }

    if (msg.proxy === 'MainThreadEditor' && msg.method === 'getActiveDocument') {
      harness.sendToWorker({
        jsonrpc: '2.0', id: msg.id,
        result: {
          filePath: '/ws/test_audit.py',
          languageId: 'python',
          lineCount: 2,
          length: 19,
          position: { lineNumber: 2, column: 6 },
          selection: { startLineNumber: 2, startColumn: 6, endLineNumber: 2, endColumn: 6 }
        }
      });
      return;
    }

    if (msg.proxy === 'MainThreadEditor' && msg.method === 'getText') {
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: 'import math\nmath.' });
      return;
    }

    if (msg.id && responseWaiters.has(msg.id)) {
      const { resolve, reject } = responseWaiters.get(msg.id);
      responseWaiters.delete(msg.id);
      if (msg.error) reject(new Error(msg.error.message));
      else resolve(msg.result);
    }
  });

  function callWorker(obj) {
    return new Promise((resolve, reject) => {
      responseWaiters.set(obj.id, { resolve, reject });
      harness.sendToWorker(obj);
    });
  }

  function deactivateExtension(extensionId) {
    // Mirror ExtensionSystemManager.onDeactivated process & provider cleanup
    for (const [pid, entry] of childProcesses.entries()) {
      if (entry.extensionId === extensionId) {
        entry.child.kill();
        childProcesses.delete(pid);
      }
    }
    for (const [handle, reg] of registeredProviders.entries()) {
      if (reg.extensionId === extensionId) {
        registeredProviders.delete(handle);
      }
    }
    harness.sendToWorker({
      jsonrpc: '2.0',
      id: `deact_${extensionId}`,
      extensionId,
      proxy: 'ExtHostLifecycle',
      method: 'deactivate'
    });
  }

  return {
    childProcesses,
    registeredProviders,
    diagnosticsStore,
    stderrLog,
    callWorker,
    deactivateExtension
  };
}

test('Full LSP lifecycle (initialize, initialized, didOpen, completion, shutdown, exit) with split UTF-8 chunks', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      let exitInfo = null;
      const exitSub = crest.process.onExit((ev) => {
        if (ev.processId === processId) exitInfo = ev;
      });

      await client.sendRequest('initialize', { processId: null, capabilities: {} });
      await client.sendNotification('initialized', {});

      const openSub = crest.editor.onDidOpen(async (ev) => {
        await client.sendNotification('textDocument/didOpen', {
          textDocument: { uri: ev.filePath, languageId: ev.languageId, version: 1, text: 'def greet(): pass' }
        });
      });

      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        triggerCharacters: ['.'],
        async provideCompletionItems(doc, token) {
          const lspRes = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: doc.position.lineNumber - 1, character: doc.position.column - 1 },
            tag: doc.context?.tag || 'default',
            delayMs: doc.context?.delayMs || 0,
            splitChunks: Boolean(doc.context?.splitChunks)
          }, token);
          return {
            suggestions: (lspRes.items || []).map(it => ({
              label: it.label,
              kind: it.kind,
              detail: it.detail,
              lifecycle: it.lifecycle
            }))
          };
        }
      });

      const cmdSub = crest.commands.registerCommand('mock.shutdownLsp', async () => {
        await client.sendRequest('shutdown', null);
        await client.sendNotification('exit');
      });

      context.subscriptions.push(cmdSub, compSub, openSub, exitSub, client);
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_lifecycle',
    extensionId: 'crest.lifecycle',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 't1', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.lifecycle')?.[0];
  assert.ok(handle >= 1);

  // Send didOpen
  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'crest.lifecycle',
    proxy: 'ExtHostEditor',
    method: 'onDidOpen',
    params: { filePath: '/ws/main.py', languageId: 'python' }
  });
  await new Promise((r) => setTimeout(r, 30));

  // Completion with split UTF-8 chunks
  const compRes = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_utf8',
    extensionId: 'crest.lifecycle',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: {
      handle,
      uri: '/ws/main.py',
      position: { lineNumber: 1, column: 5 },
      context: { tag: 'utf8', splitChunks: true }
    }
  });
  assert.equal(compRes.suggestions[0].label, 'item_utf8_✓_🚀_नमस्ते');
  assert.equal(compRes.suggestions[0].detail, 'def greet(): pass');
  assert.deepEqual(compRes.suggestions[0].lifecycle, [
    'initialize',
    'initialized',
    'textDocument/didOpen',
    'textDocument/completion'
  ]);

  // Shutdown + Exit
  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'crest.lifecycle',
    proxy: 'ExtHostCommands',
    method: 'execute',
    params: { commandId: 'mock.shutdownLsp' }
  });
  await new Promise((r) => setTimeout(r, 80));
  assert.equal(host.childProcesses.size, 0);

  host.deactivateExtension('crest.lifecycle');
  assert.equal(host.registeredProviders.size, 0);
});

test('Multiple simultaneous JSON-RPC requests resolve out-of-order without cross-talk', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.sendRequest('initialize', { processId: null, capabilities: {} });
      await client.sendNotification('initialized', {});
      const sub = crest.languages.registerCompletionProvider('*', {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 },
            tag: doc.context.tag,
            delayMs: doc.context.delayMs
          }, token);
          return { suggestions: res.items };
        }
      });
      context.subscriptions.push(sub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_concurrent',
    extensionId: 'crest.concurrent',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 't2', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.concurrent')?.[0];

  const delays = [80, 10, 60, 5, 40];
  const results = await Promise.all(
    delays.map((delayMs, idx) =>
      host.callWorker({
        jsonrpc: '2.0',
        id: `conc_${idx}`,
        extensionId: 'crest.concurrent',
        proxy: 'ExtHostLanguageFeatures',
        method: 'provideCompletionItems',
        params: {
          handle,
          uri: `/ws/file_${idx}.txt`,
          position: { lineNumber: 1, column: 1 },
          context: { tag: `req${idx}`, delayMs }
        }
      })
    )
  );

  results.forEach((res, idx) => {
    assert.equal(res.suggestions[0].label, `item_req${idx}_✓_🚀_नमस्ते`);
  });

  host.deactivateExtension('crest.concurrent');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Multi-extension process ownership isolation, cancellation, and deactivation cleanup', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const makeSource = (tag) => `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.sendRequest('initialize', { processId: null, capabilities: {} });
      await client.sendNotification('initialized', {});
      const sub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 },
            tag: '${tag}',
            delayMs: doc.context?.delayMs || 0
          }, token);
          return { suggestions: res.items };
        }
      });
      context.subscriptions.push(sub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_alpha',
    extensionId: 'ext.alpha',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: makeSource('alpha'), token: 'ta', hasNetwork: false }
  });
  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_beta',
    extensionId: 'ext.beta',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: makeSource('beta'), token: 'tb', hasNetwork: false }
  });

  assert.equal(host.childProcesses.size, 2);
  const alphaHandle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'ext.alpha')?.[0];
  const betaHandle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'ext.beta')?.[0];

  // Cancel slow request on alpha
  const slowPromise = host.callWorker({
    jsonrpc: '2.0',
    id: 'alpha_slow',
    extensionId: 'ext.alpha',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: {
      handle: alphaHandle,
      uri: '/ws/a.txt',
      position: { lineNumber: 1, column: 1 },
      context: { delayMs: 300 }
    }
  }).catch((err) => err);

  await new Promise((r) => setTimeout(r, 20));
  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'ext.alpha',
    proxy: 'ExtHostLanguageFeatures',
    method: 'cancelRequest',
    params: { requestId: 'alpha_slow' }
  });

  const cancelErr = await slowPromise;
  assert.match(cancelErr.message, /Cancelled/);
  await new Promise((r) => setTimeout(r, 30));
  assert.ok(host.stderrLog.some((e) => e.extensionId === 'ext.alpha' && e.text.includes('cancelled:')));

  // Deactivate alpha -> only alpha's process & provider are cleaned up; beta remains operational
  host.deactivateExtension('ext.alpha');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 1);
  assert.equal(host.registeredProviders.has(alphaHandle), false);
  assert.equal(host.registeredProviders.has(betaHandle), true);

  const betaRes = await host.callWorker({
    jsonrpc: '2.0',
    id: 'beta_ok',
    extensionId: 'ext.beta',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: {
      handle: betaHandle,
      uri: '/ws/b.txt',
      position: { lineNumber: 1, column: 1 }
    }
  });
  assert.equal(betaRes.suggestions[0].label, 'item_beta_✓_🚀_नमस्ते');

  host.deactivateExtension('ext.beta');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
  assert.equal(host.registeredProviders.size, 0);
});

test('Diagnostics pipeline (publishDiagnostics -> DiagnosticCollection -> MainThreadDiagnostics)', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      const collection = crest.languages.createDiagnosticCollection('mock-linter');

      const diagSub = client.onNotification('textDocument/publishDiagnostics', (params) => {
        if (params && params.uri) {
          collection.set(params.uri, crest.lsp.convertDiagnostics(params.diagnostics));
        }
      });

      await client.sendRequest('initialize', { processId: null, capabilities: {} });
      await client.sendNotification('initialized', {});

      const openSub = crest.editor.onDidOpen(async (ev) => {
        await client.sendNotification('textDocument/didOpen', {
          textDocument: { uri: ev.filePath, languageId: ev.languageId, version: 1, text: 'bad code' }
        });
      });

      context.subscriptions.push(collection, diagSub, openSub, client, {
        dispose: () => crest.process.kill(processId)
      });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_diag',
    extensionId: 'crest.diag-ext',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'td', hasNetwork: false }
  });

  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'crest.diag-ext',
    proxy: 'ExtHostEditor',
    method: 'onDidOpen',
    params: { filePath: 'file:///ws/diag_test.py', languageId: 'python' }
  });

  await new Promise((r) => setTimeout(r, 80));

  const ownerKey = [...host.diagnosticsStore.keys()].find((k) => k.startsWith('crest.diag-ext:mock-linter#'));
  assert.ok(ownerKey, 'DiagnosticCollection should register owner in MainThreadDiagnostics');
  const markers = host.diagnosticsStore.get(ownerKey).get('file:///ws/diag_test.py');
  assert.equal(markers.length, 2);
  assert.equal(markers[0].severity, 8); // Error
  assert.equal(markers[0].startLineNumber, 1);
  assert.equal(markers[0].startColumn, 5);
  assert.equal(markers[0].endColumn, 10);
  assert.equal(markers[0].message, 'Mock syntax error');
  assert.equal(markers[1].severity, 4); // Warning
  assert.equal(markers[1].startLineNumber, 2);

  // Deactivate extension -> collection.dispose() calls MainThreadDiagnostics.clear
  host.deactivateExtension('crest.diag-ext');
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(host.diagnosticsStore.size, 0);
  assert.equal(host.childProcesses.size, 0);
});

test('Server-initiated requests: preserved ids, success, unknown method, handler failure, disposed handler', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);

      const configSub = client.onRequest('workspace/configuration', async (params) => {
        await new Promise((r) => setTimeout(r, 1));
        return (params.items || []).map((item) => ({
          section: item.section,
          scopeUri: item.scopeUri,
          tabSize: 4
        }));
      });
      const failSub = client.onRequest('crest/failingMethod', async () => {
        await new Promise((r) => setTimeout(r, 1));
        throw new Error('config boom');
      });
      const disposedSub = client.onRequest('crest/disposedMethod', () => ({ shouldNot: 'happen' }));
      disposedSub.dispose();

      await client.sendRequest('initialize', { processId: null, capabilities: {} });
      await client.sendNotification('initialized', {});

      const openSub = crest.editor.onDidOpen(async (ev) => {
        await client.sendNotification('textDocument/didOpen', {
          textDocument: { uri: ev.filePath, languageId: ev.languageId, version: 1, text: 'x=1' }
        });
      });

      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 }
          }, token);
          return {
            suggestions: (res.items || []).map((it) => ({
              label: it.label,
              serverRequestResponses: it.serverRequestResponses
            }))
          };
        }
      });

      context.subscriptions.push(configSub, failSub, disposedSub, openSub, compSub, client, {
        dispose: () => crest.process.kill(processId)
      });
    };
  `;

  try {
    await host.callWorker({
      jsonrpc: '2.0',
      id: 'act_srvreq',
      extensionId: 'crest.server-requests',
      proxy: 'ExtHostLifecycle',
      method: 'activate',
      params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsr', hasNetwork: false }
    });
  } catch (err) {
    // Pre-fix the extension throws on client.onRequest after spawning the mock
    // server. Clean up that child so the red test fails fast instead of
    // leaving the test runner alive on a leaked pipe.
    host.deactivateExtension('crest.server-requests');
    throw err;
  }

  // Give the async server-request handlers time to reply before asking the
  // mock server to report the responses it recorded.
  await new Promise((r) => setTimeout(r, 80));

  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'crest.server-requests',
    proxy: 'ExtHostEditor',
    method: 'onDidOpen',
    params: { filePath: '/ws/main.py', languageId: 'python' }
  });
  await new Promise((r) => setTimeout(r, 30));

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.server-requests')?.[0];
  assert.ok(handle >= 1, 'completion provider should be registered');

  const compRes = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_srvreq',
    extensionId: 'crest.server-requests',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: {
      handle,
      uri: '/ws/main.py',
      position: { lineNumber: 1, column: 1 },
      context: {}
    }
  });

  const responses = compRes.suggestions?.[0]?.serverRequestResponses;
  assert.ok(Array.isArray(responses), `server should report recorded responses, got: ${JSON.stringify(responses)}`);

  const byId = new Map();
  for (const response of responses) {
    assert.equal(byId.has(response.id), false, `duplicate response for id ${String(response.id)}`);
    byId.set(response.id, response);
  }
  assert.equal(byId.size, 4, `expected 4 server-request responses, got: ${JSON.stringify(responses)}`);

  // Numeric id preserved + successful async handler result returned verbatim.
  assert.deepEqual(byId.get(9001), {
    id: 9001,
    result: [{ section: 'python', scopeUri: 'file:///ws/main.py', tabSize: 4 }]
  });

  // String id preserved + unknown method.
  const unknown = byId.get('srv-unknown');
  assert.equal(unknown.id, 'srv-unknown');
  assert.equal('result' in unknown, false);
  assert.equal(unknown.error.code, -32601);
  assert.match(unknown.error.message, /crest\/unknownMethod/);

  // Numeric id preserved + handler failure maps to -32603 with handler message.
  const failed = byId.get(777);
  assert.equal(failed.id, 777);
  assert.equal('result' in failed, false);
  assert.equal(failed.error.code, -32603);
  assert.match(failed.error.message, /config boom/);

  // Falsy-but-valid id 0 preserved; disposed handler behaves as unregistered.
  const disposed = byId.get(0);
  assert.equal(disposed.id, 0);
  assert.equal('result' in disposed, false);
  assert.equal(disposed.error.code, -32601);
  assert.match(disposed.error.message, /crest\/disposedMethod/);

  host.deactivateExtension('crest.server-requests');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed initialize: central params/capabilities, initialized ordering, repeated calls send one initialize', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      let earlyError = '';
      const firstPromise = client.initialize({
        rootPath: '/ws',
        clientInfo: { name: 'crest-test-client', version: '2.0' }
      });
      const stateDuringInit = client.initializationState;
      try {
        await client.sendRequest('textDocument/completion', {
          textDocument: { uri: 'file:///ws/main.py' },
          position: { line: 0, character: 0 }
        });
      } catch (err) {
        earlyError = err.message;
      }
      const firstCaps = await firstPromise;
      const secondCaps = await client.initialize({ rootPath: '/ignored-after-first' });
      const thirdCaps = await client.initialize();

      const openSub = crest.editor.onDidOpen(async (ev) => {
        await client.sendNotification('textDocument/didOpen', {
          textDocument: { uri: ev.filePath, languageId: ev.languageId, version: 1, text: 'x=1' }
        });
      });
      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 }
          }, token);
          const it = (res.items || [])[0] || {};
          return {
            suggestions: [{
              label: it.label,
              initializeParams: it.initializeParams,
              lifecycle: it.lifecycle,
              firstCaps,
              secondCaps,
              thirdCaps,
              earlyError,
              stateDuringInit,
              state: client.initializationState,
              encoding: client.positionEncoding,
              serverCaps: client.serverCapabilities,
              isInitialized: client.isInitialized
            }]
          };
        }
      });
      context.subscriptions.push(openSub, compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_managed_init',
    extensionId: 'crest.managed-init',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tmi', hasNetwork: false }
  });

  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'crest.managed-init',
    proxy: 'ExtHostEditor',
    method: 'onDidOpen',
    params: { filePath: '/ws/main.py', languageId: 'python' }
  });
  await new Promise((r) => setTimeout(r, 30));

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.managed-init')?.[0];
  const compRes = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_managed_init',
    extensionId: 'crest.managed-init',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/main.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = compRes.suggestions[0];

  assert.equal(item.stateDuringInit, 'initializing');
  assert.match(item.earlyError, /initializing/);

  const expectedCaps = {
    completionProvider: { triggerCharacters: ['.'] },
    positionEncoding: 'utf-16'
  };
  assert.deepEqual(item.firstCaps, expectedCaps);
  assert.deepEqual(item.secondCaps, expectedCaps, 'concurrent/repeated initialize returns cached capabilities');
  assert.deepEqual(item.thirdCaps, expectedCaps, 'post-success initialize returns cached capabilities');
  assert.deepEqual(item.serverCaps, expectedCaps);
  assert.equal(item.state, 'initialized');
  assert.equal(item.isInitialized, true);
  assert.equal(item.encoding, 'utf-16');

  const params = item.initializeParams;
  assert.equal(params.processId, null);
  assert.deepEqual(params.clientInfo, { name: 'crest-test-client', version: '2.0' });
  assert.equal(params.rootUri, 'file:///ws');
  assert.deepEqual(params.workspaceFolders, [{ uri: 'file:///ws', name: 'ws' }]);
  assert.deepEqual(params.capabilities.general.positionEncodings, ['utf-16']);
  assert.equal(params.capabilities.textDocument.synchronization.didSave, true);
  assert.equal(params.capabilities.textDocument.synchronization.willSave, false);
  assert.equal(params.capabilities.textDocument.completion.completionItem.snippetSupport, true);
  assert.equal(params.capabilities.textDocument.publishDiagnostics.relatedInformation, true);
  assert.deepEqual(params.capabilities.textDocument.publishDiagnostics.tagSupport.valueSet, [1, 2]);
  assert.equal(params.capabilities.workspace.configuration, undefined);
  assert.equal(params.capabilities.window?.workDoneProgress, undefined);

  const lifecycle = item.lifecycle;
  assert.equal(lifecycle.filter((m) => m === 'initialize').length, 1, 'exactly one initialize frame');
  assert.equal(lifecycle.filter((m) => m === 'initialized').length, 1, 'exactly one initialized notification');
  assert.ok(lifecycle.indexOf('initialize') < lifecycle.indexOf('initialized'));
  assert.ok(lifecycle.indexOf('initialized') < lifecycle.indexOf('textDocument/didOpen'));
  assert.equal(lifecycle.filter((m) => m === 'textDocument/completion').length, 1, 'early completion never reached the server');

  host.deactivateExtension('crest.managed-init');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed initialize: omitted server positionEncoding defaults to utf-16', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      const caps = await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'no-position-encoding' }
      });
      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems() {
          return {
            suggestions: [{
              label: 'default-encoding',
              caps,
              state: client.initializationState,
              encoding: client.positionEncoding
            }]
          };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_default_enc',
    extensionId: 'crest.default-enc',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tde', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.default-enc')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_default_enc',
    extensionId: 'crest.default-enc',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/main.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.equal(item.caps.positionEncoding, undefined);
  assert.equal(item.encoding, 'utf-16');
  assert.equal(item.state, 'initialized');

  host.deactivateExtension('crest.default-enc');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed initialize: server failure rejects, failed state blocks requests, retry succeeds', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      let firstError = '';
      let stateAfterFailure = '';
      let afterFailureError = '';
      try {
        await client.initialize({ initializationOptions: { testMode: 'fail-initialize' } });
      } catch (err) {
        firstError = err.message;
        stateAfterFailure = client.initializationState;
      }
      try {
        await client.sendRequest('textDocument/completion', {
          textDocument: { uri: 'file:///ws/main.py' },
          position: { line: 0, character: 0 }
        });
      } catch (err) {
        afterFailureError = err.message;
      }
      const retryCaps = await client.initialize({ rootPath: '/ws' });
      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems() {
          return {
            suggestions: [{
              label: 'init-failure-info',
              firstError,
              stateAfterFailure,
              afterFailureError,
              retryCaps,
              state: client.initializationState,
              encoding: client.positionEncoding
            }]
          };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_init_fail',
    extensionId: 'crest.init-fail',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tif', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.init-fail')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_init_fail',
    extensionId: 'crest.init-fail',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/main.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.match(item.firstError, /mock initialize failed/);
  assert.equal(item.stateAfterFailure, 'failed');
  assert.match(item.afterFailureError, /initialization failed/);
  assert.equal(item.retryCaps.positionEncoding, 'utf-16');
  assert.equal(item.state, 'initialized');
  assert.equal(item.encoding, 'utf-16');

  host.deactivateExtension('crest.init-fail');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed initialize: unsupported utf-8 server encoding is rejected, not stored', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      let utf8Error = '';
      let stateAfterUtf8 = '';
      let encodingAfterUtf8 = 'unset';
      try {
        await client.initialize({ initializationOptions: { testMode: 'utf8' } });
      } catch (err) {
        utf8Error = err.message;
        stateAfterUtf8 = client.initializationState;
        encodingAfterUtf8 = client.positionEncoding;
      }
      const retryCaps = await client.initialize({ rootPath: '/ws' });
      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems() {
          return {
            suggestions: [{
              label: 'utf8-info',
              utf8Error,
              stateAfterUtf8,
              encodingAfterUtf8,
              retryCaps,
              state: client.initializationState,
              encoding: client.positionEncoding
            }]
          };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_utf8',
    extensionId: 'crest.utf8-enc',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tutf8', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.utf8-enc')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_utf8',
    extensionId: 'crest.utf8-enc',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/main.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.match(item.utf8Error, /Unsupported LSP position encoding 'utf-8'/);
  assert.equal(item.stateAfterUtf8, 'failed');
  assert.equal(item.encodingAfterUtf8, null);
  assert.equal(item.retryCaps.positionEncoding, 'utf-16');
  assert.equal(item.state, 'initialized');
  assert.equal(item.encoding, 'utf-16');

  host.deactivateExtension('crest.utf8-enc');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed initialize: disposal during initialization rejects and leaves no initialized state', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      const pending = client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'delay-initialize' }
      });
      const stateDuring = client.initializationState;
      client.dispose();
      let disposeError = '';
      try {
        await pending;
      } catch (err) {
        disposeError = err.message;
      }
      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems() {
          return {
            suggestions: [{
              label: 'dispose-info',
              disposeError,
              stateDuring,
              state: client.initializationState,
              encoding: client.positionEncoding,
              serverCaps: client.serverCapabilities
            }]
          };
        }
      });
      context.subscriptions.push(compSub, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_init_dispose',
    extensionId: 'crest.init-dispose',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tid', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.init-dispose')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_init_dispose',
    extensionId: 'crest.init-dispose',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/main.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.equal(item.stateDuring, 'initializing');
  assert.match(item.disposeError, /disposed/);
  assert.equal(item.state, 'disposed');
  assert.equal(item.encoding, null);
  assert.equal(item.serverCaps, null);

  host.deactivateExtension('crest.init-dispose');
  await new Promise((r) => setTimeout(r, 120));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed sync (full): open/dup/change/save-includeText/close-once/change-after-close/reopen versions', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'sync-full-save-text' }
      });
      const uri = 'file:///ws/main.py';
      const path = '/ws/main.py';
      const results = {};
      results.open1 = await client.openDocument({ uri, languageId: 'python', text: 'x=1' });
      results.openDup = await client.openDocument({ path, languageId: 'python', text: 'ignored' });
      results.isOpen = client.isDocumentOpen(path);
      results.change1 = await client.changeDocument({ path, text: 'x=2' });
      results.change2 = await client.changeDocument({ uri, text: 'x=3' });
      try {
        await client.saveDocument({ path });
        results.saveNoTextError = '';
      } catch (err) {
        results.saveNoTextError = err.message;
      }
      results.save = await client.saveDocument({ path, text: 'x=3' });
      results.close1 = await client.closeDocument(path);
      results.closeDup = await client.closeDocument({ uri });
      try {
        await client.changeDocument({ path, text: 'x=4' });
        results.changeAfterCloseError = '';
      } catch (err) {
        results.changeAfterCloseError = err.message;
      }
      results.reopen = await client.openDocument({ path, languageId: 'python', text: 'y=1' });
      results.changeAfterReopen = await client.changeDocument({ path, text: 'y=2' });
      results.close2 = await client.closeDocument(path);

      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 }
          }, token);
          const it = (res.items || [])[0] || {};
          return { suggestions: [{ label: it.label, results, syncEvents: it.syncEvents, lifecycle: it.lifecycle }] };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_sync_full',
    extensionId: 'crest.sync-full',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsf', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.sync-full')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_sync_full',
    extensionId: 'crest.sync-full',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: 'file:///ws/main.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];

  assert.deepEqual(item.results, {
    open1: true,
    openDup: false,
    isOpen: true,
    change1: true,
    change2: true,
    saveNoTextError: item.results.saveNoTextError,
    save: true,
    close1: true,
    closeDup: false,
    changeAfterCloseError: item.results.changeAfterCloseError,
    reopen: true,
    changeAfterReopen: true,
    close2: true
  });
  assert.match(item.results.saveNoTextError, /includeText/);
  assert.match(item.results.changeAfterCloseError, /not open/);

  const events = item.syncEvents;
  assert.deepEqual(events.map((e) => e.method), [
    'textDocument/didOpen',
    'textDocument/didChange',
    'textDocument/didChange',
    'textDocument/didSave',
    'textDocument/didClose',
    'textDocument/didOpen',
    'textDocument/didChange',
    'textDocument/didClose'
  ]);
  assert.equal(events[0].params.textDocument.version, 1);
  assert.equal(events[0].params.textDocument.text, 'x=1');
  assert.deepEqual(events.slice(1, 3).map((e) => e.params.textDocument.version), [2, 3]);
  assert.deepEqual(events.slice(1, 3).map((e) => e.params.contentChanges), [[{ text: 'x=2' }], [{ text: 'x=3' }]]);
  assert.equal(events[3].params.text, 'x=3');
  assert.equal(events[3].params.textDocument.uri, 'file:///ws/main.py');
  assert.equal(events[5].params.textDocument.version, 1, 'reopen starts a fresh version sequence');
  assert.equal(events[6].params.textDocument.version, 2);

  host.deactivateExtension('crest.sync-full');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed sync (incremental): Crest ranges convert to LSP ranges, invalid change does not consume a version, save sends no text', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'sync-incremental' }
      });
      const path = '/ws/inc.py';
      const results = {};
      results.open = await client.openDocument({ path, languageId: 'python', text: 'hello world\\nsecond line' });
      results.change1 = await client.changeDocument({
        path,
        changes: [{ range: { startLineNumber: 1, startColumn: 7, endLineNumber: 1, endColumn: 12 }, text: 'there' }]
      });
      try {
        await client.changeDocument({ path, changes: [{ text: 'no-range' }] });
        results.invalidChangeError = '';
      } catch (err) {
        results.invalidChangeError = err.message;
      }
      results.change2 = await client.changeDocument({
        path,
        changes: [{ range: { startLineNumber: 2, startColumn: 12, endLineNumber: 2, endColumn: 12 }, newText: '!' }]
      });
      results.savePlain = await client.saveDocument({ path });
      results.saveWithArg = await client.saveDocument({ path, text: 'SHOULD_NOT_BE_SENT' });
      results.close = await client.closeDocument(path);

      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 }
          }, token);
          const it = (res.items || [])[0] || {};
          return { suggestions: [{ label: it.label, results, syncEvents: it.syncEvents }] };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_sync_inc',
    extensionId: 'crest.sync-inc',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsi', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.sync-inc')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_sync_inc',
    extensionId: 'crest.sync-inc',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/inc.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.equal(item.results.open, true);
  assert.equal(item.results.change1, true);
  assert.match(item.results.invalidChangeError, /range/);
  assert.equal(item.results.change2, true);
  assert.equal(item.results.savePlain, true);
  assert.equal(item.results.saveWithArg, true);
  assert.equal(item.results.close, true);

  const changes = item.syncEvents.filter((e) => e.method === 'textDocument/didChange');
  assert.deepEqual(changes.map((e) => e.params.textDocument.version), [2, 3], 'invalid change must not consume a version');
  assert.deepEqual(changes[0].params.contentChanges, [{
    range: { start: { line: 0, character: 6 }, end: { line: 0, character: 11 } },
    text: 'there'
  }]);
  assert.deepEqual(changes[1].params.contentChanges, [{
    range: { start: { line: 1, character: 11 }, end: { line: 1, character: 11 } },
    text: '!'
  }]);

  const saves = item.syncEvents.filter((e) => e.method === 'textDocument/didSave');
  assert.equal(saves.length, 2);
  for (const save of saves) assert.equal('text' in save.params, false);

  host.deactivateExtension('crest.sync-inc');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed sync (multiple documents): independent versions and close isolation', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'sync-full' }
      });
      await client.openDocument({ path: '/ws/a.py', languageId: 'python', text: 'a1' });
      await client.openDocument({ path: '/ws/b.py', languageId: 'python', text: 'b1' });
      await client.changeDocument({ path: '/ws/a.py', text: 'a2' });
      await client.changeDocument({ path: '/ws/b.py', text: 'b2' });
      await client.changeDocument({ path: '/ws/a.py', text: 'a3' });
      const closedA = await client.closeDocument('/ws/a.py');
      const changedB = await client.changeDocument({ path: '/ws/b.py', text: 'b3' });
      const closedB = await client.closeDocument('/ws/b.py');

      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 }
          }, token);
          const it = (res.items || [])[0] || {};
          return { suggestions: [{ label: it.label, closedA, changedB, closedB, syncEvents: it.syncEvents }] };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_sync_multi',
    extensionId: 'crest.sync-multi',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsm', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.sync-multi')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_sync_multi',
    extensionId: 'crest.sync-multi',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/a.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.equal(item.closedA, true);
  assert.equal(item.changedB, true);
  assert.equal(item.closedB, true);

  const forUri = (uri) => item.syncEvents.filter((e) => e.params.textDocument?.uri === uri);
  assert.deepEqual(forUri('file:///ws/a.py').map((e) => e.method), [
    'textDocument/didOpen', 'textDocument/didChange', 'textDocument/didChange', 'textDocument/didClose'
  ]);
  assert.deepEqual(forUri('file:///ws/a.py').slice(1, 3).map((e) => e.params.textDocument.version), [2, 3]);
  assert.deepEqual(forUri('file:///ws/b.py').map((e) => e.method), [
    'textDocument/didOpen', 'textDocument/didChange', 'textDocument/didChange', 'textDocument/didClose'
  ]);
  assert.deepEqual(forUri('file:///ws/b.py').slice(1, 3).map((e) => e.params.textDocument.version), [2, 3], 'closing A does not disturb B versions');

  host.deactivateExtension('crest.sync-multi');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed sync (none): no frames sent and changes are rejected as not open', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'sync-none' }
      });
      const openResult = await client.openDocument({ path: '/ws/none.py', languageId: 'python', text: 'x=1' });
      const isOpen = client.isDocumentOpen('/ws/none.py');
      let changeError = '';
      try {
        await client.changeDocument({ path: '/ws/none.py', text: 'x=2' });
      } catch (err) {
        changeError = err.message;
      }
      const closeResult = await client.closeDocument('/ws/none.py');

      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 }
          }, token);
          const it = (res.items || [])[0] || {};
          return { suggestions: [{ label: it.label, openResult, isOpen, changeError, closeResult, syncEvents: it.syncEvents }] };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_sync_none',
    extensionId: 'crest.sync-none',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsn', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.sync-none')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_sync_none',
    extensionId: 'crest.sync-none',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/none.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.equal(item.openResult, false);
  assert.equal(item.isOpen, false);
  assert.match(item.changeError, /not open/);
  assert.equal(item.closeResult, false);
  assert.deepEqual(item.syncEvents, []);

  host.deactivateExtension('crest.sync-none');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed sync (invalid kind): openDocument rejects unsupported synchronization', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'sync-invalid' }
      });
      let openError = '';
      try {
        await client.openDocument({ path: '/ws/invalid.py', languageId: 'python', text: 'x=1' });
      } catch (err) {
        openError = err.message;
      }
      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems() {
          return {
            suggestions: [{
              label: 'invalid-sync-info',
              openError,
              isOpen: client.isDocumentOpen('/ws/invalid.py')
            }]
          };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_sync_invalid',
    extensionId: 'crest.sync-invalid',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsi2', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.sync-invalid')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_sync_invalid',
    extensionId: 'crest.sync-invalid',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/invalid.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.match(item.openError, /Unsupported text document synchronization kind: 3/);
  assert.equal(item.isOpen, false);

  host.deactivateExtension('crest.sync-invalid');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Managed sync (disposal cleanup): dispose clears tracking and blocks further sync', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'sync-full' }
      });
      const opened = await client.openDocument({ path: '/ws/dispose.py', languageId: 'python', text: 'x=1' });
      const isOpenBefore = client.isDocumentOpen('/ws/dispose.py');
      client.dispose();
      const isOpenAfter = client.isDocumentOpen('/ws/dispose.py');
      const closeAfterDispose = await client.closeDocument('/ws/dispose.py');
      let openAfterDisposeError = '';
      try {
        await client.openDocument({ path: '/ws/dispose.py', languageId: 'python', text: 'x=2' });
      } catch (err) {
        openAfterDisposeError = err.message;
      }
      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems() {
          return {
            suggestions: [{
              label: 'dispose-sync-info',
              opened,
              isOpenBefore,
              isOpenAfter,
              closeAfterDispose,
              openAfterDisposeError
            }]
          };
        }
      });
      context.subscriptions.push(compSub, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_sync_dispose',
    extensionId: 'crest.sync-dispose',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsd', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.sync-dispose')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_sync_dispose',
    extensionId: 'crest.sync-dispose',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/dispose.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.equal(item.opened, true);
  assert.equal(item.isOpenBefore, true);
  assert.equal(item.isOpenAfter, false);
  assert.equal(item.closeAfterDispose, false);
  assert.match(item.openAfterDisposeError, /disposed/);

  host.deactivateExtension('crest.sync-dispose');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Legacy raw sync notifications still work and stay outside managed tracking', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.initialize({
        rootPath: '/ws',
        initializationOptions: { testMode: 'sync-full' }
      });
      await client.sendNotification('textDocument/didOpen', {
        textDocument: { uri: 'file:///ws/raw.py', languageId: 'python', version: 1, text: 'raw=1' }
      });
      await client.sendNotification('textDocument/didChange', {
        textDocument: { uri: 'file:///ws/raw.py', version: 2 },
        contentChanges: [{ text: 'raw=2' }]
      });
      await client.sendNotification('textDocument/didClose', {
        textDocument: { uri: 'file:///ws/raw.py' }
      });
      const managedIsOpen = client.isDocumentOpen('/ws/raw.py');
      let managedChangeError = '';
      try {
        await client.changeDocument({ path: '/ws/raw.py', text: 'managed=1' });
      } catch (err) {
        managedChangeError = err.message;
      }

      const compSub = crest.languages.registerCompletionProvider(['plaintext'], {
        async provideCompletionItems(doc, token) {
          const res = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: 0, character: 0 }
          }, token);
          const it = (res.items || [])[0] || {};
          return { suggestions: [{ label: it.label, managedIsOpen, managedChangeError, syncEvents: it.syncEvents }] };
        }
      });
      context.subscriptions.push(compSub, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_sync_raw',
    extensionId: 'crest.sync-raw',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: extSource, token: 'tsr2', hasNetwork: false }
  });

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.sync-raw')?.[0];
  const res = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_sync_raw',
    extensionId: 'crest.sync-raw',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: { handle, uri: '/ws/raw.py', position: { lineNumber: 1, column: 1 }, context: {} }
  });
  const item = res.suggestions[0];
  assert.equal(item.managedIsOpen, false, 'raw notifications do not create managed tracking (no duplicate managed frames)');
  assert.match(item.managedChangeError, /not open/);
  assert.deepEqual(item.syncEvents.map((e) => e.method), [
    'textDocument/didOpen', 'textDocument/didChange', 'textDocument/didClose'
  ]);
  assert.equal(item.syncEvents[0].params.textDocument.version, 1);
  assert.equal(item.syncEvents[1].params.textDocument.version, 2);
  assert.equal(item.syncEvents[1].params.contentChanges[0].text, 'raw=2');

  host.deactivateExtension('crest.sync-raw');
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(host.childProcesses.size, 0);
});

test('Pyright extension (packages/crest.python-pyright): realistic payload converts via crest.lsp and resolve round-trips data', async () => {
  const harness = createWorkerHarness();
  const host = createMockHost(harness);

  // Load the actual adapted extension source from the repo packages dir.
  const pyrightSource = fs.readFileSync(
    path.resolve(__dirname, '../../packages/crest.python-pyright/main.js'),
    'utf8'
  );

  await host.callWorker({
    jsonrpc: '2.0',
    id: 'act_pyright_pkg',
    extensionId: 'crest.python-pyright',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: { extensionPath: '/mock', main: 'index.js', source: pyrightSource, token: 'tpy', hasNetwork: false }
  });
  await new Promise((r) => setTimeout(r, 50));

  // Mirror the active document in the worker (pyright opens it via
  // getActiveDocument/getText at activation; this keeps the mirror authoritative).
  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'crest.python-pyright',
    proxy: 'ExtHostEditor',
    method: 'onDidOpen',
    params: { filePath: '/ws/test_audit.py', languageId: 'python', versionId: 1, text: 'import math\nmath.' }
  });
  await new Promise((r) => setTimeout(r, 30));

  const handle = [...host.registeredProviders.entries()].find(([, v]) => v.extensionId === 'crest.python-pyright')?.[0];
  assert.ok(handle >= 1, 'pyright completion provider should be registered');

  const compRes = await host.callWorker({
    jsonrpc: '2.0',
    id: 'comp_pyright_pkg',
    extensionId: 'crest.python-pyright',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: {
      handle,
      uri: '/ws/test_audit.py',
      position: { lineNumber: 2, column: 6 },
      context: { triggerKind: 1, triggerCharacter: '.' }
    }
  });

  const suggestions = compRes.suggestions;
  assert.equal(suggestions.length, 2);
  const sqrt = suggestions[0];
  assert.equal(sqrt.label, 'sqrt');
  assert.equal(sqrt.kind, 2, 'LSP Function(3) -> Mythic Function(2), not raw passthrough');
  assert.equal(sqrt.insertText, 'sqrt');
  assert.deepEqual(sqrt.range, {
    startLineNumber: 2, startColumn: 6, endLineNumber: 2, endColumn: 6
  }, 'textEdit range converted instead of dropped');
  assert.deepEqual(sqrt.additionalTextEdits, [{
    range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 },
    text: 'from math import sqrt\n'
  }], 'additionalTextEdits converted to Mythic {range, text} instead of dropped');
  assert.deepEqual(sqrt.data, {
    uri: 'file:///ws/test_audit.py',
    position: { line: 1, character: 5 },
    symbolLabel: 'sqrt'
  }, 'opaque resolve data preserved');

  const resolvedRes = await host.callWorker({
    jsonrpc: '2.0',
    id: 'resolve_pyright_pkg',
    extensionId: 'crest.python-pyright',
    proxy: 'ExtHostLanguageFeatures',
    method: 'resolveCompletionItem',
    params: { handle, item: sqrt }
  });
  assert.equal(resolvedRes.label, 'sqrt');
  assert.deepEqual(resolvedRes.documentation, { value: 'sqrt: float' }, 'resolve documentation (plaintext) converted');
  assert.deepEqual(resolvedRes.data, sqrt.data, 'data survives resolve round-trip');

  host.deactivateExtension('crest.python-pyright');
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(host.childProcesses.size, 0);
});
