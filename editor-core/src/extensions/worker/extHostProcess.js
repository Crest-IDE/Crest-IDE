import { MAIN_THREAD_PROXIES } from './rpcProtocol.js';

export class ExtHostProcess {
  constructor(rpc) {
    this._rpc = rpc;
    this._stdoutListeners = new Map();
    this._stderrListeners = new Map();
    this._exitListeners = new Map();
    this._ownedProcesses = new Map(); // processId -> extensionId
    this._nextListenerId = 1;
  }

  createApi(extensionId, token) {
    const mainThread = this._rpc.getProxy(MAIN_THREAD_PROXIES.Process, extensionId, token);
    const ownedProcesses = this._ownedProcesses;
    const addListener = (map, listener, name) => {
      if (typeof listener !== 'function') {
        throw new TypeError(`${name} listener must be a function`);
      }
      const id = this._nextListenerId++;
      map.set(id, { extensionId, listener });
      return { dispose: () => map.delete(id) };
    };

    return Object.freeze({
      async spawn(command, args = [], options = {}) {
        const res = await mainThread.spawn({
          command: String(command),
          args: Array.isArray(args) ? args.map(String) : [],
          cwd: options.cwd ? String(options.cwd) : '',
          env: options.env && typeof options.env === 'object' ? options.env : {}
        });
        if (res && res.processId) {
          ownedProcesses.set(res.processId, extensionId);
        }
        return res;
      },
      writeStdin(processId, data) {
        return mainThread.writeStdin({
          processId: String(processId),
          data: String(data)
        });
      },
      kill(processId) {
        ownedProcesses.delete(String(processId));
        return mainThread.kill({
          processId: String(processId)
        });
      },
      onStdout: (listener) => addListener(this._stdoutListeners, listener, 'onStdout'),
      onStderr: (listener) => addListener(this._stderrListeners, listener, 'onStderr'),
      onExit: (listener) => addListener(this._exitListeners, listener, 'onExit')
    });
  }

  async onStdout(msg) {
    await this._dispatchListeners(this._stdoutListeners, msg, 'onStdout');
  }

  async onStderr(msg) {
    await this._dispatchListeners(this._stderrListeners, msg, 'onStderr');
  }

  async onExit(msg) {
    if (msg.params?.processId) {
      this._ownedProcesses.delete(msg.params.processId);
    }
    await this._dispatchListeners(this._exitListeners, msg, 'onExit');
  }

  async _dispatchListeners(map, msg, method) {
    for (const entry of map.values()) {
      if (entry.extensionId === msg.extensionId) {
        try {
          await entry.listener(msg.params || {});
        } catch (err) {
          this._rpc.workerLog('error', `ExtHostProcess.${method} error: ${err?.message || err}`);
        }
      }
    }
  }

  disposeForExtension(extensionId) {
    for (const map of [this._stdoutListeners, this._stderrListeners, this._exitListeners]) {
      for (const [id, entry] of map.entries()) {
        if (entry.extensionId === extensionId) map.delete(id);
      }
    }
    for (const [procId, ownerId] of this._ownedProcesses.entries()) {
      if (ownerId === extensionId) this._ownedProcesses.delete(procId);
    }
  }
}
