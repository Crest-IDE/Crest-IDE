/**
 * Extension-scoped DecorationCollection for Mythic-Editor.
 *
 * Renders line highlights, range squiggles/underlines, and inline after-line
 * annotations into a dedicated overlay layer inside Mythic's lines container
 * so decorations scroll in lockstep with virtualized lines.
 */
export class DecorationCollection {
  constructor(editorRootContainer) {
    this.rootContainer = editorRootContainer;
    this.layerEl = null;
    // Map<ownerKey, Array<DecorationItem>> where ownerKey = `${extensionId}:${key}`
    this.collections = new Map();
  }

  setDecorations(extensionId, key, items) {
    const ownerKey = `${extensionId}:${key}`;
    if (!Array.isArray(items) || items.length === 0) {
      this.collections.delete(ownerKey);
    } else {
      this.collections.set(ownerKey, items);
    }
    this.render();
  }

  clearDecorations(extensionId, key) {
    const ownerKey = `${extensionId}:${key}`;
    if (this.collections.delete(ownerKey)) {
      this.render();
    }
  }

  disposeOwner(extensionId) {
    const prefix = `${extensionId}:`;
    let changed = false;
    for (const ownerKey of Array.from(this.collections.keys())) {
      if (ownerKey.startsWith(prefix)) {
        this.collections.delete(ownerKey);
        changed = true;
      }
    }
    if (changed) this.render();
  }

  ensureLayer() {
    if (this.layerEl && this.layerEl.isConnected) return this.layerEl;
    if (!this.rootContainer) return null;

    const linesHost =
      this.rootContainer.querySelector('.mythic-lines-content') ||
      this.rootContainer.querySelector('.mythic-view-line')?.parentElement;
    if (!linesHost) return null;

    let layer = linesHost.querySelector('.crest-ext-decorations-layer');
    if (!layer) {
      layer = document.createElement('div');
      layer.className = 'crest-ext-decorations-layer';
      linesHost.appendChild(layer);
    }
    this.layerEl = layer;
    return layer;
  }

  measureMetrics() {
    const sampleLine = this.rootContainer?.querySelector('.mythic-view-line');
    const lineHeight = sampleLine
      ? parseFloat(sampleLine.style.height) || sampleLine.getBoundingClientRect().height || 20
      : 20;
    const charWidth = lineHeight * 0.6;
    return { lineHeight, charWidth };
  }

  render() {
    const layer = this.ensureLayer();
    if (!layer) return;

    layer.innerHTML = '';
    if (this.collections.size === 0) return;

    const { lineHeight, charWidth } = this.measureMetrics();
    const fragment = document.createDocumentFragment();

    for (const items of this.collections.values()) {
      for (const item of items) {
        const line = Math.max(1, Number(item.line || item.startLineNumber || 1));
        const top = (line - 1) * lineHeight;

        if (item.kind === 'line' || item.wholeLine) {
          const el = document.createElement('div');
          el.className = 'crest-ext-deco-line';
          el.style.top = `${top}px`;
          el.style.height = `${lineHeight}px`;
          if (item.color) el.style.backgroundColor = item.color;
          fragment.appendChild(el);
        }

        if (item.kind === 'squiggle' || item.kind === 'underline') {
          const startCol = Math.max(1, Number(item.startColumn || 1));
          const endCol = Math.max(startCol + 1, Number(item.endColumn || startCol + 1));
          const el = document.createElement('div');
          el.className = 'crest-ext-deco-squiggle';
          el.style.top = `${top}px`;
          el.style.height = `${lineHeight}px`;
          el.style.left = `${(startCol - 1) * charWidth}px`;
          el.style.width = `${Math.max(charWidth, (endCol - startCol) * charWidth)}px`;
          if (item.color) el.style.borderBottomColor = item.color;
          fragment.appendChild(el);
        }

        if (item.afterText) {
          const badge = document.createElement('span');
          badge.className = 'crest-ext-deco-after';
          badge.style.top = `${top}px`;
          badge.style.height = `${lineHeight}px`;
          badge.style.lineHeight = `${lineHeight}px`;
          if (item.afterColumn) {
            badge.style.left = `${Math.max(0, Number(item.afterColumn) - 1) * charWidth}px`;
          } else {
            badge.style.right = '12px';
          }
          if (item.color) badge.style.color = item.color;
          badge.textContent = String(item.afterText);
          fragment.appendChild(badge);
        }
      }
    }

    layer.appendChild(fragment);
  }
}
