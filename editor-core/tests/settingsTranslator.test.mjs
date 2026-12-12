import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  translateEditorSettings,
  resolveInitialEditorSettings,
} from '../src/settingsTranslator.js';

// Fixture mirroring the shape of Mythic's EDITOR_SETTING_DEFINITIONS
// (ids/types/defaults/options/ranges). The source-extraction test below
// fails if Mythic adds/removes a setting without updating this fixture.
const DEFINITIONS = [
  { id: 'editor.fontSize', type: 'int', default: 14, min: 1, max: 100 },
  { id: 'editor.fontFamily', type: 'string', default: 'ui-monospace, SFMono-Regular, Menlo, monospace' },
  { id: 'editor.tabSize', type: 'int', default: 4, min: 1, max: 32 },
  { id: 'editor.indentSize', type: 'int', default: 4, min: 1, max: 32 },
  { id: 'editor.detectIndentation', type: 'boolean', default: true },
  { id: 'editor.wordWrap', type: 'enum', default: 'off', options: ['off', 'on', 'wordWrapColumn', 'bounded'] },
  { id: 'editor.wordWrapColumn', type: 'int', default: 80, min: 1, max: 1000 },
  { id: 'editor.wrappingIndent', type: 'enum', default: 'same', options: ['none', 'same', 'indent', 'deepIndent'] },
  { id: 'editor.wordBreak', type: 'enum', default: 'normal', options: ['normal', 'keepAll'] },
  { id: 'editor.lineNumbers', type: 'enum', default: 'on', options: ['on', 'off', 'relative', 'interval'] },
  { id: 'editor.renderLineHighlight', type: 'enum', default: 'all', options: ['all', 'line', 'gutter', 'none'] },
  { id: 'editor.guides.indentation', type: 'boolean', default: true },
  { id: 'editor.guides.highlightActiveIndentation', type: 'boolean', default: true },
  { id: 'editor.folding', type: 'boolean', default: true },
  { id: 'editor.matchBrackets', type: 'enum', default: 'always', options: ['always', 'near', 'never'] },
  { id: 'editor.suggest.enabled', type: 'boolean', default: true },
  { id: 'editor.suggest.quickSuggestions', type: 'boolean', default: true },
  { id: 'editor.suggest.quickSuggestionsDelay', type: 'int', default: 10, min: 0, max: 5000 },
  { id: 'editor.suggest.wordBasedSuggestions', type: 'boolean', default: true },
  { id: 'editor.suggest.acceptSuggestionOnEnter', type: 'enum', default: 'on', options: ['on', 'smart', 'off'] },
  { id: 'editor.suggest.acceptSuggestionOnCommitCharacter', type: 'boolean', default: true },
  { id: 'editor.suggest.insertMode', type: 'enum', default: 'insert', options: ['insert', 'replace'] },
  { id: 'editor.suggest.snippetSuggestions', type: 'enum', default: 'inline', options: ['top', 'bottom', 'inline', 'none'] },
  { id: 'editor.suggest.suggestMemory', type: 'enum', default: 'first', options: ['first', 'recentlyUsed', 'recentlyUsedByPrefix'] },
  { id: 'editor.suggest.filterGraceful', type: 'boolean', default: true },
  { id: 'editor.suggest.matchOnWordStartOnly', type: 'boolean', default: true },
  { id: 'editor.suggest.localityBonus', type: 'boolean', default: false },
  { id: 'editor.suggest.reopenOnDelete', type: 'boolean', default: false },
  { id: 'editor.suggest.snippetsPreventQuickSuggestions', type: 'boolean', default: false },
  { id: 'editor.suggest.showIcons', type: 'boolean', default: true },
  { id: 'editor.suggest.showInlineDetails', type: 'boolean', default: true },
  { id: 'editor.suggest.showStatusBar', type: 'boolean', default: true },
];

const WRAPPING_INDENT = { none: 0, same: 1, indent: 2, deepIndent: 3 };
function wrappingIndentFromSetting(value) {
  if (!(value in WRAPPING_INDENT)) throw new Error(`Unknown wrappingIndent setting: ${value}`);
  return WRAPPING_INDENT[value];
}

test('fixture covers every Mythic schema id (when sibling source is present)', () => {
  const here = path.dirname(fileURLToPath(import.meta.url));
  const sourcePath = path.join(here, '..', '..', '..', 'Mythic-Editor', 'src', 'view', 'EditorSettings.ts');
  if (!fs.existsSync(sourcePath)) return; // Crest-only checkout: fixture stands alone.
  const source = fs.readFileSync(sourcePath, 'utf8');
  const sourceIds = [...source.matchAll(/id: '(editor\.[^']+)'/g)].map((m) => m[1]).sort();
  assert.deepEqual(DEFINITIONS.map((d) => d.id).sort(), sourceIds);
  assert.equal(DEFINITIONS.length, 32);
});

