import workerSource from './extension-worker.js?raw';

/**
 * Main-thread WebView bridge between Kotlin (`CrestAndroidBridge.onExtensionRpc`)
 * and the sandboxed `extension-worker.js` Blob WebWorker.
 * Using a Blob URL avoids `file:///android_asset/` Worker origin restrictions on Android.
 */
export function initExtensionHostBridge() {
  let worker = null;
  let workerBlobUrl = null;

  function ensureWorker() {
    if (worker) return worker;
    const blob = new Blob([workerSource], { type: 'application/javascript' });
    workerBlobUrl = URL.createObjectURL(blob);
    worker = new Worker(workerBlobUrl);
    worker.onmessage = (event) => {
      const raw = String(event.data);
      try {
        const parsed = JSON.parse(raw);
        if (parsed && parsed.__workerLog) {
          const fn = parsed.level === 'error'
            ? console.error
            : parsed.level === 'warn'
              ? console.warn
              : console.log;
          fn(`[ExtWorker] ${parsed.message}`);
          return;
        }
      } catch (_) {}

      if (
        window.CrestAndroidBridge &&
        typeof window.CrestAndroidBridge.onExtensionRpc === 'function'
      ) {
        window.CrestAndroidBridge.onExtensionRpc(raw);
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
    receiveBatch(messagesJson) {
      const w = ensureWorker();
      w.postMessage(messagesJson);
    },
    dispose() {
      if (worker) {
        worker.terminate();
        worker = null;
      }
      if (workerBlobUrl) {
        URL.revokeObjectURL(workerBlobUrl);
        workerBlobUrl = null;
      }
    }
  };
}
