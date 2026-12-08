import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export class ExtHostWindow {
  constructor(rpc) {
    this._rpc = rpc;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Window, extensionId, token);
    return Object.freeze({
      showMessage(message, level = 'info') {
        return mainThread.showMessage({
          message: String(message),
          level
        });
      }
    });
  }
}
