import { RpcProtocol, EXT_HOST_PROXIES } from './rpcProtocol.js';
import { ExtHostCommands } from './extHostCommands.js';
import { ExtHostWindow } from './extHostWindow.js';
import { ExtHostDocuments } from './extHostDocuments.js';
import { ExtHostEditor } from './extHostEditor.js';
import { ExtHostWorkspace } from './extHostWorkspace.js';
import { ExtHostProcess } from './extHostProcess.js';
import { ExtHostDiagnostics, DiagnosticSeverity } from './extHostDiagnostics.js';
import { ExtHostLanguageFeatures } from './extHostLanguageFeatures.js';
import { ExtHostLsp } from './extHostLsp.js';
import { ExtHostLifecycle } from './extHostLifecycle.js';

export function createExtensionWorkerHost(transport = null) {
  const rpc = new RpcProtocol(transport);
  const commands = new ExtHostCommands(rpc);
  const windowService = new ExtHostWindow(rpc);
  const documents = new ExtHostDocuments();
  const editor = new ExtHostEditor(rpc, documents);
  const workspace = new ExtHostWorkspace(rpc);
  const processService = new ExtHostProcess(rpc);
  const diagnostics = new ExtHostDiagnostics(rpc);
  const languageFeatures = new ExtHostLanguageFeatures(rpc, diagnostics, documents);
  const lsp = new ExtHostLsp(rpc);

  function createCrestApi(extensionId, token) {
    const processApi = processService.createApi(extensionId, token);
    return Object.freeze({
      commands: commands.createApi(extensionId, token),
      window: windowService.createApi(extensionId, token),
      editor: editor.createApi(extensionId, token),
      workspace: workspace.createApi(extensionId, token),
      DiagnosticSeverity,
      process: processApi,
      languages: languageFeatures.createApi(extensionId, token),
      lsp: lsp.createApi(processApi)
    });
  }

  const lifecycle = new ExtHostLifecycle({
    rpc,
    createCrestApi,
    extensionServices: [commands, editor, processService, languageFeatures, diagnostics]
  });

  rpc.set(EXT_HOST_PROXIES.Lifecycle, lifecycle);
  rpc.set(EXT_HOST_PROXIES.Commands, commands);
  rpc.set(EXT_HOST_PROXIES.Editor, editor);
  rpc.set(EXT_HOST_PROXIES.Process, processService);
  rpc.set(EXT_HOST_PROXIES.LanguageFeatures, languageFeatures);

  return rpc;
}

const workerRpc = createExtensionWorkerHost();
self.onmessage = (event) => {
  workerRpc.handleRawMessage(event.data);
};
