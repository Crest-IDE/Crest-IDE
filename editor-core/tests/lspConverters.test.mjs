import test from 'node:test';
import assert from 'node:assert/strict';

import {
  ExtHostLsp,
  buildLspClientCapabilities,
  buildLspInitializeParams,
  crestPositionToLspPosition,
  crestRangeToLspRange,
  convertLspDiagnostics,
  fileUriToPath,
  lspCompletionItemKindToMythic,
  lspCompletionItemToMythic,
  lspCompletionResultToMythic,
  lspCompletionTriggerKindToMythic,
  lspPositionToCrestPosition,
  lspRangeToCrestRange,
  lspTextEditToMythicTextEdit,
  lspTextEditsToMythicTextEdits,
  mythicCompletionItemKindToLsp,
  mythicCompletionTriggerKindToLsp,
  normalizeAndroidPath,
  parseTextDocumentSyncCapability,
  pathToFileUri
} from '../src/extensions/worker/extHostLsp.js';
import { RpcProtocol } from '../src/extensions/worker/rpcProtocol.js';
import { ExtHostDiagnostics } from '../src/extensions/worker/extHostDiagnostics.js';
import { ExtHostLanguageFeatures } from '../src/extensions/worker/extHostLanguageFeatures.js';

test('URI: pathToFileUri percent-encodes spaces, #, ? and % and round-trips', () => {
  const path = '/data/data/com.crestide/files/workspace/a % b#c?.txt';
  const uri = pathToFileUri(path);
  assert.equal(uri, 'file:///data/data/com.crestide/files/workspace/a%20%25%20b%23c%3F.txt');
  assert.equal(fileUriToPath(uri), path);
});

test('URI: unicode and emoji paths round-trip through percent-encoding', () => {
  const path = '/tmp/नमस्ते 🚀.txt';
  const uri = pathToFileUri(path);
  assert.match(uri, /%F0%9F%9A%80/); // rocket, UTF-8 percent-encoded
  assert.match(uri, /%E0%A4%A8/); // first Devanagari code point
  assert.equal(fileUriToPath(uri), path);
});

test('URI: root and ordinary absolute paths', () => {
  assert.equal(pathToFileUri('/'), 'file:///');
  assert.equal(fileUriToPath('file:///'), '/');
  assert.equal(pathToFileUri('/tmp/a.txt'), 'file:///tmp/a.txt');
  assert.equal(fileUriToPath('file:///tmp/a.txt'), '/tmp/a.txt');
  // Backslash is a valid POSIX filename character, not a separator.
  assert.equal(fileUriToPath(pathToFileUri('/tmp/back\\slash.txt')), '/tmp/back\\slash.txt');
});

test('URI: Android /data/user/0 canonicalizes to /data/data in both directions', () => {
  assert.equal(normalizeAndroidPath('/data/user/0'), '/data/data');
  assert.equal(normalizeAndroidPath('/data/user/0/com.crestide/files/x.py'), '/data/data/com.crestide/files/x.py');
  assert.equal(normalizeAndroidPath('/data/user/01/x.py'), '/data/user/01/x.py');
  assert.equal(normalizeAndroidPath('/data/data/com.crestide/x.py'), '/data/data/com.crestide/x.py');

  assert.equal(
    pathToFileUri('/data/user/0/com.crestide/files/workspace/x.py'),
    'file:///data/data/com.crestide/files/workspace/x.py'
  );
  assert.equal(
    fileUriToPath('file:///data/user/0/com.crestide/files/workspace/x.py'),
    '/data/data/com.crestide/files/workspace/x.py'
  );
});

test('URI: fileUriToPath accepts empty/localhost authority and validates scheme/authority', () => {
  assert.equal(fileUriToPath('file://localhost/data/data/x.py'), '/data/data/x.py');
  assert.equal(fileUriToPath('FILE:///tmp/x.py'), '/tmp/x.py');
  assert.equal(fileUriToPath('file:/tmp/x.py'), '/tmp/x.py');

  assert.throws(() => fileUriToPath('https://example.test/x.py'), /Expected a file URI/);
  assert.throws(() => fileUriToPath('untitled:Untitled-1'), /Expected a file URI/);
  assert.throws(() => fileUriToPath('file://server/share/x.py'), /Unsupported file URI authority/);
  assert.throws(() => fileUriToPath('file:relative/x.py'), /absolute path/);
  assert.throws(() => fileUriToPath('file:///tmp/x.py?version=1'), /query or fragment/);
  assert.throws(() => fileUriToPath('file:///tmp/x.py#frag'), /query or fragment/);
  assert.throws(() => fileUriToPath(''), TypeError);
  assert.throws(() => fileUriToPath(null), TypeError);
  assert.throws(() => fileUriToPath(42), TypeError);
});

test('URI: invalid percent-encoding, encoded slash and NUL are rejected', () => {
  assert.throws(() => fileUriToPath('file:///tmp/%ZZ.txt'), /Invalid percent-encoding/);
  assert.throws(() => fileUriToPath('file:///tmp/a%2Fb.txt'), /Encoded slash or NUL/);
  assert.throws(() => fileUriToPath('file:///tmp/a%00b.txt'), /Encoded slash or NUL/);
});