test('translates every definition default into the right bucket/path', () => {
  const settings = {};
  for (const def of DEFINITIONS) settings[def.id] = def.default;
  const { font, folding, layout } = translateEditorSettings(settings, DEFINITIONS, wrappingIndentFromSetting);

  assert.equal(font.fontSize, 14);
  assert.equal(font.fontFamily, 'ui-monospace, SFMono-Regular, Menlo, monospace');
  assert.equal(folding.folding, true);

  assert.equal(layout.tabSize, 4);
  assert.equal(layout.indentSize, 4);
  assert.equal(layout.detectIndentation, true);
  assert.equal(layout.wordWrap, 'off');
  assert.equal(layout.wordWrapColumn, 80);
  assert.equal(layout.wrappingIndent, 1); // converted to numeric enum
  assert.equal(layout.wordBreak, 'normal');
  assert.equal(layout.lineNumbers, 'on');
  assert.equal(layout.renderLineHighlight, 'all');
  assert.equal(layout.matchBrackets, 'always');
  assert.deepEqual(layout.guides, { indentation: true, highlightActiveIndentation: true });

  assert.equal(Object.keys(layout.suggest).length, 17);
  assert.equal(layout.suggest.quickSuggestionsDelay, 10);
  assert.equal(layout.suggest.enabled, true);
  assert.equal(layout.suggest.localityBonus, false);
});

test('preserves explicit false and 0', () => {
  const { font, folding, layout } = translateEditorSettings(
    {
      'editor.folding': false,
      'editor.detectIndentation': false,
      'editor.suggest.quickSuggestionsDelay': 0,
      'editor.suggest.enabled': false,
    },
    DEFINITIONS,
    wrappingIndentFromSetting
  );
  assert.equal(folding.folding, false);
  assert.equal(layout.detectIndentation, false);
  assert.equal(layout.suggest.quickSuggestionsDelay, 0);
  assert.equal(layout.suggest.enabled, false);
});

test('skips invalid values without coercion', () => {
  const { font, folding, layout } = translateEditorSettings(
    {
      'editor.fontSize': '20', // string must not become a number
      'editor.tabSize': 4.5, // fractional int rejected
      'editor.wordWrap': 'bogus',
      'editor.folding': 'false', // string must not become boolean
      'editor.fontFamily': '',
      'editor.unknownSetting': 123,
      'editor.theme': 'vs', // Crest-owned, not in Mythic schema
    },
    DEFINITIONS,
    wrappingIndentFromSetting
  );
  assert.deepEqual(font, {});
  assert.deepEqual(folding, {});
  assert.deepEqual(layout, {});
});

test('clamps out-of-range integers to schema bounds', () => {
  const { font, layout } = translateEditorSettings(
    { 'editor.fontSize': 500, 'editor.wordWrapColumn': 0 },
    DEFINITIONS,
    wrappingIndentFromSetting
  );
  assert.equal(font.fontSize, 100);
  assert.equal(layout.wordWrapColumn, 1);
});

test('invalid wrappingIndent is skipped, not thrown', () => {
  const { layout } = translateEditorSettings(
    { 'editor.wrappingIndent': 'bogus' },
    DEFINITIONS,
    wrappingIndentFromSetting
  );
  assert.equal(layout.wrappingIndent, undefined);
});

test('handshake registers schema before reading initial settings', () => {
  const calls = [];
  const bridge = {
    updateSettingsSchema(json) {
      calls.push(['updateSettingsSchema', JSON.parse(json).length]);
      return true;
    },
    getInitialSettings() {
      calls.push(['getInitialSettings']);
      return JSON.stringify({ 'editor.fontSize': 20, 'editor.wordWrap': 'on' });
    },
  };

  const buckets = resolveInitialEditorSettings(bridge, DEFINITIONS, wrappingIndentFromSetting);

  assert.deepEqual(calls.map((c) => c[0]), ['updateSettingsSchema', 'getInitialSettings']);
  assert.equal(calls[0][1], DEFINITIONS.length);
  assert.equal(buckets.font.fontSize, 20);
  assert.equal(buckets.layout.wordWrap, 'on');
});

test('handshake tolerates missing bridge and malformed settings JSON', () => {
  assert.deepEqual(resolveInitialEditorSettings(undefined, DEFINITIONS, wrappingIndentFromSetting), {
    font: {},
    folding: {},
    layout: {},
  });

  const bridge = {
    updateSettingsSchema: () => {
      throw new Error('native failure');
    },
    getInitialSettings: () => 'not json',
  };
  assert.deepEqual(resolveInitialEditorSettings(bridge, DEFINITIONS, wrappingIndentFromSetting), {
    font: {},
    folding: {},
    layout: {},
  });
});
