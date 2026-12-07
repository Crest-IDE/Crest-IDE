import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const workerPath = path.resolve(__dirname, '../src/extensions/extension-worker.js');

function createWorkerHarness() {
  const workerSource = fs.readFileSync(workerPath, 'utf8');
  const selfObj = {
    onmessage: null,
    postMessage(raw) {
      for (const listener of outListeners) {
        listener(String(raw));
      }
    }
  };
  const outListeners = [];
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

test('extension-worker LSP integration with mock Content-Length stdio server', async () => {
  const harness = createWorkerHarness();
  const childProcesses = new Map();
  let nextPid = 1;

  const mockServerScript = `
    const net = require('net');
    let buf = Buffer.alloc(0);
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
        if (msg.method === 'initialize') {
          send({ jsonrpc: '2.0', id: msg.id, result: { capabilities: { completionProvider: { triggerCharacters: ['.'] } } } });
        } else if (msg.method === 'textDocument/completion') {
          if (msg.params && msg.params.delayMs) {
            setTimeout(() => {
              send({ jsonrpc: '2.0', id: msg.id, result: { items: [{ label: 'delayedItem', kind: 6 }] } });
            }, msg.params.delayMs);
          } else {
            // Split response across two writes to test partial Content-Length chunk parsing
            const payload = JSON.stringify({
              jsonrpc: '2.0',
              id: msg.id,
              result: { isIncomplete: false, items: [{ label: 'mockLspItem_✓', kind: 2, detail: 'mock' }] }
            });
            const b = Buffer.from(payload, 'utf8');
            const frame = Buffer.concat([Buffer.from('Content-Length: ' + b.length + '\\r\\n\\r\\n', 'ascii'), b]);
            process.stdout.write(frame.subarray(0, 18));
            setTimeout(() => process.stdout.write(frame.subarray(18)), 10);
          }
        } else if (msg.method === '$/cancelRequest') {
          process.stderr.write('cancelled:' + msg.params.id + '\\n');
        }
      }
    });
  `;

  let registeredProviderHandle = null;
  let completionResponse = null;
  let cancelledInServer = false;
  let activeResolve = null;
  let completionResolve = null;

  const activatedPromise = new Promise((res) => { activeResolve = res; });
  const completionPromise = new Promise((res) => { completionResolve = res; });

  harness.onWorkerMessage((raw) => {
    const msg = JSON.parse(raw);
    if (msg.__workerLog) return;

    // Extension -> Host RPC requests
    if (msg.proxy === 'MainThreadProcess' && msg.method === 'spawn') {
      const pid = `p_${nextPid++}`;
      const child = spawn(process.execPath, ['-e', mockServerScript], { stdio: ['pipe', 'pipe', 'pipe'] });
      childProcesses.set(pid, child);
      child.stdout.on('data', (d) => {
        harness.sendToWorker({
          jsonrpc: '2.0',
          extensionId: msg.extensionId,
          proxy: 'ExtHostProcess',
          method: 'onStdout',
          params: { processId: pid, data: d.toString('utf8') }
        });
      });
      child.stderr.on('data', (d) => {
        const text = d.toString('utf8');
        if (text.includes('cancelled:')) cancelledInServer = true;
        harness.sendToWorker({
          jsonrpc: '2.0',
          extensionId: msg.extensionId,
          proxy: 'ExtHostProcess',
          method: 'onStderr',
          params: { processId: pid, data: text }
        });
      });
      child.on('exit', (code) => {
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
      const child = childProcesses.get(msg.params.processId);
      child.stdin.write(msg.params.data, 'utf8');
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadProcess' && msg.method === 'kill') {
      const child = childProcesses.get(msg.params.processId);
      if (child) child.kill();
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    if (msg.proxy === 'MainThreadLanguageFeatures' && msg.method === 'registerCompletionsProvider') {
      registeredProviderHandle = msg.params.handle;
      harness.sendToWorker({ jsonrpc: '2.0', id: msg.id, result: true });
      return;
    }

    // Worker responses to Host lifecycle / feature requests
    if (msg.id === 'act_1') {
      activeResolve();
    } else if (msg.id === 'comp_req_1') {
      completionResponse = msg.result;
      completionResolve();
    }
  });

  const extSource = `
    exports.activate = async function(context, crest) {
      const { processId } = await crest.process.spawn('node', []);
      const client = crest.lsp.createClient(processId);
      await client.sendRequest('initialize', { processId: null, capabilities: {} });
      await client.sendNotification('initialized', {});

      const disposable = crest.languages.registerCompletionProvider(['plaintext'], {
        triggerCharacters: ['.'],
        async provideCompletionItems(doc, token) {
          const lspRes = await client.sendRequest('textDocument/completion', {
            textDocument: { uri: doc.uri },
            position: { line: doc.position.lineNumber - 1, character: doc.position.column - 1 },
            delayMs: doc.uri.includes('slow') ? 300 : 0
          }, token);
          return {
            suggestions: (lspRes.items || []).map(it => ({
              label: it.label,
              kind: it.kind,
              detail: it.detail
            }))
          };
        }
      });

      context.subscriptions.push(disposable, client, { dispose: () => crest.process.kill(processId) });
    };
  `;

  harness.sendToWorker({
    jsonrpc: '2.0',
    id: 'act_1',
    extensionId: 'crest.mock-lsp',
    proxy: 'ExtHostLifecycle',
    method: 'activate',
    params: {
      extensionPath: '/mock',
      main: 'index.js',
      source: extSource,
      token: 'tok_1',
      hasNetwork: false
    }
  });

  await activatedPromise;
  assert.ok(registeredProviderHandle >= 1);

  // Trigger completion request
  harness.sendToWorker({
    jsonrpc: '2.0',
    id: 'comp_req_1',
    extensionId: 'crest.mock-lsp',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: {
      handle: registeredProviderHandle,
      uri: '/workspace/app.txt',
      position: { lineNumber: 1, column: 3 }
    }
  });

  await completionPromise;
  assert.equal(completionResponse.suggestions.length, 1);
  assert.equal(completionResponse.suggestions[0].label, 'mockLspItem_✓');

  // Trigger slow completion and cancel it
  harness.sendToWorker({
    jsonrpc: '2.0',
    id: 'comp_req_slow',
    extensionId: 'crest.mock-lsp',
    proxy: 'ExtHostLanguageFeatures',
    method: 'provideCompletionItems',
    params: {
      handle: registeredProviderHandle,
      uri: '/workspace/slow.txt',
      position: { lineNumber: 1, column: 1 }
    }
  });
  await new Promise((r) => setTimeout(r, 20));
  harness.sendToWorker({
    jsonrpc: '2.0',
    extensionId: 'crest.mock-lsp',
    proxy: 'ExtHostLanguageFeatures',
    method: 'cancelRequest',
    params: { requestId: 'comp_req_slow' }
  });
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(cancelledInServer, true);

  // Deactivate extension and ensure child process exits
  harness.sendToWorker({
    jsonrpc: '2.0',
    id: 'deact_1',
    extensionId: 'crest.mock-lsp',
    proxy: 'ExtHostLifecycle',
    method: 'deactivate'
  });
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(childProcesses.size, 0);
});