test('URI: pathToFileUri rejects empty, relative and UNC-style paths', () => {
  assert.throws(() => pathToFileUri(''), TypeError);
  assert.throws(() => pathToFileUri(null), TypeError);
  assert.throws(() => pathToFileUri(42), TypeError);
  assert.throws(() => pathToFileUri('relative/x.py'), /absolute POSIX path/);
  assert.throws(() => pathToFileUri('//server/share/x.py'), /UNC\/authority/);
});

test('Position: LSP <-> Crest/Mythic is exactly +/-1 with UTF-16 columns', () => {
  assert.deepEqual(lspPositionToCrestPosition({ line: 0, character: 0 }), { lineNumber: 1, column: 1 });
  assert.deepEqual(crestPositionToLspPosition({ lineNumber: 1, column: 1 }), { line: 0, character: 0 });

  // 'a😀b': the emoji is one code point but two UTF-16 code units, so the
  // following 'b' is LSP character 3 / Crest column 4.
  assert.deepEqual(lspPositionToCrestPosition({ line: 0, character: 3 }), { lineNumber: 1, column: 4 });
  assert.deepEqual(crestPositionToLspPosition({ lineNumber: 1, column: 4 }), { line: 0, character: 3 });

  assert.deepEqual(
    crestPositionToLspPosition(lspPositionToCrestPosition({ line: 41, character: 17 })),
    { line: 41, character: 17 }
  );
});

test('Position: invalid, fractional and negative inputs clamp to document start', () => {
  assert.deepEqual(lspPositionToCrestPosition(null), { lineNumber: 1, column: 1 });
  assert.deepEqual(lspPositionToCrestPosition(undefined), { lineNumber: 1, column: 1 });
  assert.deepEqual(lspPositionToCrestPosition({}), { lineNumber: 1, column: 1 });
  assert.deepEqual(lspPositionToCrestPosition({ line: -3, character: -2 }), { lineNumber: 1, column: 1 });
  assert.deepEqual(lspPositionToCrestPosition({ line: 1.9, character: 2.9 }), { lineNumber: 2, column: 3 });
  assert.deepEqual(lspPositionToCrestPosition({ line: NaN, character: Infinity }), { lineNumber: 1, column: 1 });

  assert.deepEqual(crestPositionToLspPosition(null), { line: 0, character: 0 });
  assert.deepEqual(crestPositionToLspPosition({ lineNumber: 0, column: 0 }), { line: 0, character: 0 });
  assert.deepEqual(crestPositionToLspPosition({ lineNumber: 2.9, column: 3.9 }), { line: 1, character: 2 });
});

test('Range: round-trips, empty ranges and reversed ranges normalize', () => {
  const lspRange = { start: { line: 0, character: 4 }, end: { line: 2, character: 0 } };
  const crestRange = { startLineNumber: 1, startColumn: 5, endLineNumber: 3, endColumn: 1 };
  assert.deepEqual(lspRangeToCrestRange(lspRange), crestRange);
  assert.deepEqual(crestRangeToLspRange(crestRange), lspRange);

  const empty = { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 };
  assert.deepEqual(lspRangeToCrestRange(null), empty);
  assert.deepEqual(crestRangeToLspRange(empty), { start: { line: 0, character: 0 }, end: { line: 0, character: 0 } });

  assert.deepEqual(
    lspRangeToCrestRange({ start: { line: 2, character: 1 }, end: { line: 0, character: 4 } }),
    { startLineNumber: 1, startColumn: 5, endLineNumber: 3, endColumn: 2 }
  );
  assert.deepEqual(
    crestRangeToLspRange({ startLineNumber: 3, startColumn: 2, endLineNumber: 1, endColumn: 5 }),
    { start: { line: 0, character: 4 }, end: { line: 2, character: 1 } }
  );
});

test('Diagnostics: severity/range convert and tags, codeDescription, relatedInformation survive', () => {
  const [diag, minimal] = convertLspDiagnostics([
    {
      range: { start: { line: 0, character: 4 }, end: { line: 0, character: 9 } },
      severity: 1,
      source: 'mock-lsp',
      code: { value: 123 },
      message: 'bad thing',
      tags: [1, 2, 2, 99, 'x'],
      codeDescription: { href: 'https://example.test/rule' },
      relatedInformation: [
        {
          location: {
            uri: 'file:///ws/a%20b.py',
            range: { start: { line: 1, character: 0 }, end: { line: 1, character: 3 } }
          },
          message: 'see here'
        },
        {
          location: {
            uri: 'untitled:Untitled-1',
            range: { start: { line: 0, character: 0 }, end: { line: 0, character: 1 } }
          },
          message: 'other scheme is preserved raw'
        },
        { message: 'missing location is skipped' }
      ]
    },
    {}
  ]);

  assert.deepEqual(diag, {
    severity: 8,
    message: 'bad thing',
    startLineNumber: 1,
    startColumn: 5,
    endLineNumber: 1,
    endColumn: 10,
    source: 'mock-lsp',
    code: '123',
    tags: [1, 2],
    codeDescription: { href: 'https://example.test/rule' },
    relatedInformation: [
      {
        uri: '/ws/a b.py',
        range: { startLineNumber: 2, startColumn: 1, endLineNumber: 2, endColumn: 4 },
        message: 'see here'
      },
      {
        uri: 'untitled:Untitled-1',
        range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 2 },
        message: 'other scheme is preserved raw'
      }
    ]
  });

  assert.equal(minimal.severity, 8);
  assert.deepEqual(
    [minimal.startLineNumber, minimal.startColumn, minimal.endLineNumber, minimal.endColumn],
    [1, 1, 1, 1]
  );
  assert.equal('tags' in minimal, false);
  assert.equal('codeDescription' in minimal, false);
  assert.equal('relatedInformation' in minimal, false);
  assert.deepEqual(convertLspDiagnostics(undefined), []);
});

