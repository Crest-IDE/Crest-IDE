import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// main.js runs in the Android WebView (DOM + Mythic aliases) and has no Node
// test harness in this repo. These focused contract tests pin the exact
// dispatch wiring: language-id resolution source of truth, the
// Format Document command path, and the no-provider behavior. The
// {range, text} edit shape reaching Mythic is behaviorally covered by the
// TextEdit converter tests in lspConverters.test.mjs and the formatting
// adapter test in extHostWorker.test.mjs.

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const mainSource = fs.readFileSync(path.resolve(__dirname, '../src/main.js'), 'utf8');

function section(startMarker, endMarker) {
  const start = mainSource.indexOf(startMarker);
  assert.notEqual(start, -1, `main.js should contain: ${startMarker}`);
  const end = endMarker ? mainSource.indexOf(endMarker, start + startMarker.length) : -1;
  assert.notEqual(end, -1, `main.js should contain end marker: ${endMarker}`);
  return mainSource.slice(start, end);
}

test('invokeLanguageFeature resolves language from active document state, not an undeclared variable', () => {
  assert.equal(/\bcurrentLanguageId\b/.test(mainSource), false, 'undeclared currentLanguageId reference must be gone');

  const helper = section('function resolveActiveLanguageId()', 'function invokeLanguageFeature');
  // Primary source: the same registry-by-filename resolution getActiveDocument uses.
  assert.match(helper, /getLanguageIdByFilename\(currentFilePath\)/);
  // Fallbacks: editor view language, then plaintext.
  assert.match(helper, /editorView\.getLanguageId\(\)/);
  assert.match(helper, /return 'plaintext';/);

  const invoke = section('function invokeLanguageFeature', '// CrestEditorAPI exposed');
  assert.match(invoke, /const lang = resolveActiveLanguageId\(\);/);
});

test('language resolution follows document switching lifecycle', () => {
  const openFile = section('openFile: function', 'closeFile: function');
  const pathAssignment = openFile.indexOf('currentFilePath = filePath;');
  const languageAssignment = openFile.indexOf('editorView.setLanguage(resolvedLang);');
  assert.notEqual(pathAssignment, -1, 'openFile should set currentFilePath');
  assert.notEqual(languageAssignment, -1, 'openFile should set the editor language');
  assert.ok(pathAssignment < languageAssignment, 'path and editor language switch together in openFile');

  const closeFile = section('closeFile: function', 'renameModel: function');
  assert.match(closeFile, /currentFilePath = null;/, 'closing the active file clears dispatch state');

  const renameModel = section('renameModel: function', 'syncExternalContent: function');
  assert.match(renameModel, /currentFilePath = newPath;/, 'renaming the active file retargets resolution');
});

test('Format Document command is wired to formatActiveDocument', () => {
  const triggerAction = section('triggerAction: function', 'getLanguageId: function');
  assert.match(triggerAction, /actionId === 'editor\.action\.formatDocument'/);
  assert.match(triggerAction, /formatActiveDocument\(\)/);
  // Range formatting has no provider yet; it must not silently route to the
  // document formatter.
  assert.equal(triggerAction.includes('editor.action.formatSelection'), false);

  const formatActiveDocument = section('formatActiveDocument: async function', 'onCompletionResult: function');
  assert.match(formatActiveDocument, /invokeLanguageFeature\('formatting', 'requestDocumentFormatting'/);
  assert.match(formatActiveDocument, /applyEdits\(edits\)/, 'returned edits are applied through CrestEditorAPI.applyEdits');
});

test('no registered provider keeps the existing null/empty behavior', () => {
  const invoke = section('function invokeLanguageFeature', '// CrestEditorAPI exposed');
  assert.match(invoke, /if \(targetHandle === null\) \{\s*return Promise\.resolve\(null\);/);

  const formatActiveDocument = section('formatActiveDocument: async function', 'onCompletionResult: function');
  assert.match(formatActiveDocument, /return edits \|\| \[\];/, 'no-provider formatting resolves to an empty edit list');
});
