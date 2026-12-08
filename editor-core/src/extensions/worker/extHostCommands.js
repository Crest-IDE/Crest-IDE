import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export class ExtHostCommands {
  constructor(rpc) {
    this._rpc = rpc;
    this._callbacks = new Map();
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Commands, extensionId, token);
    const callbacks = this._callbacks;

    return Object.freeze({
      registerCommand(commandId, callback) {
        if (typeof callback !== 'function') {
          throw new TypeError('Command callback must be a function');
        }
        const existing = callbacks.get(commandId);
        if (existing && existing.extensionId !== extensionId) {
          throw new Error(`Command '${commandId}' is already registered by '${existing.extensionId}'`);
        }
        callbacks.set(commandId, { extensionId, callback });
        return {
          dispose() {
            const current = callbacks.get(commandId);
            if (current && current.extensionId === extensionId) {
              callbacks.delete(commandId);
            }
          }
        };
      },
      executeCommand(commandId, args = {}) {
        return mainThread.execute({ commandId, args });
      }
    });
  }

  async execute(msg) {
    const commandId = msg.params?.commandId;
    const entry = this._callbacks.get(commandId);
    if (entry) {
      this._rpc.workerLog('info', `Executing command: ${commandId}`);
      try {
        await entry.callback(msg.params?.args);
      } catch (err) {
        this._rpc.workerLog('error', `Command '${commandId}' error: ${err?.message || err}`);
      }
    } else {
      this._rpc.workerLog('warn', `No callback registered for command: ${commandId}`);
    }
  }

  disposeForExtension(extensionId) {
    for (const [cmdId, cmdEntry] of this._callbacks.entries()) {
      if (cmdEntry.extensionId === extensionId) {
        this._callbacks.delete(cmdId);
      }
    }
  }
}