test('Diagnostics: DiagnosticCollection normalization preserves optional fields in RPC payload', () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const diagnostics = new ExtHostDiagnostics(rpc);
  const collection = diagnostics.createDiagnosticCollection('ext.test', 'tok', 'linter');

  collection.set('/ws/a b.py', [{
    severity: 4,
    message: 'warn',
    startLineNumber: 2,
    startColumn: 1,
    endLineNumber: 2,
    endColumn: 4,
    source: 'mock',
    code: 'W1',
    tags: [2, 2, 7],
    codeDescription: { href: 'https://example.test/w1' },
    relatedInformation: [{
      uri: '/ws/a b.py',
      range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 3 },
      message: 'defined here'
    }]
  }]);

  const change = sent.find((m) => m.method === 'changeMany');
  assert.ok(change, 'changeMany RPC should be sent');
  const marker = change.params.entries[0].markers[0];
  assert.deepEqual(marker.tags, [2]);
  assert.deepEqual(marker.codeDescription, { href: 'https://example.test/w1' });
  assert.deepEqual(marker.relatedInformation, [{
    uri: '/ws/a b.py',
    range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 3 },
    message: 'defined here'
  }]);
  collection.dispose();
});

test('Completion kinds: LSP <-> Mythic tables, EnumMember and unknown fallbacks', () => {
  const expectedLspToMythic = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 12, 20, 21, 22, 23, 24];
  expectedLspToMythic.forEach((mythic, index) => {
    assert.equal(lspCompletionItemKindToMythic(index + 1), mythic, `LSP kind ${index + 1}`);
  });

  const expectedMythicToLsp = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 10, 21, 22, 23, 24, 25];
  expectedMythicToLsp.forEach((lsp, index) => {
    assert.equal(mythicCompletionItemKindToLsp(index), lsp, `Mythic kind ${index}`);
  });

  for (const invalid of [0, 26, -1, 1.5, NaN, undefined, 'x']) {
    assert.equal(lspCompletionItemKindToMythic(invalid), 9, `invalid LSP kind ${String(invalid)} -> Property`);
  }
  for (const invalid of [-1, 25, 99, 1.5, NaN, undefined, 'x']) {
    assert.equal(mythicCompletionItemKindToLsp(invalid), 10, `invalid Mythic kind ${String(invalid)} -> Property`);
  }

  // Round-trip is exact for every LSP kind Mythic can represent
  // (LSP 20 EnumMember is the one kind with no Mythic equivalent).
  for (const lspKind of [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 21, 22, 23, 24, 25]) {
    assert.equal(mythicCompletionItemKindToLsp(lspCompletionItemKindToMythic(lspKind)), lspKind);
  }
});

test('Completion trigger kinds: LSP <-> Mythic with safe fallbacks', () => {
  assert.equal(lspCompletionTriggerKindToMythic(1), 0);
  assert.equal(lspCompletionTriggerKindToMythic(2), 1);
  assert.equal(lspCompletionTriggerKindToMythic(3), 2);
  for (const invalid of [0, 4, 99, NaN, undefined]) {
    assert.equal(lspCompletionTriggerKindToMythic(invalid), 0);
  }

  assert.equal(mythicCompletionTriggerKindToLsp(0), 1);
  assert.equal(mythicCompletionTriggerKindToLsp(1), 2);
  assert.equal(mythicCompletionTriggerKindToLsp(2), 3);
  for (const invalid of [3, 99, NaN, undefined]) {
    assert.equal(mythicCompletionTriggerKindToLsp(invalid), 1);
  }
});

test('TextEdit: basic and multiple LSP edits convert range and newText to Mythic text', () => {
  assert.deepEqual(
    lspTextEditToMythicTextEdit({
      range: { start: { line: 0, character: 4 }, end: { line: 0, character: 9 } },
      newText: 'hello'
    }),
    {
      range: { startLineNumber: 1, startColumn: 5, endLineNumber: 1, endColumn: 10 },
      text: 'hello'
    }
  );

  assert.deepEqual(
    lspTextEditsToMythicTextEdits([
      { range: { start: { line: 0, character: 0 }, end: { line: 0, character: 1 } }, newText: 'A' },
      { range: { start: { line: 1, character: 2 }, end: { line: 1, character: 2 } }, newText: 'inserted' }
    ]),
    [
      { range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 2 }, text: 'A' },
      { range: { startLineNumber: 2, startColumn: 3, endLineNumber: 2, endColumn: 3 }, text: 'inserted' }
    ]
  );
  assert.deepEqual(lspTextEditsToMythicTextEdits([]), []);

  // Existing Crest formatting-provider shape (flat range + newText) is accepted too.
  assert.deepEqual(
    lspTextEditToMythicTextEdit({
      range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 },
      newText: 'x = 1'
    }),
    {
      range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 },
      text: 'x = 1'
    }
  );
});

