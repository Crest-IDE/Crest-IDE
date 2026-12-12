/**
 * Crest-IDE - Schema-driven editor settings translator.
 *
 * Pure functions (no DOM, no bridge access) so they are unit-testable in
 * Node. Definitions and the wrappingIndent converter are injected by
 * main.js from the bundled Mythic schema (EDITOR_SETTING_DEFINITIONS),
 * keeping Mythic the single source of truth for ids/types/defaults/ranges.
 *
 * Validation mirrors SettingsManager on the Kotlin side: strict types
 * (no string->number/boolean coercion), enums must be declared options,
 * ints must be integral and are clamped to [min, max], empty strings are
 * allowed except for editor.fontFamily. Invalid entries are skipped.
 */

function validateSettingValue(definition, raw) {
  switch (definition.type) {
    case 'boolean':
      return typeof raw === 'boolean' ? raw : undefined;
    case 'int': {
      if (typeof raw !== 'number' || !Number.isFinite(raw) || !Number.isInteger(raw)) {
        return undefined;
      }
      let value = raw;
      if (definition.min !== undefined) value = Math.max(value, definition.min);
      if (definition.max !== undefined) value = Math.min(value, definition.max);
      return value;
    }
    case 'number': {
      if (typeof raw !== 'number' || !Number.isFinite(raw)) return undefined;
      let value = raw;
      if (definition.min !== undefined) value = Math.max(value, definition.min);
      if (definition.max !== undefined) value = Math.min(value, definition.max);
      return value;
    }
    case 'enum':
      return typeof raw === 'string' && (definition.options ?? []).includes(raw) ? raw : undefined;
    case 'string':
      if (typeof raw !== 'string') return undefined;
      if (definition.id === 'editor.fontFamily' && raw.length === 0) return undefined;
      return raw;
    default:
      return undefined;
  }
}

/**
 * Translates a Crest settings object (keyed by setting id) into Mythic
 * IEditorOptions buckets: { font, folding, layout }.
 */
export function translateEditorSettings(settings, definitions, wrappingIndentFromSetting) {
  const font = {};
  const folding = {};
  const layout = {};
  if (!settings || typeof settings !== 'object' || !Array.isArray(definitions)) {
    return { font, folding, layout };
  }

  for (const definition of definitions) {
    if (!(definition.id in settings)) continue;
    const validated = validateSettingValue(definition, settings[definition.id]);
    if (validated === undefined) continue;

    if (definition.id.startsWith('editor.suggest.')) {
      (layout.suggest ??= {})[definition.id.slice('editor.suggest.'.length)] = validated;
    } else if (definition.id.startsWith('editor.guides.')) {
      (layout.guides ??= {})[definition.id.slice('editor.guides.'.length)] = validated;
    } else if (definition.id === 'editor.wrappingIndent') {
      try {
        layout.wrappingIndent = wrappingIndentFromSetting(validated);
      } catch {
        // Unknown enum value (should be filtered above) — skip the key.
      }
    } else if (definition.id === 'editor.fontSize' || definition.id === 'editor.fontFamily') {
      font[definition.id.slice('editor.'.length)] = validated;
    } else if (definition.id === 'editor.folding') {
      folding.folding = validated;
    } else {
      layout[definition.id.slice('editor.'.length)] = validated;
    }
  }

  return { font, folding, layout };
}

/**
 * Synchronous first-paint handshake, in strict order:
 * 1. Register Mythic's schema with the native SettingsManager (merges
 *    definitions and migrates persisted values synchronously).
 * 2. Read the migrated effective settings.
 * Both calls are synchronous @JavascriptInterface calls on the JS thread;
 * the native side performs no JS callbacks while handling them.
 */
export function resolveInitialEditorSettings(bridge, definitions, wrappingIndentFromSetting) {
  if (bridge && typeof bridge.updateSettingsSchema === 'function') {
    try {
      bridge.updateSettingsSchema(JSON.stringify(definitions));
    } catch {
      // Fall back to whatever settings are already effective natively.
    }
  }

  let settings = {};
  if (bridge && typeof bridge.getInitialSettings === 'function') {
    try {
      settings = JSON.parse(bridge.getInitialSettings() || '{}');
    } catch {
      settings = {};
    }
  }

  return translateEditorSettings(settings, definitions, wrappingIndentFromSetting);
}
