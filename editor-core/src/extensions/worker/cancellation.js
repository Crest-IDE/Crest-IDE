/**
 * Cancellation & Disposable primitives modeled after VS Code's
 * `CancellationTokenSource` and `DisposableStore`.
 */

export function toDisposable(fn) {
  let disposed = false;
  return {
    dispose() {
      if (disposed) return;
      disposed = true;
      fn();
    }
  };
}

export class DisposableStore {
  constructor(onError = null) {
    this._toDispose = [];
    this._isDisposed = false;
    this._onError = onError;
  }

  get isDisposed() {
    return this._isDisposed;
  }

  add(disposable) {
    if (!disposable || typeof disposable.dispose !== 'function') {
      return disposable;
    }
    if (this._isDisposed) {
      this._safeDispose(disposable);
      return disposable;
    }
    this._toDispose.push(disposable);
    return disposable;
  }

  dispose() {
    if (this._isDisposed) return;
    this._isDisposed = true;
    // Dispose in reverse registration order (VS Code DisposableStore pattern).
    for (let i = this._toDispose.length - 1; i >= 0; i--) {
      this._safeDispose(this._toDispose[i]);
    }
    this._toDispose.length = 0;
  }

  _safeDispose(disposable) {
    try {
      const maybePromise = disposable.dispose();
      if (maybePromise && typeof maybePromise.catch === 'function') {
        maybePromise.catch((err) => {
          if (this._onError) this._onError(err, true);
        });
      }
    } catch (err) {
      if (this._onError) this._onError(err, false);
    }
  }
}

export class CancellationTokenSource {
  constructor() {
    this._cancelled = false;
    this._listeners = new Set();
    const selfSource = this;

    this.token = Object.freeze({
      get isCancellationRequested() {
        return selfSource._cancelled;
      },
      onCancellationRequested(listener) {
        if (typeof listener !== 'function') {
          throw new TypeError('Cancellation listener must be a function');
        }
        if (selfSource._cancelled) {
          listener();
          return { dispose() {} };
        }
        selfSource._listeners.add(listener);
        return {
          dispose: () => selfSource._listeners.delete(listener)
        };
      }
    });
  }

  cancel() {
    if (this._cancelled) return;
    this._cancelled = true;
    for (const listener of Array.from(this._listeners)) {
      try {
        listener();
      } catch (_) {}
    }
    this._listeners.clear();
  }

  dispose() {
    this.cancel();
  }
}