test('TextEdit: unicode replacement preserved exactly, empty-string deletion valid, multiline range converts', () => {
  const converted = lspTextEditToMythicTextEdit({
    range: { start: { line: 0, character: 3 }, end: { line: 1, character: 2 } },
    newText: 'नमस्ते 🚀\nsecond\tline'
  });
  assert.equal(converted.text, 'नमस्ते 🚀\nsecond\tline');
  assert.deepEqual(converted.range, {
    startLineNumber: 1, startColumn: 4, endLineNumber: 2, endColumn: 3
  });

  assert.deepEqual(
    lspTextEditToMythicTextEdit({
      range: { start: { line: 0, character: 0 }, end: { line: 0, character: 5 } },
      newText: ''
    }),
    { range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 6 }, text: '' }
  );
});

test('TextEdit: missing/non-string newText and missing/invalid ranges are rejected', () => {
  const validRange = { start: { line: 0, character: 0 }, end: { line: 0, character: 1 } };
  assert.throws(() => lspTextEditToMythicTextEdit({ range: validRange }), /newText must be a string/);
  assert.throws(() => lspTextEditToMythicTextEdit({ range: validRange, newText: 42 }), /newText must be a string/);
  assert.throws(() => lspTextEditToMythicTextEdit({ range: validRange, newText: null }), /newText must be a string/);

  assert.throws(() => lspTextEditToMythicTextEdit({ newText: 'x' }), /range must be an object/);
  assert.throws(() => lspTextEditToMythicTextEdit({ range: null, newText: 'x' }), /range must be an object/);
  assert.throws(
    () => lspTextEditToMythicTextEdit({ range: { start: { line: 0, character: 0 } }, newText: 'x' }),
    /finite start\/end/
  );
  assert.throws(
    () => lspTextEditToMythicTextEdit({
      range: { start: { line: 'a', character: 0 }, end: { line: 0, character: 1 } },
      newText: 'x'
    }),
    /finite start\/end/
  );
  assert.throws(
    () => lspTextEditToMythicTextEdit({
      range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1 },
      newText: 'x'
    }),
    /finite/
  );
  assert.throws(() => lspTextEditToMythicTextEdit(null), /must be an object/);
  assert.throws(() => lspTextEditsToMythicTextEdits('not-an-array'), /must be an array/);
  assert.throws(() => lspTextEditsToMythicTextEdits([null]), /must be an object/);
});

test('TextEdit: input objects are not mutated and outputs are fresh objects', () => {
  const input = {
    range: { start: { line: 0, character: 0 }, end: { line: 0, character: 3 } },
    newText: 'abc'
  };
  const snapshot = JSON.parse(JSON.stringify(input));
  Object.freeze(input.range.start);
  Object.freeze(input.range.end);
  Object.freeze(input.range);
  Object.freeze(input);

  const output = lspTextEditToMythicTextEdit(input);
  assert.deepEqual(input, snapshot);
  assert.notEqual(output.range, input.range);
  assert.equal(output.text, 'abc');
});

test('DocumentFormattingAdapter rejects malformed edits instead of producing empty text', async () => {
  const sent = [];
  const rpc = new RpcProtocol((raw) => sent.push(JSON.parse(raw)));
  const diagnostics = new ExtHostDiagnostics(rpc);
  const features = new ExtHostLanguageFeatures(rpc, diagnostics, null);
  const api = features.createApi('ext.fmt', 'tok');
  const disposable = api.registerDocumentFormattingEditProvider('python', {
    provideDocumentFormattingEdits() {
      // Missing newText: previously coerced to '' (silent deletion).
      return [{ range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 } }];
    }
  });
  const handle = sent.find((m) => m.method === 'registerDocumentFormattingProvider')?.params.handle;
  assert.ok(handle >= 1);

  await features.provideDocumentFormattingEdits({
    id: 'fmt_bad',
    extensionId: 'ext.fmt',
    params: { handle, uri: '/ws/x.py', options: { tabSize: 4, insertSpaces: true } }
  });
  const response = sent.find((m) => m.id === 'fmt_bad');
  assert.ok(response?.error, 'malformed formatting edit should produce an error response');
  assert.match(response.error.message, /newText/);
  disposable.dispose();
});

