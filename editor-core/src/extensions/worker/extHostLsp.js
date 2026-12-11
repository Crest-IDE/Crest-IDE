import { DiagnosticSeverity } from './extHostDiagnostics.js';

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder('utf-8');

function fromLspSeverity(lspSeverity) {
  switch (Number(lspSeverity)) {
    case 1: return DiagnosticSeverity.Error;
    case 2: return DiagnosticSeverity.Warning;
    case 3: return DiagnosticSeverity.Info;
    case 4: return DiagnosticSeverity.Hint;
    default: return DiagnosticSeverity.Error;
  }
}

// ---------------------------------------------------------------------------
// Path <-> file URI conversion (Android contract)
//
// Crest/Mythic document paths are absolute POSIX paths. LSP file URIs are
// derived lexically from those paths: segment-wise percent-encoding, empty
// authority (or `localhost`), no query/fragment. The Android app-private
// prefix is canonicalized from `/data/user/0/...` to `/data/data/...` in both
// directions; RootfsManager bind-mounts the app files directory at both
// prefixes (and at `/files`), so either spelling resolves to the same files
// inside the Rootfs. Non-localhost authorities (UNC shares) have no Crest
// mapping and are rejected instead of being silently mangled into paths.
// ---------------------------------------------------------------------------

export function normalizeAndroidPath(filePath) {
  if (typeof filePath !== 'string') {
    throw new TypeError('Android path must be a string');
  }
  if (filePath === '/data/user/0') return '/data/data';
  if (filePath.startsWith('/data/user/0/')) {
    return `/data/data/${filePath.slice('/data/user/0/'.length)}`;
  }
  return filePath;
}

function encodeUriPathSegment(segment) {
  try {
    return encodeURIComponent(segment);
  } catch {
    throw new TypeError(`Path segment cannot be encoded as a file URI: ${segment}`);
  }
}

function decodeUriPathSegment(segment) {
  let decoded;
  try {
    decoded = decodeURIComponent(segment);
  } catch {
    throw new TypeError(`Invalid percent-encoding in file URI segment: ${segment}`);
  }
  if (decoded.includes('/') || decoded.includes('\0')) {
    throw new TypeError(`Encoded slash or NUL is not allowed in a file URI segment: ${segment}`);
  }
  return decoded;
}

export function pathToFileUri(filePath) {
  if (typeof filePath !== 'string' || filePath.length === 0) {
    throw new TypeError('pathToFileUri requires a non-empty absolute path string');
  }
  const normalized = normalizeAndroidPath(filePath);
  if (!normalized.startsWith('/')) {
    throw new TypeError(`pathToFileUri requires an absolute POSIX path, got: ${filePath}`);
  }
  if (normalized.startsWith('//') && !normalized.startsWith('///')) {
    throw new TypeError(`UNC/authority paths are not supported by Crest file URIs: ${filePath}`);
  }
  return `file://${normalized.split('/').map(encodeUriPathSegment).join('/')}`;
}

export function fileUriToPath(uri) {
  if (typeof uri !== 'string' || uri.length === 0) {
    throw new TypeError('fileUriToPath requires a non-empty file URI string');
  }
  const schemeMatch = /^([A-Za-z][A-Za-z0-9+.-]*):/.exec(uri);
  if (!schemeMatch || schemeMatch[1].toLowerCase() !== 'file') {
    const scheme = schemeMatch ? schemeMatch[1] : '';
    throw new TypeError(`Expected a file URI, got scheme '${scheme || '(none)'}'`);
  }
  const rest = uri.slice(schemeMatch[0].length);
  if (rest.includes('?') || rest.includes('#')) {
    throw new TypeError(`File URI must not contain a query or fragment: ${uri}`);
  }

  let pathPart;
  if (rest.startsWith('//')) {
    const afterAuthorityMarker = rest.slice(2);
    const slashIndex = afterAuthorityMarker.indexOf('/');
    const authority = slashIndex === -1 ? afterAuthorityMarker : afterAuthorityMarker.slice(0, slashIndex);
    if (authority !== '' && authority.toLowerCase() !== 'localhost') {
      throw new TypeError(`Unsupported file URI authority '${authority}' (Crest supports only empty/localhost)`);
    }
    pathPart = slashIndex === -1 ? '' : afterAuthorityMarker.slice(slashIndex);
  } else if (rest.startsWith('/')) {
    pathPart = rest;
  } else {
    throw new TypeError(`File URI must contain an absolute path: ${uri}`);
  }

  if (!pathPart.startsWith('/')) {
    throw new TypeError(`File URI must contain an absolute path: ${uri}`);
  }
  const decoded = pathPart.split('/').map(decodeUriPathSegment).join('/');
  return normalizeAndroidPath(decoded);
}

// ---------------------------------------------------------------------------
// Position / Range conversion (UTF-16)
// LSP positions are 0-based {line, character}; Crest/Mythic positions are
// 1-based {lineNumber, column} and ranges are flat
// {startLineNumber, startColumn, endLineNumber, endColumn}. Mythic columns
// count UTF-16 code units (see Mythic-Editor Position), which matches the
// LSP default `utf-16` position encoding, so conversion is exactly +/-1
// with no grapheme/code-point translation. Non-UTF-16 negotiated encodings
// would need line-text-aware conversion and are out of scope here.
// Invalid input is tolerated like the existing diagnostic converter:
// non-finite values fall back to the start of the document and fractional
// values are floored, negatives clamp to the first line/column.
// ---------------------------------------------------------------------------

function clampedInteger(value, fallback, minimum) {
  const number = Number(value);
  const integer = Number.isFinite(number) ? Math.floor(number) : fallback;
  return Math.max(minimum, integer);
}

export function lspPositionToCrestPosition(position) {
  return {
    lineNumber: clampedInteger(position?.line, 0, 0) + 1,
    column: clampedInteger(position?.character, 0, 0) + 1
  };
}

export function crestPositionToLspPosition(position) {
  return {
    line: clampedInteger(position?.lineNumber, 1, 1) - 1,
    character: clampedInteger(position?.column, 1, 1) - 1
  };
}

export const convertLspPosition = lspPositionToCrestPosition;
export const convertCrestPosition = crestPositionToLspPosition;

