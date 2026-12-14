import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

test('switching to a partial theme clears old suggestion colors on the same editor', () => {
  const source = readFileSync(new URL('../src/main.js', import.meta.url), 'utf8');
  const properties = new Map([['--mythic-tab-size', '4']]);
  const editor = {
    style: {
      setProperty: (name, value) => properties.set(name, value),
      removeProperty: name => properties.delete(name),
    },
  };
  const container = { querySelector: selector => selector === '.mythic-editor' ? editor : null };
  const window = { addEventListener() {} };
  const document = { readyState: 'loading', getElementById: () => container, addEventListener() {} };
  runInNewContext(source.slice(source.indexOf('(function() {')), {
    window, document, initExtensionHostBridge() {},
  });

  const { setThemeCssVars } = window.CrestEditorAPI;
  setThemeCssVars({ '--mythic-suggest-bg': '#252526', '--mythic-symbol-class-fg': '#EE9D28' });
  assert.equal(properties.get('--mythic-symbol-class-fg'), '#EE9D28');
  setThemeCssVars({ '--mythic-suggest-bg': '#FFFFFF' });
  assert.equal(properties.get('--mythic-suggest-bg'), '#FFFFFF');
  assert.equal(properties.has('--mythic-symbol-class-fg'), false);
  setThemeCssVars({});
  assert.deepEqual([...properties], [['--mythic-tab-size', '4']]);
});
