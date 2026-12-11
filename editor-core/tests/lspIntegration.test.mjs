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
  const openedDocs = new Map();
  let shutdownRequested = false;

  function send(obj) {
    const body = Buffer.from(JSON.stringify(obj), 'utf8');
    const header = Buffer.from('Content-Length: ' + body.length + '\\r\\n\\r\\n', 'ascii');
    process.stdout.write(Buffer.concat([header, body]));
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
        send({
          jsonrpc: '2.0',
          id: msg.id,
          result: {
            capabilities: { completionProvider: { triggerCharacters: ['.'] } }
          }
        });
        // Server-initiated requests: a known handler, an unknown method, a
        // failing handler, and a disposed handler (with falsy-but-valid id 0).
        send({ jsonrpc: '2.0', id: 9001, method: 'workspace/configuration', params: { items: [{ scopeUri: 'file:///ws/main.py', section: 'python' }] } });
        send({ jsonrpc: '2.0', id: 'srv-unknown', method: 'crest/unknownMethod', params: { probe: 'unknown' } });
        send({ jsonrpc: '2.0', id: 777, method: 'crest/failingMethod', params: { section: 'python' } });
        send({ jsonrpc: '2.0', id: 0, method: 'crest/disposedMethod', params: { probe: 'disposed' } });
      } else if (msg.method === 'initialized') {
        // notification, no response
      } else if (msg.method === 'textDocument/didOpen') {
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
      } else if (msg.method === 'textDocument/completion') {
        const delayMs = msg.params?.delayMs || 0;
        const tag = msg.params?.tag || 'default';
        const uri = msg.params?.textDocument?.uri || '';
        const docText = openedDocs.get(uri) || '';
        const respond = () => {
          const payload = JSON.stringify({
            jsonrpc: '2.0',
            id: msg.id,
            result: {
              isIncomplete: false,
              items: [
                { label: 'item_' + tag + '_✓_🚀_नमस्ते', kind: 2, detail: docText, lifecycle: lifecycleLog.slice(), serverRequestResponses: serverRequestResponses.slice() }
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
