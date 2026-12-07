# Crest-IDE Universal LSP Extension Guide

This guide covers:
1. Running the bundled device-level **Mock LSP** end-to-end test (`crest.mock-lsp-test`).
2. Installing and launching a **real language server** inside Void Rootfs via a Crest extension.

---

## 1. Device-Level Mock LSP Verification

Crest-IDE bundles a language-agnostic mock LSP extension at:
- `app/src/main/assets/extensions/crest.mock-lsp-test/extension.json`
- `app/src/main/assets/extensions/crest.mock-lsp-test/main.js`
- `app/src/main/assets/extensions/crest.mock-lsp-test/mock-lsp-server.sh`

On startup (`ExtensionSystemManager.initialize(seedDemoIfEmpty = true)`), it is copied to `filesDir/extensions/crest.mock-lsp-test/` (which is bind-mounted at `/files/extensions/crest.mock-lsp-test/` inside Void Rootfs).

### Steps on Android Device
1. Build and install Crest-IDE (with `editor-core` built via `cd editor-core && npm install && npm run build`).
2. Ensure Void Rootfs is installed in Crest-IDE.
3. Open any file in Mythic Editor and type `.` or trigger completion (`Ctrl+Space`).
4. Verify Mythic Editor shows:
   - `crestMockCompletion`
   - `crestLspConnected`
   - `crestVoidRootfsOk`
5. Open **Extensions** and toggle **Crest Mock LSP Test** **OFF**, then verify process cleanup.

### Capturing Logs via `adb logcat`
```bash
adb logcat -s ExtHost:D ExtProcessRpc:D LangFeaturesRpc:D MythicBridge:D ExtWorker:D chromium:I
```
Expected log sequence:
1. `ExtHost`: `Activating extension 'crest.mock-lsp-test'`
2. `ExtProcessRpc`: `Spawned process '/bin/sh'`
3. `LangFeaturesRpc`: `Registered completion provider handle=1 ... langs=[*]`
4. `MythicBridge` / `chromium`: `[MythicLSP] Registered completion provider handle=1`
5. On typing/completion: `MythicBridge.requestCompletion` -> `LangFeaturesRpc: provideCompletionItems` -> `ExtProcessRpc: writeStdin` -> `[MythicLSP] Completion result req=... items=3`
6. On disabling extension: `ExtProcessRpc: Cleaning up 1 process(es) for deactivated extension 'crest.mock-lsp-test'` and `LangFeaturesRpc: Unregistered completion provider handle=1`

---

## 2. Installing & Launching a Real Language Server in Void Rootfs

### Step A: Install the Language Server Binary in Void Rootfs
Open the **Crest Terminal** (Void Linux PRoot) and install your target server using `xbps-install`, `npm`, `pip`, or `cargo`, e.g.:
- `xbps-install -Sy <server-package>`
- or `npm install -g <language-server-package>`
- or `pip install <language-server-package>`

Verify the binary is on `PATH` inside Void Rootfs:
```sh
which <server-binary>
```

### Step B: Create the Extension (`extension.json`)
Place your extension under `filesDir/extensions/<your-extension-id>/`:

```json
{
  "schemaVersion": 1,
  "id": "example.lsp-client",
  "name": "Example LSP Client",
  "version": "0.1.0",
  "main": "main.js",
  "activationEvents": ["onLanguage:<languageId>"],
  "capabilities": ["terminal:exec", "editor:read"]
}
```

### Step C: Wire the Language Server (`main.js`)
```js
exports.activate = async function(context, crest) {
  const { processId } = await crest.process.spawn('<server-binary>', ['--stdio']);
  const client = crest.lsp.createClient(processId);

  await client.sendRequest('initialize', {
    processId: null,
    rootUri: null,
    capabilities: {}
  });
  await client.sendNotification('initialized', {});

  const openSub = crest.editor.onDidOpen(async (ev) => {
    const text = await crest.editor.getText();
    await client.sendNotification('textDocument/didOpen', {
      textDocument: {
        uri: ev.filePath.startsWith('file://') ? ev.filePath : `file://${ev.filePath}`,
        languageId: ev.languageId,
        version: 1,
        text
      }
    });
  });

  const compSub = crest.languages.registerCompletionProvider(['<languageId>'], {
    triggerCharacters: ['.'],
    async provideCompletionItems(doc, token) {
      const res = await client.sendRequest('textDocument/completion', {
        textDocument: {
          uri: doc.uri.startsWith('file://') ? doc.uri : `file://${doc.uri}`
        },
        position: {
          line: Math.max(0, doc.position.lineNumber - 1),
          character: Math.max(0, doc.position.column - 1)
        }
      }, token);
      const items = Array.isArray(res) ? res : (res?.items || []);
      return {
        incomplete: Boolean(res?.isIncomplete),
        suggestions: items.map((it) => ({
          label: it.label,
          kind: it.kind,
          detail: it.detail,
          insertText: it.insertText || it.label
        }))
      };
    }
  });

  context.subscriptions.push(compSub, openSub, client, {
    dispose() {
      client.sendRequest('shutdown', null)
        .then(() => client.sendNotification('exit'))
        .catch(() => {})
        .finally(() => crest.process.kill(processId).catch(() => {}));
    }
  });
};
```