function compareCrestPositions(a, b) {
  return (a.lineNumber - b.lineNumber) || (a.column - b.column);
}

export function lspRangeToCrestRange(range) {
  const start = lspPositionToCrestPosition(range?.start);
  const end = lspPositionToCrestPosition(range?.end);
  const [first, second] = compareCrestPositions(start, end) <= 0 ? [start, end] : [end, start];
  return {
    startLineNumber: first.lineNumber,
    startColumn: first.column,
    endLineNumber: second.lineNumber,
    endColumn: second.column
  };
}

export function crestRangeToLspRange(range) {
  const start = crestPositionToLspPosition({
    lineNumber: range?.startLineNumber,
    column: range?.startColumn
  });
  const end = crestPositionToLspPosition({
    lineNumber: range?.endLineNumber,
    column: range?.endColumn
  });
  const reversed = end.line < start.line || (end.line === start.line && end.character < start.character);
  return reversed ? { start: end, end: start } : { start, end };
}

export const convertLspRange = lspRangeToCrestRange;
export const convertCrestRange = crestRangeToLspRange;

// ---------------------------------------------------------------------------
// TextEdit conversion (LSP -> Mythic)
// LSP edits are {range: {start:{line,character}, end:{...}}, newText};
// Mythic edits are {range: {startLineNumber,...}, text}. Mirrors upstream
// protocolConverter.asTextEdit / asTextEditsSync, with stricter validation:
// malformed edits throw instead of silently producing empty replacement
// text (which would delete the target range). The current Crest formatting
// provider contract uses flat Crest ranges with `newText`, so flat ranges
// are accepted too and normalized through the range converters above.
// Inputs are never mutated.
// ---------------------------------------------------------------------------

function isFiniteRangeComponent(value) {
  return typeof value === 'number' && Number.isFinite(value);
}

export function lspTextEditToMythicTextEdit(edit) {
  if (!edit || typeof edit !== 'object' || Array.isArray(edit)) {
    throw new TypeError('TextEdit must be an object with range and newText');
  }
  if (typeof edit.newText !== 'string') {
    throw new TypeError('TextEdit newText must be a string');
  }
  const range = edit.range;
  if (!range || typeof range !== 'object' || Array.isArray(range)) {
    throw new TypeError('TextEdit range must be an object');
  }
  let crestRange;
  if ('startLineNumber' in range || 'startColumn' in range || 'endLineNumber' in range || 'endColumn' in range) {
    if (
      !isFiniteRangeComponent(range.startLineNumber) || !isFiniteRangeComponent(range.startColumn)
      || !isFiniteRangeComponent(range.endLineNumber) || !isFiniteRangeComponent(range.endColumn)
    ) {
      throw new TypeError('TextEdit range must have finite startLineNumber/startColumn/endLineNumber/endColumn');
    }
    crestRange = lspRangeToCrestRange(crestRangeToLspRange(range));
  } else {
    if (
      !isFiniteRangeComponent(range.start?.line) || !isFiniteRangeComponent(range.start?.character)
      || !isFiniteRangeComponent(range.end?.line) || !isFiniteRangeComponent(range.end?.character)
    ) {
      throw new TypeError('TextEdit range must have finite start/end line and character');
    }
    crestRange = lspRangeToCrestRange(range);
  }
  return { range: crestRange, text: edit.newText };
}

export function lspTextEditsToMythicTextEdits(edits) {
  if (!Array.isArray(edits)) {
    throw new TypeError('TextEdits must be an array');
  }
  return edits.map((edit) => lspTextEditToMythicTextEdit(edit));
}

export const convertLspTextEdit = lspTextEditToMythicTextEdit;
export const convertLspTextEdits = lspTextEditsToMythicTextEdits;

// ---------------------------------------------------------------------------
// Completion enum mapping
// LSP enum values are 1-based. Mythic CompletionItemKind is 0-based and has
// no EnumMember slot, so LSP EnumMember (19) maps to Mythic Enum (12) and
// unknown values fall back to Property on both sides, mirroring VS Code's
// typed-converter fallbacks in extHostTypeConverters.ts.
// ---------------------------------------------------------------------------

const MYTHIC_COMPLETION_PROPERTY = 9;
const LSP_COMPLETION_PROPERTY = 10;

const LSP_TO_MYTHIC_COMPLETION_ITEM_KIND = [
  MYTHIC_COMPLETION_PROPERTY, // 0: unused (LSP kinds start at 1)
  0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18,
  12, // 20 EnumMember -> Mythic Enum (Mythic has no EnumMember value)
  20, 21, 22, 23, 24
];

const MYTHIC_TO_LSP_COMPLETION_ITEM_KIND = [
  1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19,
  LSP_COMPLETION_PROPERTY, // 19: gap in Mythic's enum (would be EnumMember) -> Property fallback
  21, 22, 23, 24, 25
];

function integerKindOrNull(kind) {
  const number = Number(kind);
  return Number.isInteger(number) ? number : null;
}

export function lspCompletionItemKindToMythic(kind) {
  const value = integerKindOrNull(kind);
  if (value === null || value < 1 || value >= LSP_TO_MYTHIC_COMPLETION_ITEM_KIND.length) {
    return MYTHIC_COMPLETION_PROPERTY;
  }
  return LSP_TO_MYTHIC_COMPLETION_ITEM_KIND[value];
}

export function mythicCompletionItemKindToLsp(kind) {
  const value = integerKindOrNull(kind);
  if (value === null || value < 0 || value >= MYTHIC_TO_LSP_COMPLETION_ITEM_KIND.length) {
    return LSP_COMPLETION_PROPERTY;
  }
  return MYTHIC_TO_LSP_COMPLETION_ITEM_KIND[value];
}

export const convertLspCompletionItemKind = lspCompletionItemKindToMythic;
export const convertMythicCompletionItemKind = mythicCompletionItemKindToLsp;

export function lspCompletionTriggerKindToMythic(kind) {
  switch (integerKindOrNull(kind)) {
    case 2: return 1; // TriggerCharacter
    case 3: return 2; // TriggerForIncompleteCompletions
    case 1: return 0; // Invoked
    default: return 0;
  }
}

