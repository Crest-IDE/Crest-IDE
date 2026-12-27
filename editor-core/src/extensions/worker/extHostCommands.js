import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export class ExtHostCommands {
  constructor(rpc) {
    this._rpc = rpc;
    this._callbacks = new Map();
  }

  createApi(extensionId, token) {
    const rpc = this._rpc;
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Commands, extensionId, token);
    const callbacks = this._callbacks;

    return Object.freeze({
      registerCommand(commandId, callback) {
        if (typeof commandId !== 'string' || commandId.length === 0) {
          throw new TypeError('Command id must be a non-empty string');
        }
        if (typeof callback !== 'function') {
          throw new TypeError('Command callback must be a function');
        }
        const existing = callbacks.get(commandId);
        if (existing && existing.extensionId !== extensionId) {
          throw new Error(`Command '${commandId}' is already registered by '${existing.extensionId}'`);
        }
        // Same extension re-registers: replace the callback, like VS Code.
        const entry = { extensionId, callback, disposed: false };
        callbacks.set(commandId, entry);

        // The main thread is the authority on ownership: it rejects ids owned by
        // another extension (manifest or runtime) instead of silently overwriting.
        Promise.resolve()
          .then(() => mainThread.register({ commandId }))
          .catch((err) => {
            if (callbacks.get(commandId) === entry) {
              callbacks.delete(commandId);
            }
            rpc.workerLog(
              'error',
              `Failed to register command '${commandId}': ${err?.message || err}`
            );
          });

        return {
          dispose() {
            if (entry.disposed) return;
            entry.disposed = true;
            if (callbacks.get(commandId) === entry) {
              callbacks.delete(commandId);
            }
            Promise.resolve()
              .then(() => mainThread.unregister({ commandId }))
              .catch((err) => {
                rpc.workerLog(
                  'warn',
                  `Failed to unregister command '${commandId}': ${err?.message || err}`
                );
              });
          }
        };
      },
      executeCommand(commandId, args = {}) {
        return mainThread.execute({ commandId, args });
      }
    });
  }

  /**
   * Invoked by the main thread as `ExtHostCommands.execute`. Must always reply so
   * the caller's pending request settles with the real callback result or error.
   */
  async execute(msg) {
    const commandId = msg.params?.commandId;
    if (!commandId) {
      this._rpc.sendResponse(msg.id, null, "Missing 'commandId'");
      return;
    }
    const entry = this._callbacks.get(commandId);
    if (!entry) {
      this._rpc.sendResponse(msg.id, null, `No command '${commandId}' is registered`);
      return;
    }
    try {
      this._rpc.workerLog('info', `Executing command: ${commandId}`);
      const result = await entry.callback(msg.params?.args);
      this._rpc.sendResponse(msg.id, result ?? null);
    } catch (err) {
      const message = err?.message || String(err);
      this._rpc.workerLog('error', `Command '${commandId}' error: ${message}`);
      this._rpc.sendResponse(msg.id, null, message);
    }
  }

  hasCallback(commandId) {
    return this._callbacks.has(commandId);
  }

  disposeForExtension(extensionId) {
    for (const [cmdId, cmdEntry] of this._callbacks.entries()) {
      if (cmdEntry.extensionId === extensionId) {
        this._callbacks.delete(cmdId);
      }
    }
  }
}
