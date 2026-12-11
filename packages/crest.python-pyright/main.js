exports.activate = async function(context, crest) {
  let processId = null;
  let client = null;
  let status = 'initializing';
  const docVersions = new Map();
  const diagnostics = crest.languages.createDiagnosticCollection('pyright');
  const disposables = [];

  function toUri(filePath) {
    if (!filePath) return '';
    return filePath.startsWith('file://') ? filePath : `file://${filePath}`;
  }

  async function openDocument(filePath, languageId) {
    if (!client || !filePath) return;
    if (languageId && languageId !== 'python' && !filePath.endsWith('.py')) return;
    const uri = toUri(filePath);
    if (docVersions.has(uri)) return;
    const text = await crest.editor.getText().catch(() => '');
    docVersions.set(uri, 1);
    await client.sendNotification('textDocument/didOpen', {
      textDocument: {
        uri,
        languageId: 'python',
        version: 1,
        text: text || ''
      }
    });
  }

  async function startServer() {
    status = 'starting';
    const bundledServer = context.extensionPath
      ? `${context.extensionPath.replace(/\/+$/, '')}/server/server.js`
      : '';
    const launchScript =
      'export PATH="/files/bin:${PREFIX:-/files}/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:$HOME/.local/bin:$HOME/.npm-global/bin:$PATH"; ' +
      'if [ -n "$1" ] && [ -f "$1" ] && command -v node >/dev/null 2>&1; then exec node "$1" --stdio; fi; ' +
      'if ! command -v pyright-langserver >/dev/null 2>&1; then exit 127; fi; ' +
      'exec pyright-langserver --stdio';

    let spawnRes;
    try {
      spawnRes = await crest.process.spawn('/bin/sh', ['-c', launchScript, 'sh', bundledServer]);
    } catch (err) {
      status = 'not-installed';
      crest.window.showMessage(
        'Pyright not found in Void Rootfs. Install with: npm i -g pyright (or pip install pyright)',
        'warn'
      );
      return false;
    }

    processId = spawnRes.processId;
    client = crest.lsp.createClient(processId);

    const stderrSub = crest.process.onStderr((ev) => {
      if (ev.processId === processId && ev.data) {
        console.log('[pyright][stderr]', ev.data.trim());
      }
    });

    const exitSub = crest.process.onExit((ev) => {
      if (ev.processId === processId) {
        status = `exited(${ev.exitCode})`;
        if (ev.exitCode === 127) {
          crest.window.showMessage(
            'pyright-langserver not found in Void Rootfs. Run: npm i -g pyright',
            'warn'
          );
        }
      }
    });

    const diagSub = client.onNotification('textDocument/publishDiagnostics', (params) => {
      if (!params || !params.uri) return;
      const converted = crest.lsp.convertDiagnostics(params.diagnostics);
      diagnostics.set(params.uri, converted);
    });

    disposables.push(stderrSub, exitSub, diagSub, client);

    const rootPath = await crest.workspace.getRootPath().catch(() => '');
    const rootUri = rootPath ? toUri(rootPath) : null;

    try {
      await client.sendRequest('initialize', {
        processId: null,
        rootUri,
        workspaceFolders: rootUri ? [{ uri: rootUri, name: 'workspace' }] : null,
        capabilities: {
          textDocument: {
            synchronization: {
              didSave: true,
              willSave: false,
              dynamicRegistration: false
            },
            completion: {
              completionItem: {
                snippetSupport: false,
                documentationFormat: ['plaintext', 'markdown']
              }
            },
            publishDiagnostics: {
              relatedInformation: false
            }
          }
        }
      });
      await client.sendNotification('initialized', {});
      status = 'ready';
    } catch (err) {
      status = 'not-installed';
      console.warn('[pyright] initialize failed:', err?.message || err);
      stopServer();
      return false;
    }

    const active = await crest.editor.getActiveDocument().catch(() => null);
    if (active && active.filePath) {
      await openDocument(active.filePath, active.languageId);
    }
    return true;
  }

  function stopServer() {
    const pid = processId;
    const activeClient = client;
    processId = null;
    client = null;
    docVersions.clear();
    diagnostics.clear();
    while (disposables.length > 0) {
      const d = disposables.pop();
      try { d.dispose(); } catch (_) {}
    }
    if (activeClient && pid) {
      activeClient.sendRequest('shutdown', null)
        .then(() => activeClient.sendNotification('exit'))
        .catch(() => {})
        .finally(() => crest.process.kill(pid).catch(() => {}));
    } else if (pid) {
      crest.process.kill(pid).catch(() => {});
    }
  }

  const openSub = crest.editor.onDidOpen(async (ev) => {
    await openDocument(ev.filePath, ev.languageId);
  });

  const changeSub = crest.editor.onDidChange(async (ev) => {
    if (!client || status !== 'ready' || !ev.filePath) return;
    if (!ev.filePath.endsWith('.py')) return;
    const uri = toUri(ev.filePath);
    if (!docVersions.has(uri)) {
      await openDocument(ev.filePath, 'python');
      return;
    }
    const nextVersion = (docVersions.get(uri) || 1) + 1;
    docVersions.set(uri, nextVersion);
    const text = await crest.editor.getText().catch(() => null);
    if (text === null) return;
    await client.sendNotification('textDocument/didChange', {
      textDocument: { uri, version: nextVersion },
      contentChanges: [{ text }]
    });
  });

  const saveSub = crest.editor.onDidSave(async (ev) => {
    if (!client || status !== 'ready' || !ev.filePath) return;
    if (!ev.filePath.endsWith('.py')) return;
    await client.sendNotification('textDocument/didSave', {
      textDocument: { uri: toUri(ev.filePath) }
    });
  });

  const compSub = crest.languages.registerCompletionProvider(['python'], {
    triggerCharacters: ['.', '['],
    async provideCompletionItems(doc, token) {
      if (!client || status !== 'ready') return null;
      const uri = toUri(doc.uri);
      if (!docVersions.has(uri)) {
        await openDocument(doc.uri, 'python');
      }
      const res = await client.sendRequest('textDocument/completion', {
        textDocument: { uri },
        position: {
          line: Math.max(0, (doc.position?.lineNumber || 1) - 1),
          character: Math.max(0, (doc.position?.column || 1) - 1)
        },
        context: doc.context ? {
          triggerKind: (doc.context.triggerKind || 0) + 1,
          triggerCharacter: doc.context.triggerCharacter
        } : undefined
      }, token);

      return crest.lsp.lspCompletionResultToMythic(res) || { suggestions: [], incomplete: false };
    },
    async resolveCompletionItem(item, token) {
      if (!client || status !== 'ready' || !item || item.data === undefined) return item;
      const label = typeof item.label === 'string' ? item.label : item.label?.label;
      if (!label) return item;
      const resolved = await client.sendRequest('completionItem/resolve', {
        label,
        data: item.data
      }, token);
      return crest.lsp.lspCompletionItemToMythic(resolved);
    }
  });

  const statusCmd = crest.commands.registerCommand('pyright.status', () => {
    crest.window.showMessage(`Pyright LSP: ${status} (docs=${docVersions.size})`);
  });

  const restartCmd = crest.commands.registerCommand('pyright.restart', async () => {
    stopServer();
    await startServer();
  });

  context.subscriptions.push(
    diagnostics,
    statusCmd,
    restartCmd,
    compSub,
    openSub,
    changeSub,
    saveSub,
    { dispose: () => stopServer() }
  );

  await startServer();
};