test('CompletionItem: basic fields, labelDetails, kind mapping and unknown kinds', () => {
  assert.deepEqual(
    lspCompletionItemToMythic({
      label: 'print',
      kind: 3,
      detail: 'function print(...)',
      sortText: '0001print',
      filterText: 'print',
      preselect: true
    }),
    {
      label: 'print',
      kind: 2,
      detail: 'function print(...)',
      sortText: '0001print',
      filterText: 'print',
      preselect: true
    }
  );

  assert.deepEqual(
    lspCompletionItemToMythic({
      label: 'myFunc',
      labelDetails: { detail: '(x: number)', description: 'mod.util' },
      kind: 3
    }).label,
    { label: 'myFunc', detail: '(x: number)', description: 'mod.util' }
  );

  assert.equal(lspCompletionItemToMythic({ label: 'x', kind: 999 }).kind, 9, 'unknown LSP kind -> Mythic Property');
  assert.equal('kind' in lspCompletionItemToMythic({ label: 'x' }), false, 'missing kind stays unset');
  assert.equal(lspCompletionItemToMythic({ label: 'x', preselect: false }).preselect, false);
});

test('CompletionItem: documentation string, markdown and escaped plaintext', () => {
  assert.equal(lspCompletionItemToMythic({ label: 'a', documentation: 'plain docs' }).documentation, 'plain docs');
  assert.deepEqual(
    lspCompletionItemToMythic({ label: 'a', documentation: { kind: 'markdown', value: '**bold**\n\n```py\nx=1\n```' } }).documentation,
    { value: '**bold**\n\n```py\nx=1\n```' }
  );
  assert.deepEqual(
    lspCompletionItemToMythic({ label: 'a', documentation: { kind: 'plaintext', value: 'a *b* [c](d) #tag' } }).documentation,
    { value: 'a \\*b\\* \\[c\\]\\(d\\) \\#tag' }
  );
  const unknown = lspCompletionItemToMythic({ label: 'a', documentation: { kind: 'richtext', value: 'x' } }).documentation;
  assert.match(String(unknown), /Unsupported Markup content/);
  assert.equal('documentation' in lspCompletionItemToMythic({ label: 'a' }), false);
});

test('CompletionItem: insertText formats map to Mythic snippet rule only for Snippet', () => {
  const plain = lspCompletionItemToMythic({ label: 'p', insertText: 'print($0)', insertTextFormat: 1 });
  assert.equal(plain.insertText, 'print($0)');
  assert.equal('insertTextRules' in plain, false);

  const snippet = lspCompletionItemToMythic({ label: 's', insertText: 'func ${1:name}($0)', insertTextFormat: 2 });
  assert.equal(snippet.insertText, 'func ${1:name}($0)');
  assert.equal(snippet.insertTextRules, 4, 'InsertTextRule.InsertAsSnippet');

  const unset = lspCompletionItemToMythic({ label: 'u', insertText: 'x' });
  assert.equal('insertTextRules' in unset, false);
});

test('CompletionItem: TextEdit and InsertReplaceEdit preserve ranges and replacement text', () => {
  assert.deepEqual(
    lspCompletionItemToMythic({
      label: 'oldName',
      textEdit: {
        range: { start: { line: 0, character: 4 }, end: { line: 0, character: 11 } },
        newText: 'newName(${1:arg})'
      },
      insertTextFormat: 2
    }),
    {
      label: 'oldName',
      insertText: 'newName(${1:arg})',
      insertTextRules: 4,
      range: { startLineNumber: 1, startColumn: 5, endLineNumber: 1, endColumn: 12 }
    }
  );

  assert.deepEqual(
    lspCompletionItemToMythic({
      label: 'both',
      textEdit: {
        insert: { start: { line: 0, character: 4 }, end: { line: 0, character: 4 } },
        replace: { start: { line: 0, character: 4 }, end: { line: 0, character: 7 } },
        newText: 'both()'
      }
    }).range,
    {
      insert: { startLineNumber: 1, startColumn: 5, endLineNumber: 1, endColumn: 5 },
      replace: { startLineNumber: 1, startColumn: 5, endLineNumber: 1, endColumn: 8 }
    }
  );
});

test('CompletionItem: multiple additionalTextEdits convert with ranges and text preserved', () => {
  const converted = lspCompletionItemToMythic({
    label: 'importThing',
    insertText: 'thing',
    additionalTextEdits: [
      {
        range: { start: { line: 0, character: 0 }, end: { line: 0, character: 0 } },
        newText: 'import { thing } from "./thing";\n'
      },
      {
        range: { start: { line: 2, character: 1 }, end: { line: 2, character: 4 } },
        newText: 'thing'
      }
    ]
  });
  assert.deepEqual(converted.additionalTextEdits, [
    {
      range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 },
      text: 'import { thing } from "./thing";\n'
    },
    {
      range: { startLineNumber: 3, startColumn: 2, endLineNumber: 3, endColumn: 5 },
      text: 'thing'
    }
  ]);
});

test('CompletionItem: deprecated/tags, commitCharacters copy and opaque data preservation', () => {
  assert.deepEqual(lspCompletionItemToMythic({ label: 'old', deprecated: true }).tags, [1]);
  assert.deepEqual(lspCompletionItemToMythic({ label: 'old', tags: [1, 1, 99] }).tags, [1]);
  assert.equal('tags' in lspCompletionItemToMythic({ label: 'x', tags: [99] }), false);

  const commitCharacters = ['.', '('];
  const withCommit = lspCompletionItemToMythic({ label: 'x', commitCharacters });
  assert.deepEqual(withCommit.commitCharacters, ['.', '(']);
  assert.notEqual(withCommit.commitCharacters, commitCharacters, 'commitCharacters array is copied');

  const data = { resolveId: 42, nested: { ok: true } };
  const withData = lspCompletionItemToMythic({ label: 'x', data });
  assert.equal(withData.data, data, 'opaque data preserved by reference, unmutated');
});

