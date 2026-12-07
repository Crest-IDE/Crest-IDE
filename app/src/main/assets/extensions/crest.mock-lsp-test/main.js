exports.activate = async function(context, crest) {
  const SERVER_PATH = '/files/extensions/crest.mock-lsp-test/mock-lsp-server.sh';
  let status = 'starting';
  let openedCount = 0;
  let completionCount = 0;

  const { processId } = await crest.process.spawn('/bin/sh', [SERVER_PATH]);
  const client = crest.lsp.createClient(processId);

  const stderrSub = crest.process.onStderr((ev) => {
    if (ev.processId === processId && ev.data) {
      console.log('[crest.mock-lsp-test][stderr]', ev.data.trim());
    }
  });

  const exitSub = crest.process.onExit((ev) => {
    if (ev.processId === processId) {
      status = `exited(${ev.exitCode})`;
      console.log('[crest.mock-lsp-test] process exited:', ev.exitCode);
    }
  });

  await client.sendRequest('initialize', {
    processId: null,
    rootUri: null,
    capabilities: {
      textDocument: {
        completion: {
          completionItem: { snippetSupport: false }
        }
      }
    }
  });
  await client.sendNotification('initialized', {});
  status = 'ready';

  const openedUris = new Set();

  async function sendDidOpen(filePath, languageId, text) {
    if (!filePath) return;
    const uri = filePath.startsWith('file://') ? filePath : `file://${filePath}`;
    if (openedUris.has(uri)) return;
    openedUris.add(uri);
    openedCount++;
    await client.sendNotification('textDocument/didOpen', {
      textDocument: {
        uri,
        languageId: languageId || 'plaintext',
        version: 1,
        text: text || ''
      }
    });
  }

  // Handle already-open document at activation time
  try {
    const activeDoc = await crest.editor.getActiveDocument();
    if (activeDoc && activeDoc.filePath) {
      const text = await crest.editor.getText();
      await sendDidOpen(activeDoc.filePath, activeDoc.languageId, text);
    }
  } catch (_) {}

  const openSub = crest.editor.onDidOpen(async (ev) => {
    try {
      const text = await crest.editor.getText();
      await sendDidOpen(ev.filePath, ev.languageId, text);
    } catch (_) {
      await sendDidOpen(ev.filePath, ev.languageId, '');
    }
  });

  const compSub = crest.languages.registerCompletionProvider('*', {
    triggerCharacters: ['.'],
    async provideCompletionItems(doc, token) {
      completionCount++;
      const uri = doc.uri && doc.uri.startsWith('file://')
        ? doc.uri
        : `file://${doc.uri || '/untitled'}`;
      const lspResult = await client.sendRequest('textDocument/completion', {
        textDocument: { uri },
        position: {
          line: Math.max(0, (doc.position?.lineNumber || 1) - 1),
          character: Math.max(0, (doc.position?.column || 1) - 1)
        }
      }, token);

      const items = Array.isArray(lspResult)
        ? lspResult
        : Array.isArray(lspResult?.items)
          ? lspResult.items
          : [];

      return {
        incomplete: Boolean(lspResult?.isIncomplete),
        suggestions: items.map((it) => ({
          label: it.label,
          kind: it.kind,
          detail: it.detail,
          insertText: it.insertText || it.label
        }))
      };
    }
  });

  const cmdSub = crest.commands.registerCommand('mockLsp.status', () => {
    crest.window.showMessage(
      `Mock LSP: ${status} | pid=${processId.slice(0, 8)} | didOpen=${openedCount} | completions=${completionCount}`
    );
  });

  context.subscriptions.push(
    cmdSub,
    compSub,
    openSub,
    stderrSub,
    exitSub,
    client,
    {
      dispose() {
        client.sendRequest('shutdown', null)
          .then(() => client.sendNotification('exit'))
          .catch(() => {})
          .finally(() => crest.process.kill(processId).catch(() => {}));
      }
    }
  );
};
