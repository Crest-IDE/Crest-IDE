package com.crestide.core.settings

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.concurrent.thread

class SettingsManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun settingsFile(): File = File(tempFolder.root, "settings.json")

    private fun manager(): SettingsManager = SettingsManager(settingsFile())

    /** Minimal Mythic-shaped schema fixture (subset of EDITOR_SETTING_DEFINITIONS). */
    private fun mythicSchemaJson(): String {
        val defs = JSONArray()
        fun def(
            id: String,
            type: String,
            default: Any,
            options: List<String>? = null,
            min: Int? = null,
            max: Int? = null,
            scope: String = "application"
        ) {
            val obj = JSONObject()
            obj.put("id", id)
            obj.put("type", type)
            obj.put("default", default)
            obj.put("description", "$id description")
            obj.put("category", "Text Editor")
            obj.put("scope", scope)
            if (options != null) obj.put("options", JSONArray(options))
            if (min != null) obj.put("min", min)
            if (max != null) obj.put("max", max)
            defs.put(obj)
        }
        def("editor.fontSize", "int", 14, min = 1, max = 100)
        def("editor.fontFamily", "string", "ui-monospace, SFMono-Regular, Menlo, monospace")
        def("editor.tabSize", "int", 4, min = 1, max = 32, scope = "language")
        def("editor.wordWrap", "enum", "off", options = listOf("off", "on", "wordWrapColumn", "bounded"), scope = "language")
        def("editor.folding", "boolean", true)
        def("editor.lineNumbers", "enum", "on", options = listOf("on", "off", "relative", "interval"))
        return defs.toString()
    }

    @Test
    fun seededDefaultsMigrateOnSchemaReplacement() {
        val sm = manager()
        // Baked-in defaults were seeded to disk on first load.
        assertEquals("on", sm.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        // Seeded 'on' equals the old baked default → Mythic default 'off' adopted.
        assertEquals("off", sm.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))
        val persisted = JSONObject(settingsFile().readText())
        assertEquals("off", persisted.getString(SettingsManager.KEY_EDITOR_WORD_WRAP))
    }

    @Test
    fun explicitNonDefaultValuesSurviveMigration() {
        settingsFile().writeText(
            JSONObject()
                .put(SettingsManager.KEY_EDITOR_WORD_WRAP, "bounded")
                .put(SettingsManager.KEY_EDITOR_FONT_SIZE, 20)
                .toString()
        )
        val sm = manager()

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        assertEquals("bounded", sm.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))
        assertEquals(20, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun invalidPersistedValuesFallBackPerKey() {
        settingsFile().writeText(
            JSONObject()
                .put(SettingsManager.KEY_EDITOR_FONT_SIZE, "big")
                .put(SettingsManager.KEY_EDITOR_WORD_WRAP, "bogus")
                .put(SettingsManager.KEY_EDITOR_TAB_SIZE, 7)
                .toString()
        )
        val sm = manager()

        // Load-time per-key fallback against the baked schema.
        assertEquals(14, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals("on", sm.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))
        assertEquals(7, sm.get<Int>(SettingsManager.KEY_EDITOR_TAB_SIZE))

        // After migration the seeded (default) wordWrap adopts Mythic's 'off'.
        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))
        assertEquals("off", sm.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))
        assertEquals(7, sm.get<Int>(SettingsManager.KEY_EDITOR_TAB_SIZE))
    }

    @Test
    fun deadCursorBlinkingDefinitionIsRemoved() {
        val sm = manager()
        assertTrue(
            SettingsManager.SCHEMA.any { it.key == SettingsManager.KEY_EDITOR_CURSOR_BLINKING }
        )

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        assertFalse(
            SettingsManager.SCHEMA.any { it.key == SettingsManager.KEY_EDITOR_CURSOR_BLINKING }
        )
        val persisted = JSONObject(settingsFile().readText())
        assertFalse(persisted.has(SettingsManager.KEY_EDITOR_CURSOR_BLINKING))
    }

    @Test
    fun crestOnlySettingsSurviveReplacement() {
        val sm = manager()
        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        assertEquals("vs-dark", sm.get<String>(SettingsManager.KEY_EDITOR_THEME))
        assertEquals("afterDelay", sm.get<String>(SettingsManager.KEY_FILES_AUTOSAVE))
        assertTrue(SettingsManager.SCHEMA.any { it.key == SettingsManager.KEY_TERMINAL_FONT_SIZE })
    }

    @Test
    fun setValidatesTypesEnumsAndRanges() {
        val sm = manager()
        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        // Fractional int rejected (no silent truncation).
        sm.set(SettingsManager.KEY_EDITOR_TAB_SIZE, 4.5)
        assertEquals(4, sm.get<Int>(SettingsManager.KEY_EDITOR_TAB_SIZE))

        // Out-of-range int clamped to schema max.
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 500)
        assertEquals(100, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))

        // Invalid enum rejected.
        sm.set(SettingsManager.KEY_EDITOR_WORD_WRAP, "bogus")
        assertEquals("off", sm.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))

        // Empty fontFamily rejected.
        sm.set(SettingsManager.KEY_EDITOR_FONT_FAMILY, "")
        assertEquals(
            "ui-monospace, SFMono-Regular, Menlo, monospace",
            sm.get<String>(SettingsManager.KEY_EDITOR_FONT_FAMILY)
        )

        // Wrong type (string for int) rejected, never coerced.
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, "20")
        assertEquals(100, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))

        // Unknown keys ignored.
        sm.set("editor.nope", 1)
        assertEquals(-1, sm.getOrDefault("editor.nope", -1))
    }

    @Test
    fun secondMergeIsIdempotentAndPreservesValues() {
        val sm = manager()
        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 22)

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))
        assertEquals(22, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun extensionThemeIdAcceptedBySetAndPersisted() {
        val sm = manager()

        sm.set(SettingsManager.KEY_EDITOR_THEME, "github-dark")

        assertEquals("github-dark", sm.get<String>(SettingsManager.KEY_EDITOR_THEME))
        val persisted = JSONObject(settingsFile().readText())
        assertEquals("github-dark", persisted.getString(SettingsManager.KEY_EDITOR_THEME))
    }

    @Test
    fun existingExtensionThemeSurvivesLoad() {
        settingsFile().writeText(
            JSONObject()
                .put(SettingsManager.KEY_EDITOR_THEME, "github-dark")
                .put(SettingsManager.KEY_EDITOR_FONT_SIZE, 20)
                .toString()
        )
        val sm = manager()

        assertEquals("github-dark", sm.get<String>(SettingsManager.KEY_EDITOR_THEME))
        assertEquals(20, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun extensionThemeSurvivesSchemaReplacement() {
        val sm = manager()
        sm.set(SettingsManager.KEY_EDITOR_THEME, "github-dark")
        assertEquals("github-dark", sm.get<String>(SettingsManager.KEY_EDITOR_THEME))

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        assertEquals("github-dark", sm.get<String>(SettingsManager.KEY_EDITOR_THEME))
        val persisted = JSONObject(settingsFile().readText())
        assertEquals("github-dark", persisted.getString(SettingsManager.KEY_EDITOR_THEME))
    }

    @Test
    fun invalidEnumValuesStillRejected() {
        val sm = manager()
        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        // Other enum settings keep strict validation.
        sm.set(SettingsManager.KEY_EDITOR_WORD_WRAP, "bogus")
        assertEquals("off", sm.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))

        // Empty theme id is rejected (non-empty required).
        sm.set(SettingsManager.KEY_EDITOR_THEME, "")
        assertEquals("vs-dark", sm.get<String>(SettingsManager.KEY_EDITOR_THEME))
    }

    @Test
    fun concurrentMergeAndSetsStayConsistent() {
        val sm = manager()
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())

        val merger = thread(start = true) {
            try {
                repeat(10) { sm.replaceEditorDefinitions(mythicSchemaJson()) }
            } catch (t: Throwable) {
                errors.add(t)
            }
        }
        val writers = (1..3).map { t ->
            thread(start = true) {
                try {
                    repeat(20) { i ->
                        sm.set(
                            SettingsManager.KEY_EDITOR_FONT_SIZE,
                            if ((i + t) % 2 == 0) 12 else 18
                        )
                    }
                } catch (err: Throwable) {
                    errors.add(err)
                }
            }
        }
        merger.join()
        writers.forEach { it.join() }

        assertTrue("no thread errors: $errors", errors.isEmpty())
        // Final persisted file is valid JSON with schema-valid values.
        val persisted = JSONObject(settingsFile().readText())
        val fontSize = persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE)
        assertTrue(fontSize == 12 || fontSize == 18)
        assertTrue(
            persisted.getString(SettingsManager.KEY_EDITOR_WORD_WRAP) in listOf("off", "on")
        )
    }
}