export function mythicCompletionTriggerKindToLsp(kind) {
  switch (integerKindOrNull(kind)) {
    case 1: return 2;
    case 2: return 3;
    case 0: return 1;
    default: return 1;
  }
}

export const convertLspCompletionTriggerKind = lspCompletionTriggerKindToMythic;
export const convertMythicCompletionTriggerKind = mythicCompletionTriggerKindToLsp;

// ---------------------------------------------------------------------------
// CompletionItem / CompletionList conversion (LSP -> Mythic)
// Mirrors upstream protocolConverter.asCompletionItem / asCompletionResult
// field logic, targeting Mythic's plain-object contract
// (ICompletionItem: label, kind, tags, detail, documentation, sortText,
// filterText, preselect, insertText, insertTextRules, range {insert,replace},
// commitCharacters, additionalTextEdits {range,text}). InsertTextFormat
// Snippet maps to Mythic's InsertTextRule.InsertAsSnippet (4), which
// SuggestController honors via its SnippetSession. `data` is preserved by
// reference without mutation so completionItem/resolve round-trips work.
// `command` and `insertTextMode` are intentionally not carried: Crest has no
// post-accept command execution or adjustIndentation support yet.
// ---------------------------------------------------------------------------

const MYTHIC_INSERT_AS_SNIPPET = 4;

