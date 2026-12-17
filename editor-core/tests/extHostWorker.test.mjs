import test from 'node:test';
import assert from 'node:assert/strict';

import { DisposableStore, CancellationTokenSource, toDisposable } from '../src/extensions/worker/cancellation.js';
import { RpcProtocol, createProxyIdentifier, MAIN_THREAD_PROXIES, EXT_HOST_PROXIES } from '../src/extensions/worker/rpcProtocol.js';
import { ExtHostCommands } from '../src/extensions/worker/extHostCommands.js';
import { ExtHostDocuments } from '../src/extensions/worker/extHostDocuments.js';
import { ExtHostEditor } from '../src/extensions/worker/extHostEditor.js';
import { ExtHostDiagnostics } from '../src/extensions/worker/extHostDiagnostics.js';
import { ExtHostLanguageFeatures } from '../src/extensions/worker/extHostLanguageFeatures.js';
import { loadExtensionModule } from '../src/extensions/worker/extHostLifecycle.js';

test('DisposableStore disposes in reverse order and auto-disposes late additions', () => {
  const order = [];
  const errors = [];
  const store = new DisposableStore((err) => errors.push(err.message));

  store.add(toDisposable(() => order.push('first')));
  store.add(toDisposable(() => { throw new Error('boom'); }));
  store.add(toDisposable(() => order.push('third')));

  store.dispose();
  assert.deepEqual(order, ['third', 'first']);
  assert.equal(errors.length, 1);
  assert.equal(errors[0], 'boom');
  assert.equal(store.isDisposed, true);

  let lateDisposed = false;
  store.add(toDisposable(() => { lateDisposed = true; }));
  assert.equal(lateDisposed, true);
});

test('CancellationTokenSource notifies existing and late listeners once', () => {
  const cts = new CancellationTokenSource();
  let calls = 0;
  cts.token.onCancellationRequested(() => { calls++; });
  assert.equal(cts.token.isCancellationRequested, false);

  cts.cancel();
  cts.cancel();
  assert.equal(cts.token.isCancellationRequested, true);
  assert.equal(calls, 1);

  let lateCalled = false;
  cts.token.onCancellationRequested(() => { lateCalled = true; });
  assert.equal(lateCalled, true);
});

test('RpcProtocol getProxy sends JSON-RPC with authToken and resolves responses', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const proxy = rpc.getProxy(MAIN_THREAD_PROXIES.Window, 'ext.a', 'secret-token');

  const promise = proxy.showMessage({ message: 'hello', level: 'info' });
  assert.equal(sent.length, 1);
  assert.equal(sent[0].proxy, 'MainThreadWindow');
  assert.equal(sent[0].method, 'showMessage');
  assert.equal(sent[0].extensionId, 'ext.a');
  assert.equal(sent[0].token, 'secret-token');
  assert.deepEqual(sent[0].params, { message: 'hello', level: 'info' });

  rpc.handleRawMessage(JSON.stringify({ jsonrpc: '2.0', id: sent[0].id, result: { ok: true } }));
  assert.deepEqual(await promise, { ok: true });
});

test('RpcProtocol dispatches to registered local proxy and rejects unknown methods', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const customProxy = createProxyIdentifier('ExtHostCustom');
  const received = [];

  rpc.set(customProxy, {
    async ping(msg) {
      received.push(msg.params);
      rpc.sendResponse(msg.id, { pong: true });
    }
  });

  rpc.handleRawMessage(JSON.stringify({
    jsonrpc: '2.0',
    id: 'r1',
    extensionId: 'ext.a',
    proxy: 'ExtHostCustom',
    method: 'ping',
    params: { n: 42 }
  }));

  await new Promise((r) => setTimeout(r, 10));
  assert.deepEqual(received, [{ n: 42 }]);
  assert.deepEqual(sent[0], { jsonrpc: '2.0', id: 'r1', result: { pong: true } });

  rpc.handleRawMessage(JSON.stringify({
    jsonrpc: '2.0',
    id: 'r2',
    extensionId: 'ext.a',
    proxy: 'ExtHostCustom',
    method: 'missingMethod'
  }));

  await new Promise((r) => setTimeout(r, 10));
  assert.equal(sent[1].id, 'r2');
  assert.match(sent[1].error.message, /No handler for ExtHostCustom\.missingMethod/);
});

test('ExtHostCommands isolates command ownership and cleans up on disposeForExtension', async () => {
  const rpc = new RpcProtocol(() => {});
  const commands = new ExtHostCommands(rpc);
  rpc.set(EXT_HOST_PROXIES.Commands, commands);

  const apiA = commands.createApi('ext.a', 't1');
  const apiB = commands.createApi('ext.b', 't2');

  let ran = 0;
  apiA.registerCommand('demo.run', () => { ran++; });
  assert.throws(() => apiB.registerCommand('demo.run', () => {}), /already registered by 'ext\.a'/);

  await commands.execute({ params: { commandId: 'demo.run' } });
  assert.equal(ran, 1);

  commands.disposeForExtension('ext.a');
  // Now ext.b can register the command after ext.a is disposed.
  apiB.registerCommand('demo.run', () => { ran += 10; });
  await commands.execute({ params: { commandId: 'demo.run' } });
  assert.equal(ran, 11);
});

