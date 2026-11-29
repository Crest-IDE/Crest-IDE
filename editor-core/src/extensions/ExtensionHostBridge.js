/**
 * Main-thread WebView bridge between Kotlin (`CrestAndroidBridge.onExtensionRpc`)
 * and the sandboxed `extension-worker.js` WebWorker.
 */
export function initExtensionHostBridge() {
  let worker = null;

  function ensureWorker() {
    if (worker) return worker;
    worker = new Worker(new URL('./extension-worker.js', import.meta.url), {
      type: 'module'
    });
    worker.onmessage = (event) => {
      if (
        window.CrestAndroidBridge &&
        typeof window.CrestAndroidBridge.onExtensionRpc === 'function'
      ) {
        window.CrestAndroidBridge.onExtensionRpc(String(event.data));
      }
    };
    worker.onerror = (err) => {
      console.error('[ExtensionHostBridge] Worker error:', err.message || err);
    };
    return worker;
  }

  window.CrestExtensionHost = {
    receive(messageJson) {
      const w = ensureWorker();
      w.postMessage(messageJson);
    },
    dispose() {
      if (worker) {
        worker.terminate();
        worker = null;
      }
    }
  };
}