test('CompletionResult: bare array, CompletionList incomplete mapping, null/undefined', () => {
  const bare = lspCompletionResultToMythic([
    { label: 'a', kind: 6 },
    { label: 'b' }
  ]);
  assert.ok(Array.isArray(bare));
  assert.equal(bare[0].label, 'a');
  assert.equal(bare[0].kind, 5, 'LSP Variable(6) -> Mythic Variable(5)');
  assert.equal(bare[1].label, 'b');

  assert.deepEqual(
    lspCompletionResultToMythic({ items: [{ label: 'a' }], isIncomplete: true }),
    { suggestions: [{ label: 'a' }], incomplete: true }
  );
  assert.deepEqual(
    lspCompletionResultToMythic({ items: [{ label: 'a' }] }),
    { suggestions: [{ label: 'a' }], incomplete: false }
  );

  assert.equal(lspCompletionResultToMythic(null), undefined);
  assert.equal(lspCompletionResultToMythic(undefined), undefined);
});

test('CompletionItem: malformed items and edits are rejected', () => {
  assert.throws(() => lspCompletionItemToMythic(null), /must be an object/);
  assert.throws(() => lspCompletionItemToMythic({ kind: 3 }), /label must be a string/);
  assert.throws(
    () => lspCompletionItemToMythic({ label: 'x', textEdit: { range: { start: { line: 0, character: 0 }, end: { line: 0, character: 1 } } } }),
    /newText must be a string/
  );
  assert.throws(
    () => lspCompletionItemToMythic({ label: 'x', textEdit: { insert: { start: { line: 0, character: 0 }, end: { line: 0, character: 0 } }, newText: 'y' } }),
    /range must be|finite|must have/
  );
  assert.throws(
    () => lspCompletionItemToMythic({ label: 'x', additionalTextEdits: [{ range: { start: { line: 0, character: 0 }, end: { line: 0, character: 1 } } }] }),
    /newText must be a string/
  );
  assert.throws(() => lspCompletionItemToMythic({ label: 'x', additionalTextEdits: 'nope' }), /must be an array/);
  assert.throws(() => lspCompletionResultToMythic({ items: 'nope' }), /items must be an array/);
  assert.throws(() => lspCompletionResultToMythic('nope'), /Completion result must be/);
});

test('CompletionItem: frozen input converts without mutation and outputs fresh objects', () => {
  const data = Object.freeze({ id: 7 });
  const input = {
    label: 'frozenItem',
    kind: 3,
    textEdit: {
      range: { start: { line: 0, character: 0 }, end: { line: 0, character: 5 } },
      newText: 'replaced'
    },
    additionalTextEdits: [
      { range: { start: { line: 0, character: 0 }, end: { line: 0, character: 0 } }, newText: 'hdr\n' }
    ],
    commitCharacters: ['.'],
    data
  };
  const snapshot = JSON.parse(JSON.stringify(input));
  const freezeDeep = (value) => {
    if (value && typeof value === 'object') {
      Object.values(value).forEach(freezeDeep);
      Object.freeze(value);
    }
    return value;
  };
  freezeDeep(input);

  const output = lspCompletionItemToMythic(input);
  assert.deepEqual(JSON.parse(JSON.stringify(input)), snapshot);
  assert.notEqual(output, input);
  assert.notEqual(output.range, input.textEdit.range);
  assert.equal(output.data, data);
  assert.equal(output.insertText, 'replaced');
  assert.equal(output.additionalTextEdits[0].text, 'hdr\n');
});

test('Completion defaults: editRange applies only without item textEdit (simple range)', () => {
  const converted = lspCompletionResultToMythic({
    items: [
      { label: 'foo', textEditText: 'foo()' },
      { label: 'bar' },
      {
        label: 'ownEdit',
        textEdit: {
          range: { start: { line: 0, character: 0 }, end: { line: 0, character: 3 } },
          newText: 'itemWin'
        },
        textEditText: 'defaultIgnored'
      }
    ],
    itemDefaults: {
      editRange: { start: { line: 0, character: 2 }, end: { line: 0, character: 5 } }
    }
  });

  assert.deepEqual(converted.suggestions[0], {
    label: 'foo',
    insertText: 'foo()',
    range: { startLineNumber: 1, startColumn: 3, endLineNumber: 1, endColumn: 6 }
  });
  // No textEditText and no insertText: upstream precedence uses the label.
  assert.equal(converted.suggestions[1].insertText, 'bar');
  assert.deepEqual(converted.suggestions[1].range, {
    startLineNumber: 1, startColumn: 3, endLineNumber: 1, endColumn: 6
  });
  // Item textEdit wins over the default range entirely.
  assert.deepEqual(converted.suggestions[2], {
    label: 'ownEdit',
    insertText: 'itemWin',
    range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 }
  });
});