test('loadExtensionModule shadows network globals unless hasNetwork is true', async () => {
  const probeSource = `
    module.exports.activate = () => ({
      hasSelf: typeof self !== 'undefined',
      hasFetch: typeof fetch !== 'undefined',
      hasWebSocket: typeof WebSocket !== 'undefined'
    });
  `;

  const sandboxed = await loadExtensionModule('/tmp', 'index.js', probeSource, false);
  sandboxed.factory(sandboxed.module, sandboxed.module.exports, {});
  const resSandboxed = sandboxed.module.exports.activate();
  assert.equal(resSandboxed.hasSelf, false);
  assert.equal(resSandboxed.hasFetch, false);
  assert.equal(resSandboxed.hasWebSocket, false);

  const networked = await loadExtensionModule('/tmp', 'index.js', probeSource, true);
  networked.factory(networked.module, networked.module.exports, {});
  const resNetworked = networked.module.exports.activate();
  assert.equal(resNetworked.hasSelf, false);
  assert.equal(resNetworked.hasFetch, typeof globalThis.fetch !== 'undefined');
});

test('RpcProtocol processes batched JSON-RPC arrays in order', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const calls = [];
  rpc.set(EXT_HOST_PROXIES.Commands, {
    async execute(msg) {
      calls.push(msg.params.commandId);
    }
  });

  const batch = JSON.stringify([
    JSON.stringify({ jsonrpc: '2.0', id: '1', extensionId: 'ext.a', proxy: 'ExtHostCommands', method: 'execute', params: { commandId: 'cmd.one' } }),
    JSON.stringify({ jsonrpc: '2.0', id: '2', extensionId: 'ext.a', proxy: 'ExtHostCommands', method: 'execute', params: { commandId: 'cmd.two' } })
  ]);
  rpc.handleRawMessage(batch);

  await new Promise((r) => setTimeout(r, 20));
  assert.deepEqual(calls, ['cmd.one', 'cmd.two']);
});

test('ExtHostDocuments mirrors document content for 0ms editor.getText() and getLine()', async () => {
  let rpcCalls = 0;
  const rpc = new RpcProtocol(() => { rpcCalls++; });
  const documents = new ExtHostDocuments();
  const editor = new ExtHostEditor(rpc, documents);
  const api = editor.createApi('ext.a', 'tok');

  await editor.onDidOpen({
    extensionId: 'ext.a',
    params: {
      filePath: '/ws/main.py',
      languageId: 'python',
      versionId: 1,
      text: 'def hello():\n    return 42\n'
    }
  });

  assert.equal(await api.getText(), 'def hello():\n    return 42\n');
  assert.deepEqual(await api.getLine(2), { lineNumber: 2, text: '    return 42' });
  assert.equal(rpcCalls, 0);

  await editor.onDidChange({
    extensionId: 'ext.a',
    params: {
      filePath: '/ws/main.py',
      versionId: 2,
      text: 'def hello():\n    return 99\n'
    }
  });

  assert.equal(await api.getText(), 'def hello():\n    return 99\n');
  assert.deepEqual(await api.getLine(2), { lineNumber: 2, text: '    return 99' });
  assert.equal(rpcCalls, 0);
});