function escapeMarkdownText(value) {
  return value.replace(/([\\`*_{}\[\]()#+\-.!|<>])/g, '\\$1');
}

function convertCompletionDocumentation(documentation) {
  if (typeof documentation === 'string') return documentation;
  if (documentation && typeof documentation === 'object' && typeof documentation.value === 'string') {
    if (documentation.kind === 'markdown') return { value: documentation.value };
    if (documentation.kind === 'plaintext') return { value: escapeMarkdownText(documentation.value) };
    return `Unsupported Markup content received. Kind is: ${String(documentation.kind)}`;
  }
  return undefined;
}

function convertCompletionRange(range) {
  if (!range || typeof range !== 'object' || Array.isArray(range)) {
    throw new TypeError('Completion range must be an object');
  }
  if ('startLineNumber' in range || 'startColumn' in range || 'endLineNumber' in range || 'endColumn' in range) {
    if (
      !isFiniteRangeComponent(range.startLineNumber) || !isFiniteRangeComponent(range.startColumn)
      || !isFiniteRangeComponent(range.endLineNumber) || !isFiniteRangeComponent(range.endColumn)
    ) {
      throw new TypeError('Completion range must have finite startLineNumber/startColumn/endLineNumber/endColumn');
    }
    return lspRangeToCrestRange(crestRangeToLspRange(range));
  }
  if (
    !isFiniteRangeComponent(range.start?.line) || !isFiniteRangeComponent(range.start?.character)
    || !isFiniteRangeComponent(range.end?.line) || !isFiniteRangeComponent(range.end?.character)
  ) {
    throw new TypeError('Completion range must have finite start/end line and character');
  }
  return lspRangeToCrestRange(range);
}

function validateCommitCharacters(value, label) {
  if (!Array.isArray(value) || value.some((c) => typeof c !== 'string')) {
    throw new TypeError(`${label} must be an array of strings`);
  }
  return value;
}

function applyCompletionCommitCharacters(itemCommitCharacters, defaultCommitCharacters, applyKind) {
  if (applyKind === 2) {
    if (itemCommitCharacters === undefined && defaultCommitCharacters === undefined) return undefined;
    const merged = new Set();
    if (defaultCommitCharacters !== undefined) {
      for (const c of validateCommitCharacters(defaultCommitCharacters, 'CompletionList itemDefaults.commitCharacters')) merged.add(c);
    }
    if (itemCommitCharacters !== undefined) {
      for (const c of validateCommitCharacters(itemCommitCharacters, 'CompletionItem commitCharacters')) merged.add(c);
    }
    return [...merged];
  }
  if (itemCommitCharacters !== undefined) {
    return validateCommitCharacters(itemCommitCharacters, 'CompletionItem commitCharacters');
  }
  return defaultCommitCharacters;
}

function applyCompletionData(itemData, defaultData, applyKind) {
  if (applyKind === 2) {
    const bothObjects = itemData && typeof itemData === 'object' && !Array.isArray(itemData)
      && defaultData && typeof defaultData === 'object' && !Array.isArray(defaultData);
    if (bothObjects) {
      const merged = { ...defaultData };
      for (const [key, value] of Object.entries(itemData)) {
        if (value !== undefined && value !== null) merged[key] = value;
      }
      return merged;
    }
    return itemData ?? defaultData;
  }
  return itemData ?? defaultData;
}

export function getCompletionItemDefaults(list) {
  const itemDefaults = list?.itemDefaults;
  const applyKindRaw = list?.applyKind;
  const applyKinds = applyKindRaw && typeof applyKindRaw === 'object' && !Array.isArray(applyKindRaw) ? applyKindRaw : {};
  const result = {
    defaultRange: undefined,
    commitCharacters: undefined,
    insertTextFormat: undefined,
    data: undefined,
    applyKinds: {
      commitCharacters: applyKinds.commitCharacters,
      data: applyKinds.data
    }
  };
  if (itemDefaults === undefined || itemDefaults === null) {
    return result;
  }
  if (typeof itemDefaults !== 'object' || Array.isArray(itemDefaults)) {
    throw new TypeError('CompletionList itemDefaults must be an object');
  }
  if (itemDefaults.commitCharacters !== undefined) {
    validateCommitCharacters(itemDefaults.commitCharacters, 'CompletionList itemDefaults.commitCharacters');
    result.commitCharacters = itemDefaults.commitCharacters;
  }
  if (itemDefaults.editRange !== undefined) {
    const editRange = itemDefaults.editRange;
    if (editRange && typeof editRange === 'object' && 'insert' in editRange && 'replace' in editRange) {
      result.defaultRange = {
        insert: convertCompletionRange(editRange.insert),
        replace: convertCompletionRange(editRange.replace)
      };
    } else {
      result.defaultRange = convertCompletionRange(editRange);
    }
  }
  result.insertTextFormat = itemDefaults.insertTextFormat;
  result.data = itemDefaults.data;
  return result;
}

export function lspCompletionItemToMythic(item, defaults) {
  if (!item || typeof item !== 'object' || Array.isArray(item)) {
    throw new TypeError('CompletionItem must be an object');
  }
  if (typeof item.label !== 'string') {
    throw new TypeError('CompletionItem label must be a string');
  }

  const result = {};

  const labelDetails = item.labelDetails;
  if (labelDetails && typeof labelDetails === 'object') {
    const label = { label: item.label };
    if (typeof labelDetails.detail === 'string') label.detail = labelDetails.detail;
    if (typeof labelDetails.description === 'string') label.description = labelDetails.description;
    result.label = label;
  } else {
    result.label = item.label;
  }

  if (item.kind !== undefined) {
    result.kind = lspCompletionItemKindToMythic(item.kind);
  }
  if (typeof item.detail === 'string') {
    result.detail = item.detail;
  }
  const documentation = convertCompletionDocumentation(item.documentation);
  if (documentation !== undefined) {
    result.documentation = documentation;
  }
  if (typeof item.sortText === 'string') {
    result.sortText = item.sortText;
  }
  if (typeof item.filterText === 'string') {
    result.filterText = item.filterText;
  }
  if (typeof item.preselect === 'boolean') {
    result.preselect = item.preselect;
  }

  const effectiveInsertTextFormat = item.insertTextFormat !== undefined
    ? item.insertTextFormat
    : defaults?.insertTextFormat;
  const isSnippet = effectiveInsertTextFormat === 2;
  let insertText;
  let range;
  if (item.textEdit !== undefined && item.textEdit !== null) {
    const textEdit = item.textEdit;
    if (textEdit && typeof textEdit === 'object' && 'insert' in textEdit && 'replace' in textEdit) {
      if (typeof textEdit.newText !== 'string') {
        throw new TypeError('TextEdit newText must be a string');
      }
      range = {
        insert: convertCompletionRange(textEdit.insert),
        replace: convertCompletionRange(textEdit.replace)
      };
      insertText = textEdit.newText;
    } else {
      const converted = lspTextEditToMythicTextEdit(textEdit);
      range = converted.range;
      insertText = converted.text;
    }
  } else if (defaults?.defaultRange) {
    if (item.textEditText !== undefined && typeof item.textEditText !== 'string') {
      throw new TypeError('CompletionItem textEditText must be a string');
    }
    insertText = item.textEditText !== undefined ? item.textEditText : item.label;
    range = defaults.defaultRange;
  } else if (item.insertText !== undefined) {
    if (typeof item.insertText !== 'string') {
      throw new TypeError('CompletionItem insertText must be a string');
    }
    insertText = item.insertText;
  } else if (item.textEditText !== undefined) {
    if (typeof item.textEditText !== 'string') {
      throw new TypeError('CompletionItem textEditText must be a string');
    }
    insertText = item.textEditText;
  }
  if (insertText !== undefined) {
    result.insertText = insertText;
    if (range) result.range = range;
    if (isSnippet) result.insertTextRules = MYTHIC_INSERT_AS_SNIPPET;
  }

  if (item.additionalTextEdits !== undefined) {
    result.additionalTextEdits = lspTextEditsToMythicTextEdits(item.additionalTextEdits);
  }

  const effectiveCommitCharacters = applyCompletionCommitCharacters(
    item.commitCharacters,
    defaults?.commitCharacters,
    defaults?.applyKinds?.commitCharacters
  );
  if (effectiveCommitCharacters !== undefined) {
    result.commitCharacters = effectiveCommitCharacters.slice();
  }

  const tags = new Set();
  if (Array.isArray(item.tags)) {
    for (const tag of item.tags) {
      if (integerKindOrNull(tag) === 1) tags.add(1);
    }
  }
  if (item.deprecated === true) {
    tags.add(1);
  }
  if (tags.size > 0) {
    result.tags = [...tags];
  }

  const effectiveData = defaults
    ? applyCompletionData(item.data, defaults.data, defaults.applyKinds?.data)
    : item.data;
  if (effectiveData !== undefined) {
    result.data = effectiveData;
  }

  return result;
}

export function lspCompletionResultToMythic(result) {
  if (result === null || result === undefined) {
    return undefined;
  }
  if (Array.isArray(result)) {
    return result.map((item) => lspCompletionItemToMythic(item));
  }
  if (typeof result !== 'object') {
    throw new TypeError('Completion result must be an array, a CompletionList, null or undefined');
  }
  if (!Array.isArray(result.items)) {
    throw new TypeError('CompletionList items must be an array');
  }
  const defaults = getCompletionItemDefaults(result);
  return {
    suggestions: result.items.map((item) => lspCompletionItemToMythic(item, defaults)),
    incomplete: result.isIncomplete === true
  };
}

export const convertLspCompletionItem = lspCompletionItemToMythic;
export const convertLspCompletionResult = lspCompletionResultToMythic;

function convertDiagnosticCode(code) {
  if (typeof code === 'string' || typeof code === 'number') return String(code);
  if (code && typeof code === 'object' && (typeof code.value === 'string' || typeof code.value === 'number')) {
    return String(code.value);
  }
  return '';
}

function convertDiagnosticTags(tags) {
  if (!Array.isArray(tags)) return undefined;
  const result = [];
  for (const tag of tags) {
    const value = integerKindOrNull(tag);
    if ((value === 1 || value === 2) && !result.includes(value)) result.push(value);
  }
  return result.length > 0 ? result : undefined;
}

function convertDiagnosticCodeDescription(codeDescription) {
  const href = codeDescription?.href;
  return typeof href === 'string' && href.length > 0 ? { href } : undefined;
}

function convertDiagnosticRelatedInformation(relatedInformation) {
  if (!Array.isArray(relatedInformation)) return undefined;
  const result = [];
  for (const item of relatedInformation) {
    const uri = item?.location?.uri;
    if (typeof uri !== 'string' || !item?.location?.range) continue;
    let crestUri;
    try {
      crestUri = fileUriToPath(uri);
    } catch {
      crestUri = uri;
    }
    result.push({
      uri: crestUri,
      range: lspRangeToCrestRange(item.location.range),
      message: String(item?.message || '')
    });
  }
  return result.length > 0 ? result : undefined;
}

export function convertLspDiagnostics(lspDiagnostics) {
  if (!Array.isArray(lspDiagnostics)) return [];
  return lspDiagnostics.map((d) => {
    const marker = {
      severity: fromLspSeverity(d?.severity),
      message: String(d?.message || ''),
      ...lspRangeToCrestRange(d?.range),
      source: d?.source ? String(d.source) : '',
      code: convertDiagnosticCode(d?.code)
    };
    const tags = convertDiagnosticTags(d?.tags);
    if (tags) marker.tags = tags;
    const codeDescription = convertDiagnosticCodeDescription(d?.codeDescription);
    if (codeDescription) marker.codeDescription = codeDescription;
    const relatedInformation = convertDiagnosticRelatedInformation(d?.relatedInformation);
    if (relatedInformation) marker.relatedInformation = relatedInformation;
    return marker;
  });
}

export function encodeLspMessage(payload) {
  const json = typeof payload === 'string' ? payload : JSON.stringify(payload);
  const bodyBytes = utf8Encoder.encode(json);
  return `Content-Length: ${bodyBytes.byteLength}\r\n\r\n${json}`;
}

export function createLspStreamParser(onMessage, onError) {
  let buffer = new Uint8Array(0);
  const headerDelimiter = new Uint8Array([13, 10, 13, 10]); // \r\n\r\n

  function findHeaderEnd(bytes) {
    for (let i = 0; i <= bytes.length - 4; i++) {
      if (
        bytes[i] === headerDelimiter[0] &&
        bytes[i + 1] === headerDelimiter[1] &&
        bytes[i + 2] === headerDelimiter[2] &&
        bytes[i + 3] === headerDelimiter[3]
      ) {
        return i;
      }
    }
    return -1;
  }

  return {
    push(chunkStr) {
      const chunk = utf8Encoder.encode(String(chunkStr));
      const combined = new Uint8Array(buffer.length + chunk.length);
      combined.set(buffer, 0);
      combined.set(chunk, buffer.length);
      buffer = combined;

      while (true) {
        const headerEnd = findHeaderEnd(buffer);
        if (headerEnd === -1) break;

        const headerText = utf8Decoder.decode(buffer.subarray(0, headerEnd));
        const match = /Content-Length:\s*(\d+)/i.exec(headerText);
        if (!match) {
          buffer = buffer.subarray(headerEnd + 4);
          if (onError) onError(new Error(`Missing Content-Length header: ${headerText}`));
          continue;
        }
        const contentLength = Number(match[1]);
        const bodyStart = headerEnd + 4;
        if (buffer.length < bodyStart + contentLength) {
          break;
        }
        const bodyBytes = buffer.subarray(bodyStart, bodyStart + contentLength);
        buffer = buffer.subarray(bodyStart + contentLength);
        try {
          const msg = JSON.parse(utf8Decoder.decode(bodyBytes));
          onMessage(msg);
        } catch (err) {
          if (onError) onError(err);
        }
      }
    },
    reset() {
      buffer = new Uint8Array(0);
    }
  };
}

// ---------------------------------------------------------------------------
// Managed initialization helpers
//
// Capabilities advertised here are deliberately limited to what Crest's
// current stack actually handles end-to-end: UTF-16 positions, full-text
// document sync notifications sent by extensions (didSave advertised, no
// willSave), Mythic completion items, and publishDiagnostics with tags /
// related information / codeDescription (preserved by the Commit 2
// converters). Features without a working Crest pipeline (configuration,
// applyEdit, progress, dynamic registration, watched files, executeCommand)
// are not claimed. Extensions may add sections via the `capabilities`
// override in initialize options, but position encodings are always forced
// to UTF-16 only because that is the only encoding Crest/Mythic supports.
// ---------------------------------------------------------------------------

export function buildLspClientCapabilities(overrides) {
  const capabilities = {
    general: {
      positionEncodings: ['utf-16']
    },
    workspace: {
      workspaceFolders: true
    },
    textDocument: {
      synchronization: {
        dynamicRegistration: false,
        willSave: false,
        willSaveWaitUntil: false,
        didSave: true
      },
      completion: {
        dynamicRegistration: false,
        contextSupport: true,
        completionItem: {
          snippetSupport: true,
          commitCharactersSupport: true,
          documentationFormat: ['plaintext', 'markdown'],
          deprecatedSupport: true,
          preselectSupport: true,
          tagSupport: { valueSet: [1] },
          resolveSupport: { properties: ['documentation', 'detail', 'additionalTextEdits'] }
        },
        completionList: {
          itemDefaults: ['commitCharacters', 'editRange', 'insertTextFormat', 'data'],
          applyKindSupport: true
        }
      },
      publishDiagnostics: {
        relatedInformation: true,
        tagSupport: { valueSet: [1, 2] },
        versionSupport: false,
        codeDescriptionSupport: true
      }
    }
  };

  if (overrides && typeof overrides === 'object' && !Array.isArray(overrides)) {
    for (const key of Object.keys(overrides)) {
      const overrideValue = overrides[key];
      const defaultValue = capabilities[key];
      const bothObjects = overrideValue && typeof overrideValue === 'object' && !Array.isArray(overrideValue)
        && defaultValue && typeof defaultValue === 'object' && !Array.isArray(defaultValue);
      capabilities[key] = bothObjects ? { ...defaultValue, ...overrideValue } : overrideValue;
    }
  }

  const general = capabilities.general && typeof capabilities.general === 'object' && !Array.isArray(capabilities.general)
    ? capabilities.general
    : {};
  capabilities.general = { ...general, positionEncodings: ['utf-16'] };
  return capabilities;
}

function workspaceFolderNameFromUri(uri) {
  try {
    const path = fileUriToPath(uri);
    if (path === '/') return '/';
    const lastSlash = path.lastIndexOf('/');
    return lastSlash >= 0 && lastSlash < path.length - 1 ? path.slice(lastSlash + 1) : 'workspace';
  } catch {
    return 'workspace';
  }
}

function toFileUri(value) {
  if (typeof value !== 'string' || value.length === 0) {
    throw new TypeError('Workspace folder/root URI must be a non-empty string');
  }
  return /^file:/i.test(value) ? value : pathToFileUri(value);
}

function normalizeWorkspaceFoldersInput(input) {
  if (input === null) return null;
  if (!Array.isArray(input)) {
    throw new TypeError('workspaceFolders must be an array or null');
  }
  return input.map((folder) => {
    if (typeof folder === 'string') {
      const uri = toFileUri(folder);
      return { uri, name: workspaceFolderNameFromUri(uri) };
    }
    if (folder && typeof folder === 'object' && typeof folder.uri === 'string') {
      const uri = toFileUri(folder.uri);
      return {
        uri,
        name: typeof folder.name === 'string' && folder.name.length > 0 ? folder.name : workspaceFolderNameFromUri(uri)
      };
    }
    throw new TypeError('workspaceFolders entries must be paths or {uri, name} objects');
  });
}

export function buildLspInitializeParams(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};

  let rootUri = null;
  if (typeof opts.rootUri === 'string' && opts.rootUri.length > 0) {
    rootUri = toFileUri(opts.rootUri);
  } else if (typeof opts.rootPath === 'string' && opts.rootPath.length > 0) {
    rootUri = pathToFileUri(opts.rootPath);
  }

  let workspaceFolders;
  if (opts.workspaceFolders !== undefined) {
    workspaceFolders = normalizeWorkspaceFoldersInput(opts.workspaceFolders);
  } else if (rootUri) {
    workspaceFolders = [{ uri: rootUri, name: workspaceFolderNameFromUri(rootUri) }];
  } else {
    workspaceFolders = null;
  }

  const clientInfo = opts.clientInfo && typeof opts.clientInfo === 'object' && typeof opts.clientInfo.name === 'string' && opts.clientInfo.name.length > 0
    ? {
        name: opts.clientInfo.name,
        ...(typeof opts.clientInfo.version === 'string' ? { version: opts.clientInfo.version } : {})
      }
    : { name: 'Crest-IDE', version: '1.0.0' };

  const params = {
    processId: Number.isInteger(opts.processId) ? opts.processId : null,
    clientInfo,
    rootUri,
    workspaceFolders,
    capabilities: buildLspClientCapabilities(opts.capabilities)
  };
  if (opts.initializationOptions !== undefined) {
    params.initializationOptions = opts.initializationOptions;
  }
  return params;
}

export function parseTextDocumentSyncCapability(capabilities) {
  const sync = capabilities?.textDocumentSync;
  if (sync === undefined || sync === null) {
    return { kind: 0, openClose: false, save: false };
  }
  if (typeof sync === 'number') {
    return { kind: sync, openClose: sync !== 0, save: false };
  }
  if (typeof sync === 'object') {
    return {
      kind: sync.change,
      openClose: sync.openClose === true,
      save: sync.save ?? false
    };
  }
  return { kind: sync, openClose: false, save: false };
}

export function createLspClient(processApi, processId, log = null) {
  let nextLspId = 1;
  let disposed = false;
  const pending = new Map();
  const notificationHandlers = new Map();
  const requestHandlers = new Map();
  let initializationState = 'uninitialized';
  let serverCapabilities = null;
  let negotiatedPositionEncoding = null;
  let lastInitializeResult = null;
  let initializePromise = null;
  let initializedNotificationSent = false;
  let initializedNotificationPromise = null;
  // Managed document-sync tracking only: normalized key -> {uri, languageId, version}.
  // No document text is stored here; Mythic/editor remains the source of truth
  // and callers supply text/ranges explicitly.
  const openDocuments = new Map();

  function handleServerRequest(id, method, params) {
    let responded = false;
    const respond = (payload) => {
      if (responded) return;
      responded = true;
      if (disposed) return;
      try {
        const written = processApi.writeStdin(processId, encodeLspMessage(payload));
        if (written && typeof written.catch === 'function') {
          written.catch((err) => {
            if (log) log('warn', `Failed to send LSP response for '${method}': ${err?.message || err}`);
          });
        }
      } catch (err) {
        if (log) log('warn', `Failed to send LSP response for '${method}': ${err?.message || err}`);
      }
    };

    const handler = requestHandlers.get(method);
    if (typeof handler !== 'function') {
      respond({
        jsonrpc: '2.0',
        id,
        error: { code: -32601, message: `Method not found: ${String(method)}` }
      });
      return;
    }

    Promise.resolve()
      .then(() => handler(params))
      .then((result) => respond({ jsonrpc: '2.0', id, result: result ?? null }))
      .catch((err) => respond({
        jsonrpc: '2.0',
        id,
        error: {
          code: -32603,
          message: err?.message || (typeof err === 'string' ? err : 'Internal error')
        }
      }));
  }

  function sendRequestInternal(method, params, token) {
    if (disposed) return Promise.reject(new Error('LSP client disposed'));
    const id = nextLspId++;
    return new Promise((resolve, reject) => {
      if (token && token.isCancellationRequested) {
        reject(new Error('Cancelled'));
        return;
      }
      let cancelSub = null;
      pending.set(id, {
        resolve: (res) => {
          if (cancelSub) cancelSub.dispose();
          resolve(res);
        },
        reject: (err) => {
          if (cancelSub) cancelSub.dispose();
          reject(err);
        }
      });
      if (token && typeof token.onCancellationRequested === 'function') {
        cancelSub = token.onCancellationRequested(() => {
          if (pending.has(id)) {
            pending.delete(id);
            processApi
              .writeStdin(
                processId,
                encodeLspMessage({ jsonrpc: '2.0', method: '$/cancelRequest', params: { id } })
              )
              .catch(() => {});
            reject(new Error('Cancelled'));
          }
        });
      }
      const frame = encodeLspMessage({ jsonrpc: '2.0', id, method, params });
      processApi.writeStdin(processId, frame).catch((err) => {
        if (pending.delete(id)) {
          if (cancelSub) cancelSub.dispose();
          reject(err);
        }
      });
    });
  }

  function sendNotificationInternal(method, params) {
    if (disposed) return Promise.resolve();
    const frame = encodeLspMessage({ jsonrpc: '2.0', method, params });
    return processApi.writeStdin(processId, frame);
  }

  function performInitialize(params, token) {
    if (disposed) return Promise.reject(new Error('LSP client disposed'));
    if (initializePromise) return initializePromise;
    initializationState = 'initializing';
    const promise = sendRequestInternal('initialize', params, token)
      .then((result) => {
        const capabilities = result?.capabilities;
        if (!capabilities || typeof capabilities !== 'object') {
          throw new Error('Invalid initialize result: missing server capabilities');
        }
        const encoding = capabilities.positionEncoding;
        if (encoding !== undefined && encoding !== null && encoding !== 'utf-16') {
          throw new Error(`Unsupported LSP position encoding '${String(encoding)}'; Crest supports only 'utf-16'`);
        }
        serverCapabilities = capabilities;
        // Absent positionEncoding means the LSP default (utf-16), which is
        // also the only encoding we ever advertise.
        negotiatedPositionEncoding = 'utf-16';
        lastInitializeResult = result;
        if (!disposed) initializationState = 'initialized';
        return result;
      })
      .catch((err) => {
        initializePromise = null;
        initializationState = disposed ? 'disposed' : 'failed';
        throw err;
      });
    initializePromise = promise;
    return promise;
  }

  function ensureInitializedNotification() {
    if (initializedNotificationSent) return Promise.resolve();
    if (initializedNotificationPromise) return initializedNotificationPromise;
    initializedNotificationPromise = sendNotificationInternal('initialized', {})
      .then(() => {
        initializedNotificationSent = true;
      })
      .catch((err) => {
        initializedNotificationPromise = null;
        throw err;
      });
    return initializedNotificationPromise;
  }

  function resolveDocumentIdentity(input) {
    const raw = typeof input === 'string' ? input : input?.uri ?? input?.path;
    if (typeof raw !== 'string' || raw.length === 0) {
      throw new TypeError('Document must be identified by a uri or path string');
    }
    if (/^file:/i.test(raw)) {
      try {
        const path = fileUriToPath(raw);
        return { key: path, uri: pathToFileUri(path) };
      } catch {
        return { key: raw, uri: raw };
      }
    }
    const uri = pathToFileUri(raw);
    return { key: fileUriToPath(uri), uri };
  }

  function assertCanOpenDocument() {
    if (disposed) throw new Error('LSP client disposed');
    if (initializationState !== 'initialized') {
      throw new Error('LSP client is not initialized');
    }
    const sync = parseTextDocumentSyncCapability(serverCapabilities);
    if (![0, 1, 2].includes(sync.kind)) {
      throw new Error(`Unsupported text document synchronization kind: ${String(sync.kind)}`);
    }
    return sync;
  }

  function isFiniteNumber(value) {
    return typeof value === 'number' && Number.isFinite(value);
  }

  function convertSyncChange(change) {
    const range = change?.range;
    const text = typeof change?.text === 'string'
      ? change.text
      : (typeof change?.newText === 'string' ? change.newText : undefined);
    if (!range || text === undefined) {
      throw new TypeError('Incremental changes require {range, text}');
    }
    let lspRange;
    if (
      isFiniteNumber(range.startLineNumber) && isFiniteNumber(range.startColumn)
      && isFiniteNumber(range.endLineNumber) && isFiniteNumber(range.endColumn)
    ) {
      lspRange = crestRangeToLspRange(range);
    } else if (
      isFiniteNumber(range.start?.line) && isFiniteNumber(range.start?.character)
      && isFiniteNumber(range.end?.line) && isFiniteNumber(range.end?.character)
    ) {
      lspRange = crestRangeToLspRange(lspRangeToCrestRange(range));
    } else {
      throw new TypeError('Incremental change range is missing line/character components');
    }
    return { range: lspRange, text };
  }

  const parser = createLspStreamParser(
    (msg) => {
      const hasId = msg.id !== undefined && msg.id !== null;
      if (hasId && msg.method) {
        handleServerRequest(msg.id, msg.method, msg.params);
        return;
      }
      if (hasId) {
        const entry = pending.get(msg.id);
        if (!entry) return;
        pending.delete(msg.id);
        if (msg.error) {
          entry.reject(new Error(msg.error.message || 'LSP error'));
        } else {
          entry.resolve(msg.result);
        }
        return;
      }
      if (msg.method) {
        const handlers = notificationHandlers.get(msg.method);
        if (handlers) {
          for (const handler of handlers) {
            try {
              handler(msg.params);
            } catch (err) {
              if (log) log('error', `LSP notification handler error (${msg.method}): ${err?.message || err}`);
            }
          }
        }
      }
    },
    (err) => {
      if (log) log('warn', `LSP parse error: ${err?.message || err}`);
    }
  );

  const stdoutSub = processApi.onStdout((ev) => {
    if (ev && ev.processId === processId && typeof ev.data === 'string') {
      parser.push(ev.data);
    }
  });

  const exitSub = processApi.onExit((ev) => {
    if (ev && ev.processId === processId) {
      for (const entry of pending.values()) {
        entry.reject(new Error(`LSP process exited (${ev.exitCode})`));
      }
      pending.clear();
      openDocuments.clear();
    }
  });

  return Object.freeze({
    get initializationState() {
      return initializationState;
    },
    get serverCapabilities() {
      return serverCapabilities;
    },
    get positionEncoding() {
      return negotiatedPositionEncoding;
    },
    get isInitialized() {
      return initializationState === 'initialized';
    },
    initialize(options = {}) {
      if (disposed) return Promise.reject(new Error('LSP client disposed'));
      let params;
      try {
        params = buildLspInitializeParams(options);
      } catch (err) {
        return Promise.reject(err);
      }
      return performInitialize(params).then(async (result) => {
        await ensureInitializedNotification();
        return result.capabilities;
      });
    },
    isDocumentOpen(input) {
      try {
        return openDocuments.has(resolveDocumentIdentity(input).key);
      } catch {
        return false;
      }
    },
    async openDocument(doc) {
      const sync = assertCanOpenDocument();
      const { key, uri } = resolveDocumentIdentity(doc);
      if (openDocuments.has(key)) return false;
      if (!sync.openClose || sync.kind === 0) return false;
      const languageId = doc?.languageId;
      const text = doc?.text;
      if (typeof languageId !== 'string' || languageId.length === 0) {
        throw new TypeError('openDocument requires a languageId');
      }
      if (typeof text !== 'string') {
        throw new TypeError('openDocument requires text from the editor (Mythic remains the source of truth)');
      }
      const tracked = { uri, languageId, version: 1 };
      openDocuments.set(key, tracked);
      try {
        await sendNotificationInternal('textDocument/didOpen', {
          textDocument: { uri, languageId, version: 1, text }
        });
      } catch (err) {
        if (openDocuments.get(key) === tracked) openDocuments.delete(key);
        throw err;
      }
      return true;
    },
    async changeDocument(doc) {
      if (disposed) throw new Error('LSP client disposed');
      if (initializationState !== 'initialized') {
        throw new Error('LSP client is not initialized');
      }
      const { key } = resolveDocumentIdentity(doc);
      const tracked = openDocuments.get(key);
      if (!tracked) {
        throw new Error(`Document is not open: ${tracked?.uri ?? key}`);
      }
      const sync = parseTextDocumentSyncCapability(serverCapabilities);
      if (![1, 2].includes(sync.kind)) {
        throw new Error(`Unsupported text document synchronization kind: ${String(sync.kind)}`);
      }
      let contentChanges;
      if (sync.kind === 1) {
        if (typeof doc?.text !== 'string') {
          throw new TypeError('Full synchronization requires text for changeDocument');
        }
        contentChanges = [{ text: doc.text }];
      } else {
        if (!Array.isArray(doc?.changes) || doc.changes.length === 0) {
          throw new TypeError('Incremental synchronization requires a non-empty changes array');
        }
        contentChanges = doc.changes.map(convertSyncChange);
      }
      const nextVersion = tracked.version + 1;
      tracked.version = nextVersion;
      try {
        await sendNotificationInternal('textDocument/didChange', {
          textDocument: { uri: tracked.uri, version: nextVersion },
          contentChanges
        });
      } catch (err) {
        if (tracked.version === nextVersion) tracked.version = nextVersion - 1;
        throw err;
      }
      return true;
    },
    async saveDocument(doc) {
      if (disposed) throw new Error('LSP client disposed');
      if (initializationState !== 'initialized') {
        throw new Error('LSP client is not initialized');
      }
      const { key } = resolveDocumentIdentity(doc);
      const tracked = openDocuments.get(key);
      if (!tracked) {
        throw new Error(`Document is not open: ${key}`);
      }
      const sync = parseTextDocumentSyncCapability(serverCapabilities);
      if (![0, 1, 2].includes(sync.kind)) {
        throw new Error(`Unsupported text document synchronization kind: ${String(sync.kind)}`);
      }
      const save = sync.save;
      if (save === false || save === undefined || save === null) return false;
      const includeText = save && typeof save === 'object' && save.includeText === true;
      const params = { textDocument: { uri: tracked.uri } };
      if (includeText) {
        if (typeof doc?.text !== 'string') {
          throw new TypeError('Server save option includeText requires text for saveDocument');
        }
        params.text = doc.text;
      }
      await sendNotificationInternal('textDocument/didSave', params);
      return true;
    },
    async closeDocument(input) {
      const { key } = resolveDocumentIdentity(input);
      const tracked = openDocuments.get(key);
      if (!tracked) return false;
      openDocuments.delete(key);
      await sendNotificationInternal('textDocument/didClose', {
        textDocument: { uri: tracked.uri }
      });
      return true;
    },
    sendRequest(method, params, token) {
      if (method === 'initialize') {
        return performInitialize(params, token);
      }
      if (!disposed && initializationState === 'initializing') {
        return Promise.reject(new Error(`LSP client is initializing; '${method}' request is not allowed yet`));
      }
      if (!disposed && initializationState === 'failed') {
        return Promise.reject(new Error(`LSP client initialization failed; '${method}' request is not allowed`));
      }
      return sendRequestInternal(method, params, token);
    },
    sendNotification(method, params) {
      const written = sendNotificationInternal(method, params);
      if (method === 'initialized' && !disposed) {
        initializedNotificationSent = true;
      }
      return written;
    },
    onNotification(method, handler) {
      let set = notificationHandlers.get(method);
      if (!set) {
        set = new Set();
        notificationHandlers.set(method, set);
      }
      set.add(handler);
      return {
        dispose() {
          set.delete(handler);
        }
      };
    },
    onRequest(method, handler) {
      if (typeof method !== 'string' || method.length === 0) {
        throw new TypeError('LSP request method must be a non-empty string');
      }
      if (typeof handler !== 'function') {
        throw new TypeError('LSP request handler must be a function');
      }
      requestHandlers.set(method, handler);
      let handlerDisposed = false;
      return {
        dispose() {
          if (handlerDisposed) return;
          handlerDisposed = true;
          if (requestHandlers.get(method) === handler) {
            requestHandlers.delete(method);
          }
        }
      };
    },
    dispose() {
      disposed = true;
      initializationState = 'disposed';
      stdoutSub.dispose();
      exitSub.dispose();
      parser.reset();
      for (const entry of pending.values()) {
        entry.reject(new Error('LSP client disposed'));
      }
      pending.clear();
      notificationHandlers.clear();
      requestHandlers.clear();
      openDocuments.clear();
      initializePromise = null;
      initializedNotificationPromise = null;
    }
  });
}

export class ExtHostLsp {
  constructor(rpc) {
    this._rpc = rpc;
  }

  createApi(processApi) {
    const log = (level, message) => this._rpc.workerLog(level, message);
    return Object.freeze({
      encodeMessage: encodeLspMessage,
      createStreamParser: createLspStreamParser,
      convertDiagnostics: convertLspDiagnostics,
      pathToFileUri,
      fileUriToPath,
      normalizeAndroidPath,
      lspPositionToCrestPosition,
      crestPositionToLspPosition,
      lspRangeToCrestRange,
      crestRangeToLspRange,
      lspTextEditToMythicTextEdit,
      lspTextEditsToMythicTextEdits,
      lspCompletionItemToMythic,
      lspCompletionResultToMythic,
      getCompletionItemDefaults,
      lspCompletionItemKindToMythic,
      mythicCompletionItemKindToLsp,
      lspCompletionTriggerKindToMythic,
      mythicCompletionTriggerKindToLsp,
      buildClientCapabilities: buildLspClientCapabilities,
      buildInitializeParams: buildLspInitializeParams,
      createClient(processId) {
        return createLspClient(processApi, processId, log);
      }
    });
  }
}