test('Completion defaults: InsertReplace editRange preserves both ranges', () => {
  const converted = lspCompletionResultToMythic({
    items: [{ label: 'ir', textEditText: 'IR()' }],
    itemDefaults: {
      editRange: {
        insert: { start: { line: 0, character: 1 }, end: { line: 0, character: 1 } },
        replace: { start: { line: 0, character: 1 }, end: { line: 0, character: 4 } }
      }
    }
  });
  assert.deepEqual(converted.suggestions[0].range, {
    insert: { startLineNumber: 1, startColumn: 2, endLineNumber: 1, endColumn: 2 },
    replace: { startLineNumber: 1, startColumn: 2, endLineNumber: 1, endColumn: 5 }
  });
  assert.equal(converted.suggestions[0].insertText, 'IR()');
});

test('Completion defaults: insertTextFormat fallback, item value takes precedence', () => {
  const withDefault = lspCompletionResultToMythic({
    items: [
      { label: 'a', insertText: 'f($0)' },
      { label: 'b', insertText: 'g($0)', insertTextFormat: 1 },
      { label: 'c', insertText: 'h($0)', insertTextFormat: 2 }
    ],
    itemDefaults: { insertTextFormat: 2 }
  });
  assert.equal(withDefault.suggestions[0].insertTextRules, 4, 'default Snippet applies');
  assert.equal('insertTextRules' in withDefault.suggestions[1], false, 'item PlainText overrides default Snippet');
  assert.equal(withDefault.suggestions[2].insertTextRules, 4, 'item Snippet kept');

  const plainDefault = lspCompletionResultToMythic({
    items: [{ label: 'd', insertText: 'x($0)' }],
    itemDefaults: { insertTextFormat: 1 }
  });
  assert.equal('insertTextRules' in plainDefault.suggestions[0], false);
});

test('Completion defaults: commitCharacters Replace (item wins, absent inherits, empty wins)', () => {
  const converted = lspCompletionResultToMythic({
    items: [
      { label: 'inherit' },
      { label: 'own', commitCharacters: ['('] },
      { label: 'none', commitCharacters: [] }
    ],
    itemDefaults: { commitCharacters: ['.'] }
  });
  assert.deepEqual(converted.suggestions[0].commitCharacters, ['.']);
  assert.deepEqual(converted.suggestions[1].commitCharacters, ['(']);
  assert.deepEqual(converted.suggestions[2].commitCharacters, [], 'explicit empty replaces the default');
});

test('Completion defaults: commitCharacters Merge deduplicates preserving order', () => {
  const converted = lspCompletionResultToMythic({
    items: [{ label: 'm', commitCharacters: ['(', '['] }],
    itemDefaults: { commitCharacters: ['.', '('] },
    applyKind: { commitCharacters: 2 }
  });
  assert.deepEqual(converted.suggestions[0].commitCharacters, ['.', '(', '[']);
});

test('Completion defaults: data Replace (item wins, absent/null inherit)', () => {
  const defaultData = { a: 1 };
  const itemData = { b: 2 };
  const converted = lspCompletionResultToMythic({
    items: [
      { label: 'own', data: itemData },
      { label: 'inherit' },
      { label: 'nulldata', data: null }
    ],
    itemDefaults: { data: defaultData }
  });
  assert.equal(converted.suggestions[0].data, itemData);
  assert.equal(converted.suggestions[1].data, defaultData);
  assert.equal(converted.suggestions[2].data, defaultData, 'null item data falls back to default under Replace');
});

test('Completion defaults: data Merge shallow-merges and null/undefined item values do not overwrite', () => {
  const defaultData = { a: 1, b: 2, nested: { x: 1 } };
  const converted = lspCompletionResultToMythic({
    items: [{
      label: 'merged',
      data: { b: 20, c: 30, nested: { y: 2 }, gone: null, undef: undefined }
    }],
    itemDefaults: { data: defaultData },
    applyKind: { data: 2 }
  });
  const merged = converted.suggestions[0].data;
  assert.deepEqual(merged, { a: 1, b: 20, c: 30, nested: { y: 2 } }, 'shallow merge, nested replaced not deep-merged');
  assert.equal('gone' in merged, false);
  assert.equal('undef' in merged, false);
  assert.notEqual(merged, defaultData);
  assert.deepEqual(defaultData, { a: 1, b: 2, nested: { x: 1 } }, 'default data object is not mutated');
});

test('Completion defaults: frozen list converts without mutating inputs', () => {
  const freezeDeep = (value) => {
    if (value && typeof value === 'object') {
      Object.values(value).forEach(freezeDeep);
      Object.freeze(value);
    }
    return value;
  };
  const list = freezeDeep({
    items: [{ label: 'frozen', textEditText: 'fz()', data: { b: 2 } }],
    itemDefaults: {
      editRange: { start: { line: 0, character: 0 }, end: { line: 0, character: 3 } },
      commitCharacters: ['.'],
      data: { a: 1 }
    },
    applyKind: { data: 2 }
  });
  const snapshot = JSON.parse(JSON.stringify(list));

  const converted = lspCompletionResultToMythic(list);
  assert.equal(converted.suggestions[0].insertText, 'fz()');
  assert.deepEqual(converted.suggestions[0].range, {
    startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4
  });
  assert.deepEqual(converted.suggestions[0].data, { a: 1, b: 2 });
  assert.deepEqual(JSON.parse(JSON.stringify(list)), snapshot, 'frozen input list unchanged');
});

