import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export class ExtHostWorkspace {
  constructor(rpc) {
    this._rpc = rpc;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Workspace, extensionId, token);
    return Object.freeze({
      getRootPath: () => mainThread.getRootPath(),
      readFile: (relativePath) => mainThread.readFile({ path: String(relativePath) }),
      writeFile: (relativePath, content) =>
        mainThread.writeFile({
          path: String(relativePath),
          content: String(content)
        }),
      findFiles: (glob = '**/*', maxResults = 200) =>
        mainThread.findFiles({
          glob: String(glob),
          maxResults: Number(maxResults) || 200
        })
    });
  }
}