test('ExtHostLanguageFeatures supports Hover, Definition, and DocumentFormatting adapters (1:1 VS Code pattern)', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const documents = new ExtHostDocuments();
  const diagnostics = new ExtHostDiagnostics(rpc);
  const features = new ExtHostLanguageFeatures(rpc, diagnostics, documents);
  rpc.set(EXT_HOST_PROXIES.LanguageFeatures, features);

  documents.onDidOpen({
    filePath: '/ws/app.py',
    languageId: 'python',
    versionId: 1,
    text: 'x=1\n'
  });

  const api = features.createApi('ext.lang', 'tok');

  const hoverDisp = api.registerHoverProvider(['python'], {
    provideHover(ctx) {
      assert.equal(ctx.document.getText(), 'x=1\n');
      return { contents: ['int x'] };
    }
  });
  const defDisp = api.registerDefinitionProvider('python', {
    provideDefinition() {
      return { uri: '/ws/app.py', range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 2 } };
    }
  });
  const fmtDisp = api.registerDocumentFormattingEditProvider('python', {
    provideDocumentFormattingEdits(ctx, options) {
      assert.equal(ctx.document.getText(), 'x=1\n');
      assert.equal(options.tabSize, 4);
      return [{ range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 }, newText: 'x = 1' }];
    }
  });

  // Verify MainThread registration RPCs were sent
  assert.equal(sent[0].method, 'registerHoverProvider');
  assert.equal(sent[1].method, 'registerDefinitionProvider');
  assert.equal(sent[2].method, 'registerDocumentFormattingProvider');

  const hoverHandle = sent[0].params.handle;
  const defHandle = sent[1].params.handle;
  const fmtHandle = sent[2].params.handle;

  await features.provideHover({ id: 'h1', extensionId: 'ext.lang', params: { handle: hoverHandle, uri: '/ws/app.py', position: { lineNumber: 1, column: 1 } } });
  await features.provideDefinition({ id: 'd1', extensionId: 'ext.lang', params: { handle: defHandle, uri: '/ws/app.py', position: { lineNumber: 1, column: 1 } } });
  await features.provideDocumentFormattingEdits({ id: 'f1', extensionId: 'ext.lang', params: { handle: fmtHandle, uri: '/ws/app.py', options: { tabSize: 4, insertSpaces: true } } });

  const hoverResp = sent.find((m) => m.id === 'h1');
  const defResp = sent.find((m) => m.id === 'd1');
  const fmtResp = sent.find((m) => m.id === 'f1');

  assert.deepEqual(hoverResp.result, { contents: [{ value: 'int x' }], range: null });
  assert.equal(defResp.result[0].targetUri, '/ws/app.py');
  assert.deepEqual(fmtResp.result, [{ range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 }, text: 'x = 1' }]);

  hoverDisp.dispose();
  defDisp.dispose();
  fmtDisp.dispose();
});

test('ExtHostCommands replies with callback results, args, and errors', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const commands = new ExtHostCommands(rpc);
  rpc.set(EXT_HOST_PROXIES.Commands, commands);
  const api = commands.createApi('ext.a', 'tok');

  api.registerCommand('demo.echo', (args) => ({ echoed: args?.value ?? null }));
  api.registerCommand('demo.boom', () => { throw new Error('kaboom'); });
  api.registerCommand('demo.async', async (args) => args.n * 2);
  await new Promise((r) => setTimeout(r, 10));

  await commands.execute({ id: 'e1', params: { commandId: 'demo.echo', args: { value: 42 } } });
  await commands.execute({ id: 'e2', params: { commandId: 'demo.async', args: { n: 21 } } });
  await commands.execute({ id: 'e3', params: { commandId: 'demo.boom' } });
  await commands.execute({ id: 'e4', params: { commandId: 'demo.missing' } });
  await commands.execute({ id: 'e5', params: {} });

  const byId = (id) => sent.find((m) => m.id === id);
  assert.deepEqual(byId('e1').result, { echoed: 42 });
  assert.equal(byId('e2').result, 42);
  assert.match(byId('e3').error.message, /kaboom/);
  assert.match(byId('e4').error.message, /No command 'demo\.missing' is registered/);
  assert.match(byId('e5').error.message, /Missing 'commandId'/);
  // Every execute must settle the caller's pending request (no hangs).
  for (const id of ['e1', 'e2', 'e3', 'e4', 'e5']) {
    assert.ok(byId(id).id === id, `request ${id} did not receive a response`);
  }
});

test('ExtHostCommands reports register/unregister to the main thread and cleans up on dispose', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const commands = new ExtHostCommands(rpc);
  const api = commands.createApi('ext.a', 'tok');
  const flush = () => new Promise((r) => setTimeout(r, 10));

  const disp = api.registerCommand('demo.dispose', () => {});
  await flush();
  assert.equal(sent[0].method, 'register');
  assert.equal(sent[0].params.commandId, 'demo.dispose');
  assert.equal(commands.hasCallback('demo.dispose'), true);

  disp.dispose();
  disp.dispose();
  await flush();
  const unregisters = sent.filter((m) => m.method === 'unregister');
  assert.equal(unregisters.length, 1, 'dispose must be idempotent');
  assert.equal(commands.hasCallback('demo.dispose'), false);
});

test('ExtHostCommands drops a local registration the main thread rejects', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => {
    const msg = JSON.parse(raw);
    sent.push(msg);
    if (msg.method === 'register') {
      rpc.handleRawMessage(JSON.stringify({
        jsonrpc: '2.0',
        id: msg.id,
        error: { message: 'Command \'demo.taken\' is already registered by \'ext.other\'' }
      }));
    }
  });
  const commands = new ExtHostCommands(rpc);
  const api = commands.createApi('ext.a', 'tok');

  api.registerCommand('demo.taken', () => {});
  await new Promise((r) => setTimeout(r, 20));

  assert.equal(commands.hasCallback('demo.taken'), false, 'rejected command must not stay invokable');
});
