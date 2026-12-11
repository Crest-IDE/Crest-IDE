/**
 * Crest-IDE - Mythic Engine WebView Entrypoint
 *
 * High-performance piece-tree buffer & virtualized view engine.
 */

import { PieceTreeTextBuffer } from '@mythic/core/buffer/PieceTreeTextBuffer';
import { EditorView } from '@mythic/view/EditorView';
import { Position } from '@mythic/core/model/Position';
import { Selection } from '@mythic/core/model/Selection';
import { LanguageConfigurationRegistry } from '@mythic/core/language/LanguageConfigurationRegistry';
import { TreeSitterHighlighter } from '@mythic/syntax/TreeSitterHighlighter';
import '@mythic/view/editor.css';
import './styles.css';
import { initExtensionHostBridge } from './extensions/ExtensionHostBridge';

(function() {
  'use strict';

  initExtensionHostBridge();

  // Polyfills for Android WebView compatibility
  if (typeof window.matchMedia !== 'function') {
    window.matchMedia = function(query) {
      return {
        matches: false,
        media: query || '',
        onchange: null,
        addListener: function() {},
        removeListener: function() {},
        addEventListener: function() {},
        removeEventListener: function() {},
        dispatchEvent: function() { return false; }
      };
    };
  }

  if (typeof window.ResizeObserver !== 'function') {
    window.ResizeObserver = class ResizeObserver {
      constructor(callback) {
        this.callback = callback;
      }
      observe(target) {
        try {
          this.callback([{ target, contentRect: target.getBoundingClientRect() }], this);
        } catch(e) {}
      }
      unobserve() {}
      disconnect() {}
    };
  }

  let editorView = null;
  let currentFilePath = null;
  let isEditorReadySent = false;
  let highlighter = null;
  const fileBuffers = new Map();
  const completionProviders = new Map();
  const languageFeatureProviders = new Map(); // handle -> { kind, languageIds }
  let activeModifiers = { ctrl: false, alt: false };
  const pendingCompletionRegistrations = [];
  const pendingCompletionRequests = new Map();
  const diagnosticsByUri = new Map();
  let nextCompletionRequestId = 1;
  let isHighlighterAttached = false;
  let activeHighlighterGrammar = null;
  let syntaxLoadSeq = 0;
  const container = document.getElementById('editor-container') || document.body;

  async function ensureSyntaxHighlighter(langOrPath) {
    if (!langOrPath) return;
    const registry = LanguageConfigurationRegistry.getInstance();
    const langId = langOrPath.includes('.')
      ? registry.getLanguageIdByFilename(langOrPath)
      : langOrPath;
    const grammar = registry.getGrammarName(langId) || langId;

    const parserReady = highlighter && typeof highlighter.isLanguageReady === 'function'
      ? highlighter.isLanguageReady()
      : Boolean(highlighter);
    if (isHighlighterAttached && activeHighlighterGrammar === grammar && highlighter && parserReady) {
      return;
    }

    const requestSeq = ++syntaxLoadSeq;
    try {
      await TreeSitterHighlighter.init();
      if (requestSeq !== syntaxLoadSeq) return;

      if (!highlighter) {
        highlighter = new TreeSitterHighlighter(grammar);
      }
      const loaded = await TreeSitterHighlighter.loadLanguage(grammar);
      if (requestSeq !== syntaxLoadSeq) return;

      if (loaded) {
        highlighter.setLanguage(grammar);
        activeHighlighterGrammar = grammar;
        if (editorView) {
          editorView.setTokensProvider(highlighter);
          isHighlighterAttached = true;
        }
      } else {
        activeHighlighterGrammar = null;
      }
    } catch (err) {
      console.warn('[Crest-IDE] Failed to load Tree-sitter grammar for', grammar, err);
    }
  }

  function sendEditorReadyOnce() {
    if (isEditorReadySent) return;
    isEditorReadySent = true;
    if (window.CrestAndroidBridge && typeof window.CrestAndroidBridge.onEditorReady === 'function') {
      try {
        window.CrestAndroidBridge.onEditorReady(JSON.stringify({
          status: 'READY',
          engine: 'Mythic-Editor'
        }));
      } catch (err) {
        console.error('[MythicBridge] onEditorReady error:', err);
      }
    }
  }

  function initMythicEditor() {
    container.innerHTML = '';
    const initialBuffer = new PieceTreeTextBuffer('', '\n');
    editorView = new EditorView(container, initialBuffer, {
      fontSize: 14,
      fontFamily: 'ui-monospace, SFMono-Regular, "Liberation Mono", Menlo, monospace',
      wordWrap: 'on',
      onDidChangeContent: (buf) => {
        if (window.CrestAndroidBridge && typeof window.CrestAndroidBridge.onContentChanged === 'function') {
          try {
            window.CrestAndroidBridge.onContentChanged(JSON.stringify({
              lineCount: buf.getLineCount(),
              length: buf.getLength(),
              versionId: Date.now()
            }));
          } catch (err) {
            console.error('[MythicBridge] onContentChanged error:', err);
          }
        }
      },
      onSave: (content) => {
        if (window.CrestAndroidBridge && typeof window.CrestAndroidBridge.onSaveRequested === 'function') {
          try {
            window.CrestAndroidBridge.onSaveRequested(content);
          } catch (err) {
            console.error('[MythicBridge] onSaveRequested error:', err);
          }
        }
      }
    });

    // Warm up Tree-sitter WASM core in the background
    TreeSitterHighlighter.init().catch((err) => {
      console.warn('[Crest-IDE] Background Tree-sitter init note:', err);
    });

    while (pendingCompletionRegistrations.length > 0) {
      const reg = pendingCompletionRegistrations.shift();
      registerCompletionProviderOnView(
        reg.handle,
        reg.languageIds,
        reg.triggerCharacters,
        reg.supportsResolve
      );
    }

    if (currentFilePath) {
      applyDiagnosticsToEditor(currentFilePath);
    }

    sendEditorReadyOnce();
  }

  function normalizeDiagUri(uri) {
    let norm = String(uri || '').trim();
    if (norm.startsWith('file://')) norm = norm.slice(7);
    if (norm.startsWith('/data/user/0/')) norm = norm.replace('/data/user/0/', '/data/data/');
    return norm;
  }

  function severityToColor(severity) {
    switch (Number(severity)) {
      case 8: return '#F44747'; // Error
      case 4: return '#CCA700'; // Warning
      case 2: return '#3794FF'; // Info
      case 1: return '#888888'; // Hint
      default: return '#F44747';
    }
  }

  function applyDiagnosticsToEditor(filePath) {
    if (!editorView || !filePath) return;
    const normCurrent = normalizeDiagUri(filePath);
    const markers = diagnosticsByUri.get(normCurrent) || [];
    if (markers.length === 0) {
      editorView.clearDecorations('crest-diagnostics', 'markers');
      return;
    }
    const buf = editorView.getBuffer();
    const lineCount = buf.getLineCount();
    const items = [];
    for (const m of markers) {
      const startLine = Math.max(1, Math.min(lineCount, Number(m.startLineNumber) || 1));
      const endLine = Math.max(startLine, Math.min(lineCount, Number(m.endLineNumber) || startLine));
      const color = severityToColor(m.severity);
      for (let line = startLine; line <= endLine; line++) {
        const lineLen = buf.getLineLength(line);
        const startCol = line === startLine ? Math.max(1, Number(m.startColumn) || 1) : 1;
        const endCol = line === endLine
          ? Math.max(startCol + 1, Number(m.endColumn) || (startCol + 1))
          : Math.max(startCol + 1, lineLen + 1);
        items.push({
          kind: 'squiggle',
          startLineNumber: line,
          startColumn: startCol,
          endColumn: endCol,
          color
        });
      }
    }
    editorView.setDecorations('crest-diagnostics', 'markers', items);
    console.log(`[MythicLSP] Rendered ${items.length} diagnostic squiggle(s) for ${normCurrent}`);
  }

  function registerCompletionProviderOnView(handle, languageIds, triggerCharacters, supportsResolve) {
    if (!editorView) {
      pendingCompletionRegistrations.push({ handle, languageIds, triggerCharacters, supportsResolve });
      return;
    }
    const existing = completionProviders.get(handle);
    if (existing) {
      existing.dispose();
      completionProviders.delete(handle);
    }

    const provider = {
      id: `crest-ext-${handle}`,
      triggerCharacters: Array.isArray(triggerCharacters) ? triggerCharacters : [],
      provideCompletionItems: (buffer, position, context, token) => {
        if (!window.CrestAndroidBridge || typeof window.CrestAndroidBridge.requestCompletion !== 'function') {
          return null;
        }
        const requestId = `comp_${nextCompletionRequestId++}`;
        return new Promise((resolve) => {
          let settled = false;
          let cancelSub = null;
          const finish = (value) => {
            if (settled) return;
            settled = true;
            pendingCompletionRequests.delete(requestId);
            if (cancelSub && typeof cancelSub.dispose === 'function') {
              cancelSub.dispose();
            }
            resolve(value);
          };

          pendingCompletionRequests.set(requestId, {
            resolve: (result) => finish(result),
            reject: () => finish(null)
          });

          if (token && token.isCancellationRequested) {
            finish(null);
            return;
          }
          if (token && typeof token.onCancellationRequested === 'function') {
            cancelSub = token.onCancellationRequested(() => {
              if (typeof window.CrestAndroidBridge.cancelCompletionRequest === 'function') {
                window.CrestAndroidBridge.cancelCompletionRequest(requestId);
              }
              finish(null);
            });
          }

          try {
            console.log(`[MythicLSP] provideCompletionItems req=${requestId} handle=${handle} pos=${position.lineNumber}:${position.column} trigger=${context?.triggerCharacter || context?.triggerKind}`);
            window.CrestAndroidBridge.requestCompletion(
              requestId,
              handle,
              JSON.stringify({
                uri: currentFilePath || '',
                position: {
                  lineNumber: position.lineNumber,
                  column: position.column
                },
                context: context ? {
                  triggerKind: context.triggerKind,
                  triggerCharacter: context.triggerCharacter
                } : undefined
              })
            );
          } catch (err) {
            console.error('[MythicBridge] requestCompletion error:', err);
            finish(null);
          }
        });
      }
    };

    if (supportsResolve) {
      provider.resolveCompletionItem = (item, token) => {
        if (!window.CrestAndroidBridge || typeof window.CrestAndroidBridge.resolveCompletionItem !== 'function') {
          return item;
        }
        const requestId = `comp_res_${nextCompletionRequestId++}`;
        return new Promise((resolve) => {
          let settled = false;
          let cancelSub = null;
          const finish = (value) => {
            if (settled) return;
            settled = true;
            pendingCompletionRequests.delete(requestId);
            if (cancelSub && typeof cancelSub.dispose === 'function') {
              cancelSub.dispose();
            }
            resolve(value || item);
          };

          pendingCompletionRequests.set(requestId, {
            resolve: (result) => finish(result),
            reject: () => finish(item)
          });

          if (token && token.isCancellationRequested) {
            finish(item);
            return;
          }
          if (token && typeof token.onCancellationRequested === 'function') {
            cancelSub = token.onCancellationRequested(() => {
              if (typeof window.CrestAndroidBridge.cancelCompletionRequest === 'function') {
                window.CrestAndroidBridge.cancelCompletionRequest(requestId);
              }
              finish(item);
            });
          }

          try {
            window.CrestAndroidBridge.resolveCompletionItem(requestId, handle, JSON.stringify(item));
          } catch (err) {
            console.error('[MythicBridge] resolveCompletionItem error:', err);
            finish(item);
          }
        });
      };
    }

    const selector = !Array.isArray(languageIds) || languageIds.length === 0 || languageIds.includes('*')
      ? '*'
      : languageIds;
    const disposable = editorView.registerCompletionProvider(provider, selector);
    completionProviders.set(handle, disposable);
    console.log(`[MythicLSP] Registered completion provider handle=${handle} selector=${JSON.stringify(selector)}`);
  }

  function getEditorInputTarget() {
    const active = document.activeElement;
    if (active && (active.tagName === 'TEXTAREA' || active.tagName === 'INPUT')) {
      return active;
    }
    return document.querySelector('.mythic-editor textarea, textarea') || active || document.body;
  }

  function dispatchSyntheticKey(domKey, ctrl, alt) {
    if (ctrl && !alt) {
      if (domKey === 'p' || domKey === 'P') {
        if (window.CrestAndroidBridge && typeof window.CrestAndroidBridge.openCommandPalette === 'function') {
          window.CrestAndroidBridge.openCommandPalette('');
          return true;
        }
      }
      if (domKey === 'g' || domKey === 'G') {
        if (window.CrestAndroidBridge && typeof window.CrestAndroidBridge.openCommandPalette === 'function') {
          window.CrestAndroidBridge.openCommandPalette(':');
          return true;
        }
      }
    }
    const target = getEditorInputTarget();
    if (!target) return false;
    const evInit = {
      key: domKey,
      code: domKey.length === 1 ? `Key${domKey.toUpperCase()}` : domKey,
      ctrlKey: Boolean(ctrl),
      altKey: Boolean(alt),
      bubbles: true,
      cancelable: true
    };
    const keydownEvent = new KeyboardEvent('keydown', evInit);
    Object.defineProperty(keydownEvent, '__crestSynthetic', { value: true });
    target.dispatchEvent(keydownEvent);
    target.dispatchEvent(new KeyboardEvent('keyup', evInit));
    return keydownEvent.defaultPrevented;
  }

  document.addEventListener('beforeinput', (e) => {
    if (!activeModifiers.ctrl && !activeModifiers.alt) return;
    if (typeof e.data === 'string' && e.data.length === 1) {
      e.preventDefault();
      e.stopPropagation();
      const ctrl = activeModifiers.ctrl;
      const alt = activeModifiers.alt;
      dispatchSyntheticKey(e.data, ctrl, alt);
      if (window.CrestAndroidBridge && typeof window.CrestAndroidBridge.consumeOneShotModifiers === 'function') {
        window.CrestAndroidBridge.consumeOneShotModifiers();
      }
    }
  }, true);

  document.addEventListener('keydown', (e) => {
    if (e.__crestSynthetic) return;
    if (!activeModifiers.ctrl && !activeModifiers.alt) return;
    if (e.ctrlKey || e.altKey) return;
    if (!e.key || e.key === 'Unidentified' || e.key === 'Process') return;
    if (e.key === 'Control' || e.key === 'Alt' || e.key === 'Shift' || e.key === 'Meta') return;
    e.preventDefault();
    e.stopPropagation();
    const ctrl = activeModifiers.ctrl;
    const alt = activeModifiers.alt;
    dispatchSyntheticKey(e.key, ctrl, alt);
    if (window.CrestAndroidBridge && typeof window.CrestAndroidBridge.consumeOneShotModifiers === 'function') {
      window.CrestAndroidBridge.consumeOneShotModifiers();
    }
  }, true);

  function resolveActiveLanguageId() {
    if (currentFilePath) {
      const langId = LanguageConfigurationRegistry.getInstance().getLanguageIdByFilename(currentFilePath);
      if (langId) return langId;
    }
    if (editorView) {
      const viewLangId = editorView.getLanguageId();
      if (viewLangId) return viewLangId;
    }
    return 'plaintext';
  }

  function invokeLanguageFeature(kind, bridgeMethod, payload) {
    if (!window.CrestAndroidBridge || typeof window.CrestAndroidBridge[bridgeMethod] !== 'function') {
      return Promise.resolve(null);
    }
    const lang = resolveActiveLanguageId();
    let targetHandle = null;
    for (const [handle, reg] of languageFeatureProviders.entries()) {
      if (reg.kind === kind && (reg.languageIds.includes('*') || reg.languageIds.includes(lang))) {
        targetHandle = handle;
        break;
      }
    }
    if (targetHandle === null) {
      return Promise.resolve(null);
    }
    const requestId = `lang_${nextCompletionRequestId++}`;
    return new Promise((resolve) => {
      pendingCompletionRequests.set(requestId, {
        resolve: (res) => resolve(res),
        reject: () => resolve(null)
      });
      try {
        window.CrestAndroidBridge[bridgeMethod](requestId, targetHandle, JSON.stringify(payload));
      } catch (err) {
        pendingCompletionRequests.delete(requestId);
        console.error(`[MythicBridge] ${bridgeMethod} error:`, err);
        resolve(null);
      }
    });
  }

  // CrestEditorAPI exposed to Android Kotlin Shell
  window.CrestEditorAPI = {
    isReady: function() {
      return editorView !== null;
    },
    getValue: function() {
      return editorView ? editorView.getBuffer().getText() : '';
    },
    getActiveDocument: function() {
      if (!editorView) return null;
      const buf = editorView.getBuffer();
      const sel = editorView.getSelection();
      const pos = sel.getPosition();
      const registry = LanguageConfigurationRegistry.getInstance();
      const langId = currentFilePath
        ? registry.getLanguageIdByFilename(currentFilePath)
        : 'plaintext';
      return {
        filePath: currentFilePath || '',
        languageId: langId || 'plaintext',
        lineCount: buf.getLineCount(),
        length: buf.getLength(),
        position: { lineNumber: pos.lineNumber, column: pos.column },
        selection: {
          startLineNumber: sel.startLineNumber,
          startColumn: sel.startColumn,
          endLineNumber: sel.endLineNumber,
          endColumn: sel.endColumn
        }
      };
    },
    getSelection: function() {
      if (!editorView) return null;
      const sel = editorView.getSelection();
      const range = {
        startLineNumber: sel.startLineNumber,
        startColumn: sel.startColumn,
        endLineNumber: sel.endLineNumber,
        endColumn: sel.endColumn
      };
      const text = editorView.getBuffer().getValueInRange(sel);
      return { ...range, text: text || '' };
    },
    setSelection: function(startLineNumber, startColumn, endLineNumber, endColumn) {
      if (!editorView) return false;
      const sLine = Math.max(1, Number(startLineNumber) || 1);
      const sCol = Math.max(1, Number(startColumn) || 1);
      const eLine = Math.max(1, Number(endLineNumber ?? sLine));
      const eCol = Math.max(1, Number(endColumn ?? sCol));
      editorView.setSelection(new Selection(sLine, sCol, eLine, eCol));
      editorView.focus();
      return true;
    },
    setValue: function(val) {
      const buffer = new PieceTreeTextBuffer(val || '', '\n');
      if (currentFilePath) {
        fileBuffers.set(currentFilePath, buffer);
      }
      if (editorView) {
        editorView.setBuffer(buffer);
        if (currentFilePath) {
          editorView.setLanguage(currentFilePath);
          ensureSyntaxHighlighter(currentFilePath);
        }
        editorView.focus();
      }
      return true;
    },
    applyEdits: function(edits) {
      return editorView ? editorView.applyEdits(edits) : false;
    },
    setDecorations: function(extensionId, key, items) {
      if (!editorView) return false;
      editorView.setDecorations(extensionId, key, items);
      return true;
    },
    clearDecorations: function(extensionId, key) {
      if (!editorView) return false;
      editorView.clearDecorations(extensionId, key);
      return true;
    },
    setDiagnostics: function(uri, markers) {
      const normUri = normalizeDiagUri(uri);
      if (!normUri) return false;
      if (!Array.isArray(markers) || markers.length === 0) {
        diagnosticsByUri.delete(normUri);
      } else {
        diagnosticsByUri.set(normUri, markers);
      }
      if (currentFilePath && normalizeDiagUri(currentFilePath) === normUri) {
        applyDiagnosticsToEditor(currentFilePath);
      }
      return true;
    },
    disposeExtensionDecorations: function(extensionId) {
      if (!editorView) return false;
      editorView.disposeDecorations(extensionId);
      return true;
    },
    registerCompletionProvider: function(handle, languageIds, triggerCharacters, supportsResolve) {
      registerCompletionProviderOnView(handle, languageIds, triggerCharacters, Boolean(supportsResolve));
      return true;
    },
    unregisterCompletionProvider: function(handle) {
      const pendingIdx = pendingCompletionRegistrations.findIndex((r) => r.handle === handle);
      if (pendingIdx !== -1) {
        pendingCompletionRegistrations.splice(pendingIdx, 1);
      }
      const existing = completionProviders.get(handle);
      if (existing) {
        existing.dispose();
        completionProviders.delete(handle);
      }
      return true;
    },
    registerHoverProvider: function(handle, languageIds) {
      languageFeatureProviders.set(handle, {
        kind: 'hover',
        languageIds: Array.isArray(languageIds) && languageIds.length ? languageIds : ['*']
      });
      return true;
    },
    registerDefinitionProvider: function(handle, languageIds) {
      languageFeatureProviders.set(handle, {
        kind: 'definition',
        languageIds: Array.isArray(languageIds) && languageIds.length ? languageIds : ['*']
      });
      return true;
    },
    registerDocumentFormattingProvider: function(handle, languageIds) {
      languageFeatureProviders.set(handle, {
        kind: 'formatting',
        languageIds: Array.isArray(languageIds) && languageIds.length ? languageIds : ['*']
      });
      return true;
    },
    unregisterLanguageProvider: function(handle) {
      languageFeatureProviders.delete(handle);
      return true;
    },
    provideHover: function(lineNumber, column) {
      return invokeLanguageFeature('hover', 'requestHover', {
        uri: currentFilePath || '',
        position: { lineNumber: Number(lineNumber) || 1, column: Number(column) || 1 }
      });
    },
    provideDefinition: function(lineNumber, column) {
      return invokeLanguageFeature('definition', 'requestDefinition', {
        uri: currentFilePath || '',
        position: { lineNumber: Number(lineNumber) || 1, column: Number(column) || 1 }
      });
    },
    formatActiveDocument: async function(tabSize = 4, insertSpaces = true) {
      const edits = await invokeLanguageFeature('formatting', 'requestDocumentFormatting', {
        uri: currentFilePath || '',
        options: { tabSize, insertSpaces }
      });
      if (Array.isArray(edits) && edits.length > 0 && window.CrestEditorAPI.applyEdits) {
        window.CrestEditorAPI.applyEdits(edits);
      }
      return edits || [];
    },
    onCompletionResult: function(requestId, resultJson, errorMessage) {
      const pending = pendingCompletionRequests.get(requestId);
      if (!pending) return false;
      pendingCompletionRequests.delete(requestId);
      if (errorMessage) {
        pending.reject(new Error(errorMessage));
        return true;
      }
      if (!resultJson) {
        pending.resolve(null);
        return true;
      }
      try {
        const parsed = typeof resultJson === 'string' ? JSON.parse(resultJson) : resultJson;
        const count = Array.isArray(parsed?.suggestions) ? parsed.suggestions.length : (Array.isArray(parsed) ? parsed.length : 0);
        console.log(`[MythicLSP] Completion result req=${requestId} items=${count}`);
        pending.resolve(parsed);
      } catch (err) {
        console.error('[MythicBridge] Invalid completion JSON:', err);
        pending.resolve(null);
      }
      return true;
    },
    openFile: function(filePath, content, languageId, isModified) {
      if (!filePath) return false;
      currentFilePath = filePath;

      let buffer = fileBuffers.get(filePath);
      if (content !== null && content !== undefined) {
        // Content provided from disk or external file read
        buffer = new PieceTreeTextBuffer(content, '\n');
        fileBuffers.set(filePath, buffer);
      } else if (!buffer) {
        // Tab opened without initial content
        buffer = new PieceTreeTextBuffer('', '\n');
        fileBuffers.set(filePath, buffer);
      }
      // If buffer exists and content was null, retain the existing buffer without overwriting!

      if (!editorView) {
        initMythicEditor();
      }

      if (editorView) {
        editorView.setBuffer(buffer);
        const resolvedLang = languageId || filePath;
        if (resolvedLang) {
          editorView.setLanguage(resolvedLang);
          ensureSyntaxHighlighter(resolvedLang);
        }
        applyDiagnosticsToEditor(filePath);
        editorView.focus();
      }
      return true;
    },
    closeFile: function(filePath) {
      fileBuffers.delete(filePath);
      if (currentFilePath === filePath) {
        currentFilePath = null;
        if (editorView) {
          const emptyBuffer = new PieceTreeTextBuffer('', '\n');
          editorView.setBuffer(emptyBuffer);
        }
      }
      return true;
    },
    renameModel: function(oldPath, newPath, languageId) {
      if (fileBuffers.has(oldPath)) {
        const buf = fileBuffers.get(oldPath);
        fileBuffers.delete(oldPath);
        fileBuffers.set(newPath, buf);
      }
      if (currentFilePath === oldPath) {
        currentFilePath = newPath;
        if (editorView) {
          const newLang = languageId || newPath;
          editorView.setLanguage(newLang);
          ensureSyntaxHighlighter(newLang);
        }
      }
      return true;
    },
    syncExternalContent: function(path, content) {
      const buffer = new PieceTreeTextBuffer(content != null ? content : '', '\n');
      fileBuffers.set(path, buffer);
      if (currentFilePath === path && editorView) {
        editorView.setBuffer(buffer);
      }
      return true;
    },
    clearEditor: function() {
      currentFilePath = null;
      if (editorView) {
        editorView.setBuffer(new PieceTreeTextBuffer('', '\n'));
      }
      return true;
    },
    typeText: function(text) {
      if (!editorView || !text) return false;
      editorView.typeText(text);
      return true;
    },
    handleKey: function(key, ctrl = false, alt = false) {
      if (!editorView || !key) return false;
      const normalized = String(key).toUpperCase() === 'ESC' ? 'ESCAPE' : String(key).toUpperCase();
      const domKeyMap = {
        UP: 'ArrowUp',
        DOWN: 'ArrowDown',
        LEFT: 'ArrowLeft',
        RIGHT: 'ArrowRight',
        TAB: 'Tab',
        ESCAPE: 'Escape',
        HOME: 'Home',
        END: 'End',
        PGUP: 'PageUp',
        PGDN: 'PageDown',
        ENTER: 'Enter'
      };
      const domKey = domKeyMap[normalized] || String(key);
      const effCtrl = Boolean(ctrl || activeModifiers.ctrl);
      const effAlt = Boolean(alt || activeModifiers.alt);

      const handledByDom = dispatchSyntheticKey(domKey, effCtrl, effAlt);
      if (handledByDom || effCtrl || effAlt) {
        return true;
      }
      return editorView.handleKey(normalized);
    },
    setModifiers: function(ctrl, alt) {
      activeModifiers.ctrl = Boolean(ctrl);
      activeModifiers.alt = Boolean(alt);
      return true;
    },
    revealLine: function(lineNumber, column = 1) {
      if (!editorView) return false;
      editorView.revealLine(lineNumber, column, true);
      return true;
    },
    getLineCount: function() {
      return editorView ? editorView.getBuffer().getLineCount() : 1;
    },
    triggerAction: function(actionId) {
      if (!editorView) return 'FAILED';
      if (actionId === 'editor.action.selectAll') {
        const totalLines = editorView.getBuffer().getLineCount();
        const lastLineLen = editorView.getBuffer().getLineLength(totalLines);
        editorView.setSelection(new Selection(1, 1, totalLines, lastLineLen + 1));
        return 'OK';
      }
      if (actionId === 'editor.action.commentLine') {
        return editorView.toggleLineComment() ? 'OK' : 'FAILED';
      }
      if (actionId === 'editor.action.formatDocument') {
        window.CrestEditorAPI.formatActiveDocument().catch((err) => {
          console.error('[MythicBridge] formatDocument error:', err);
        });
        return 'OK';
      }
      if (actionId === 'editor.fold') {
        return editorView.foldAt() ? 'OK' : 'FAILED';
      }
      if (actionId === 'editor.unfold') {
        return editorView.unfoldAt() ? 'OK' : 'FAILED';
      }
      if (actionId === 'editor.toggleFold') {
        return editorView.toggleFold() ? 'OK' : 'FAILED';
      }
      if (actionId === 'editor.foldAll') {
        return editorView.foldAll() ? 'OK' : 'FAILED';
      }
      if (actionId === 'editor.unfoldAll') {
        return editorView.unfoldAll() ? 'OK' : 'FAILED';
      }
      if (actionId === 'undo') {
        return editorView.undo() ? 'OK' : 'FAILED';
      }
      if (actionId === 'redo') {
        return editorView.redo() ? 'OK' : 'FAILED';
      }
      return 'OK';
    },
    getLanguageId: function() {
      return editorView ? editorView.getLanguageId() : 'plaintext';
    },
    setLanguage: function(langOrPath) {
      if (!editorView || !langOrPath) return false;
      editorView.setLanguage(langOrPath);
      ensureSyntaxHighlighter(langOrPath);
      return true;
    },
    applySettings: function(settings) {
      if (!editorView || !settings) return false;
      const fontOpts = {};
      const layoutOpts = {};
      const foldingOpts = {};

      const rawFontSize = settings['editor.fontSize'] !== undefined ? settings['editor.fontSize'] : settings.fontSize;
      const fontSize = typeof rawFontSize === 'number' ? rawFontSize : Number(rawFontSize);
      if (Number.isFinite(fontSize) && fontSize > 0) {
        fontOpts.fontSize = fontSize;
      }

      const fontFamily = settings['editor.fontFamily'] !== undefined ? settings['editor.fontFamily'] : settings.fontFamily;
      if (typeof fontFamily === 'string' && fontFamily.trim().length > 0) {
        fontOpts.fontFamily = fontFamily;
      }

      const rawLineHeight = settings['editor.lineHeight'] !== undefined ? settings['editor.lineHeight'] : settings.lineHeight;
      const lineHeight = typeof rawLineHeight === 'number' ? rawLineHeight : Number(rawLineHeight);
      if (Number.isFinite(lineHeight) && lineHeight > 0) {
        fontOpts.lineHeight = lineHeight;
      }

      const rawTabSize = settings['editor.tabSize'] !== undefined ? settings['editor.tabSize'] : settings.tabSize;
      const tabSize = typeof rawTabSize === 'number' ? rawTabSize : Number(rawTabSize);
      if (Number.isFinite(tabSize) && tabSize > 0) {
        layoutOpts.tabSize = tabSize;
      }

      const wordWrap = settings['editor.wordWrap'] !== undefined ? settings['editor.wordWrap'] : settings.wordWrap;
      if (typeof wordWrap === 'string') {
        const normalized = wordWrap.trim();
        if (['off', 'on', 'wordWrapColumn', 'bounded'].includes(normalized)) {
          layoutOpts.wordWrap = normalized;
        } else if (normalized.toLowerCase() === 'wordwrapcolumn') {
          layoutOpts.wordWrap = 'wordWrapColumn';
        } else if (normalized.toLowerCase() === 'off') {
          layoutOpts.wordWrap = 'off';
        } else if (normalized.toLowerCase() === 'on') {
          layoutOpts.wordWrap = 'on';
        } else if (normalized.toLowerCase() === 'bounded') {
          layoutOpts.wordWrap = 'bounded';
        }
      } else if (typeof wordWrap === 'boolean') {
        layoutOpts.wordWrap = wordWrap ? 'on' : 'off';
      }

      const folding = settings['editor.folding'] !== undefined ? settings['editor.folding'] : settings.folding;
      if (typeof folding === 'boolean') {
        foldingOpts.folding = folding;
      } else if (typeof folding === 'string') {
        const norm = folding.trim().toLowerCase();
        if (norm === 'true' || norm === 'on') foldingOpts.folding = true;
        else if (norm === 'false' || norm === 'off') foldingOpts.folding = false;
      }

      const lineNumbers = settings['editor.lineNumbers'] !== undefined ? settings['editor.lineNumbers'] : settings.lineNumbers;
      if (typeof lineNumbers === 'string') {
        const norm = lineNumbers.trim().toLowerCase();
        if (['on', 'off', 'relative', 'interval'].includes(norm)) {
          layoutOpts.lineNumbers = norm;
        }
      } else if (typeof lineNumbers === 'boolean') {
        layoutOpts.lineNumbers = lineNumbers ? 'on' : 'off';
      }

      const cursorBlinking = settings['editor.cursorBlinking'] !== undefined ? settings['editor.cursorBlinking'] : settings.cursorBlinking;
      if (typeof cursorBlinking === 'string' && container) {
        const normBlink = cursorBlinking.trim().toLowerCase();
        if (['smooth', 'blink', 'phase', 'expand', 'solid'].includes(normBlink)) {
          container.dataset.cursorBlinking = normBlink;
        }
      }

      // Apply in separate updateOptions calls because Mythic-Editor's updateOptions
      // returns early after wordWrap/lineNumbers or fontSize/fontFamily branches.
      if (Object.keys(fontOpts).length > 0) {
        editorView.updateOptions(fontOpts);
      }
      if (Object.keys(foldingOpts).length > 0) {
        editorView.updateOptions(foldingOpts);
      }
      if (Object.keys(layoutOpts).length > 0) {
        editorView.updateOptions(layoutOpts);
      }
      return true;
    },
    setWordWrap: function(mode, column) {
      if (!editorView) return false;
      editorView.setWordWrap(mode, column);
      return true;
    },
    getWordWrap: function() {
      return editorView ? editorView.getWordWrap() : 'off';
    },
    undo: function() {
      return editorView ? editorView.undo() : false;
    },
    redo: function() {
      return editorView ? editorView.redo() : false;
    },
    setTheme: function(themeName) {
      return true;
    },
    setThemeCssVars: function(cssVars) {
      const target = container?.querySelector('.mythic-editor') || container;
      if (!target) return false;
      if (Array.isArray(window.__crestAppliedThemeVars)) {
        for (const key of window.__crestAppliedThemeVars) {
          target.style.removeProperty(key);
        }
      }
      const applied = [];
      if (cssVars && typeof cssVars === 'object') {
        for (const [k, v] of Object.entries(cssVars)) {
          if (typeof k === 'string' && k.startsWith('--mythic-') && typeof v === 'string') {
            target.style.setProperty(k, v);
            applied.push(k);
          }
        }
      }
      window.__crestAppliedThemeVars = applied;
      return true;
    }
  };

  // Mock global monaco object for compatibility with legacy queries
  window.monaco = {
    editor: {
      getEditors: function() {
        if (!editorView) return [];
        return [{
          getModel: function() {
            return {
              getLineCount: function() {
                return editorView.getBuffer().getLineCount();
              },
              getValue: function() {
                return editorView.getBuffer().getText();
              }
            };
          },
          getPosition: function() {
            const pos = editorView.getSelection().getPosition();
            return { lineNumber: pos.lineNumber, column: pos.column };
          },
          setPosition: function(pos) {
            editorView.setSelection(new Selection(pos.lineNumber, pos.column, pos.lineNumber, pos.column));
          },
          revealPositionInCenter: function(pos) {
            if (pos) {
              editorView.setSelection(new Selection(pos.lineNumber, pos.column, pos.lineNumber, pos.column));
            }
          },
          focus: function() {
            editorView.focus();
          }
        }];
      }
    }
  };

  // Boot on DOM ready
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', initMythicEditor);
  } else {
    initMythicEditor();
  }

  // Handle window resizing
  window.addEventListener('resize', () => {
    if (editorView) {
      editorView.layout();
      editorView.render();
    }
  });

})();