test('Completion defaults capability advertises exactly the supported itemDefaults keys', () => {
  const params = buildLspInitializeParams({ rootPath: '/ws' });
  assert.deepEqual(params.capabilities.textDocument.completion.completionList, {
    itemDefaults: ['commitCharacters', 'editRange', 'insertTextFormat', 'data'],
    applyKindSupport: true
  });
  assert.equal(
    params.capabilities.textDocument.completion.completionList.itemDefaults.includes('insertTextMode'),
    false,
    'unsupported insertTextMode default must not be advertised'
  );
});

test('Initialize params: central capabilities force utf-16 and rootPath converts to rootUri/workspaceFolders', () => {
  const forced = buildLspClientCapabilities({
    general: { positionEncodings: ['utf-8', 'utf-32', 'utf-16'] },
    textDocument: { hover: { dynamicRegistration: false } }
  });
  assert.deepEqual(forced.general.positionEncodings, ['utf-16'], 'utf-8/utf-32 overrides are stripped');
  assert.equal(forced.textDocument.synchronization.didSave, true, 'defaults survive one-level overrides');
  assert.deepEqual(forced.textDocument.hover, { dynamicRegistration: false });

  const params = buildLspInitializeParams({
    rootPath: '/data/user/0/com.crestide/files/workspace',
    processId: 1234
  });
  assert.equal(params.processId, 1234);
  assert.deepEqual(params.clientInfo, { name: 'Crest-IDE', version: '1.0.0' });
  assert.equal(params.rootUri, 'file:///data/data/com.crestide/files/workspace');
  assert.deepEqual(params.workspaceFolders, [{
    uri: 'file:///data/data/com.crestide/files/workspace',
    name: 'workspace'
  }]);
  assert.deepEqual(params.capabilities.general.positionEncodings, ['utf-16']);

  const explicit = buildLspInitializeParams({
    rootUri: 'file:///ws/one',
    workspaceFolders: [{ uri: 'file:///ws/two', name: 'two' }],
    clientInfo: { name: 'custom-client' }
  });
  assert.equal(explicit.processId, null);
  assert.deepEqual(explicit.clientInfo, { name: 'custom-client' });
  assert.deepEqual(explicit.workspaceFolders, [{ uri: 'file:///ws/two', name: 'two' }]);

  const noRoot = buildLspInitializeParams();
  assert.equal(noRoot.rootUri, null);
  assert.equal(noRoot.workspaceFolders, null);
});

test('Text document sync capability parsing: numeric, object, absent and invalid forms', () => {
  assert.deepEqual(parseTextDocumentSyncCapability(undefined), { kind: 0, openClose: false, save: false });
  assert.deepEqual(parseTextDocumentSyncCapability({}), { kind: 0, openClose: false, save: false });
  assert.deepEqual(parseTextDocumentSyncCapability({ textDocumentSync: 0 }), { kind: 0, openClose: false, save: false });
  assert.deepEqual(parseTextDocumentSyncCapability({ textDocumentSync: 1 }), { kind: 1, openClose: true, save: false });
  assert.deepEqual(parseTextDocumentSyncCapability({ textDocumentSync: 2 }), { kind: 2, openClose: true, save: false });
  assert.deepEqual(
    parseTextDocumentSyncCapability({ textDocumentSync: { openClose: true, change: 2, save: { includeText: true } } }),
    { kind: 2, openClose: true, save: { includeText: true } }
  );
  assert.deepEqual(
    parseTextDocumentSyncCapability({ textDocumentSync: { openClose: false, change: 0, save: false } }),
    { kind: 0, openClose: false, save: false }
  );
  // Invalid kinds are preserved for the caller to reject as unsupported.
  assert.equal(parseTextDocumentSyncCapability({ textDocumentSync: { openClose: true, change: 3 } }).kind, 3);
});

test('ExtHostLsp API exposes converters alongside the existing convertDiagnostics', () => {
  const extHostLsp = new ExtHostLsp({ workerLog() {} });
  const api = extHostLsp.createApi({});
  for (const name of [
    'convertDiagnostics',
    'pathToFileUri',
    'fileUriToPath',
    'normalizeAndroidPath',
    'lspPositionToCrestPosition',
    'crestPositionToLspPosition',
    'lspRangeToCrestRange',
    'crestRangeToLspRange',
    'lspTextEditToMythicTextEdit',
    'lspTextEditsToMythicTextEdits',
    'lspCompletionItemToMythic',
    'lspCompletionResultToMythic',
    'getCompletionItemDefaults',
    'lspCompletionItemKindToMythic',
    'mythicCompletionItemKindToLsp',
    'lspCompletionTriggerKindToMythic',
    'mythicCompletionTriggerKindToLsp',
    'buildClientCapabilities',
    'buildInitializeParams'
  ]) {
    assert.equal(typeof api[name], 'function', `${name} should be exposed`);
  }
  assert.equal(api.pathToFileUri('/tmp/x y.py'), 'file:///tmp/x%20y.py');
});
