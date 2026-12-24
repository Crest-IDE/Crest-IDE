package com.crestide.core.settings

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class SettingsManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    companion object {
        // SCHEMA is process-global and mutated by replaceEditorDefinitions;
        // snapshot the baked list before any test runs and restore it before
        // each test so tests (and restart simulations) start from baked defs.
        private var bakedSchemaSnapshot: List<SettingDefinition>? = null

        @BeforeClass
        @JvmStatic
        fun captureBakedSchema() {
            if (bakedSchemaSnapshot == null) {
                bakedSchemaSnapshot = SettingsManager.SCHEMA
            }
        }
    }

    @Before
    fun resetSchemaToBaked() {
        bakedSchemaSnapshot?.let { SettingsManager.SCHEMA = it }
    }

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
        // Adopted default lives in the runtime DefaultModel only — the
        // seeded user key is dropped, never persisted as "off". (With an
        // unchanged empty user layer the handshake may skip writing the
        // file entirely, so it might not exist yet.)
        if (settingsFile().exists()) {
            val persisted = JSONObject(settingsFile().readText())
            assertFalse(persisted.has(SettingsManager.KEY_EDITOR_WORD_WRAP))
        }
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
        // File may not exist at all when the handshake had nothing to persist.
        if (settingsFile().exists()) {
            val persisted = JSONObject(settingsFile().readText())
            assertFalse(persisted.has(SettingsManager.KEY_EDITOR_CURSOR_BLINKING))
        }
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
            !persisted.has(SettingsManager.KEY_EDITOR_WORD_WRAP) ||
                persisted.getString(SettingsManager.KEY_EDITOR_WORD_WRAP) in listOf("off", "on")
        )
    }

    @Test
    fun corruptJsonIsPreservedAndBackedUpOnLoad() {
        val corrupt = "{not valid json"
        settingsFile().writeText(corrupt)

        val sm = manager()

        // In-memory fallback to defaults; corrupt file itself untouched on load.
        assertEquals(14, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(corrupt, settingsFile().readText())
        val backup = File(tempFolder.root, "settings.json.bak")
        assertTrue(backup.exists())
        assertEquals(corrupt, backup.readText())

        // The next successful persist overwrites settings.json (backup remains).
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 20)
        val persisted = JSONObject(settingsFile().readText())
        assertEquals(20, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun missingFileLoadsEmptyUserModelWithoutSeeding() {
        assertFalse(settingsFile().exists())

        val sm = manager()

        // Missing file means an empty UserModel; nothing is seeded or written.
        assertFalse(settingsFile().exists())
        assertEquals(0, sm.getSettingsJsonObject().length())
        // Defaults remain available from the runtime EffectiveModel.
        assertEquals(14, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(14, sm.getEffectiveSettingsJsonObject().getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun successfulPersistLeavesNoTempFiles() {
        val sm = manager()
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 18)

        val leftovers = tempFolder.root.listFiles()?.filter { it.name.contains(".tmp.") } ?: emptyList()
        assertTrue("temp files left behind: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun concurrentWritersAndReadersNeverSeePartialJson() {
        val smA = manager()
        val smB = manager()
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val stop = AtomicBoolean(false)

        val reader = thread(start = true) {
            while (!stop.get()) {
                // Missing file is a valid state now (empty UserModel, created
                // lazily on first persist); only parse failures of an
                // existing file count as torn reads.
                if (!settingsFile().exists()) continue
                try {
                    JSONObject(settingsFile().readText())
                } catch (t: Throwable) {
                    errors.add(t)
                    return@thread
                }
            }
        }
        val writers = listOf(smA, smB).map { sm ->
            thread(start = true) {
                try {
                    repeat(30) { i ->
                        sm.set(
                            SettingsManager.KEY_EDITOR_FONT_SIZE,
                            if (i % 2 == 0) 12 else 18
                        )
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }
        }
        writers.forEach { it.join() }
        stop.set(true)
        reader.join()

        assertTrue("no thread errors: $errors", errors.isEmpty())
        val persisted = JSONObject(settingsFile().readText())
        assertTrue(persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE) in listOf(12, 18))
    }

    @Test
    fun defaultsAreNeverWrittenToDisk() {
        val sm = manager()
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 18)

        val persisted = JSONObject(settingsFile().readText())
        assertEquals(18, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        // Every other key is runtime-default only; none may appear in the file.
        assertFalse(persisted.has(SettingsManager.KEY_EDITOR_TAB_SIZE))
        assertFalse(persisted.has(SettingsManager.KEY_EDITOR_WORD_WRAP))
        assertFalse(persisted.has(SettingsManager.KEY_EDITOR_THEME))
        assertFalse(persisted.has(SettingsManager.KEY_FILES_AUTOSAVE_DELAY))
    }

    @Test
    fun unknownKeysSurviveLoadAndPersist() {
        settingsFile().writeText(
            JSONObject()
                .put("custom.unknown", 123)
                .put("editor.suggest.enabled", false)
                .put(SettingsManager.KEY_EDITOR_FONT_SIZE, 20)
                .toString()
        )

        val sm = manager()
        val effective = sm.getEffectiveSettingsJsonObject()
        assertEquals(123, effective.getInt("custom.unknown"))
        assertEquals(false, effective.getBoolean("editor.suggest.enabled"))

        sm.set(SettingsManager.KEY_EDITOR_TAB_SIZE, 6)

        val persisted = JSONObject(settingsFile().readText())
        assertEquals(123, persisted.getInt("custom.unknown"))
        assertEquals(false, persisted.getBoolean("editor.suggest.enabled"))
        assertEquals(6, persisted.getInt(SettingsManager.KEY_EDITOR_TAB_SIZE))
        assertEquals(20, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun explicitValueEqualToDefaultRemainsStored() {
        val sm = manager()
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 14)

        val persisted = JSONObject(settingsFile().readText())
        assertTrue(persisted.has(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(14, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(14, sm.getSettingsJsonObject().getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun resetRemovesOnlyRequestedKey() {
        val sm = manager()
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 20)
        sm.set(SettingsManager.KEY_EDITOR_TAB_SIZE, 7)

        sm.reset(SettingsManager.KEY_EDITOR_FONT_SIZE)

        val persisted = JSONObject(settingsFile().readText())
        assertFalse(persisted.has(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(7, persisted.getInt(SettingsManager.KEY_EDITOR_TAB_SIZE))
        // Effective value falls back to the runtime default.
        assertEquals(14, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    // ---------------------------------------------------------------------
    // window.* visibility settings (Crest-owned, must survive the Mythic swap)
    // ---------------------------------------------------------------------

    @Test
    fun windowVisibilitySettingsDefaultToVisible() {
        val sm = manager()

        assertEquals(false, sm.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR))
        assertEquals(false, sm.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
        // Defaults are runtime-only: nothing is written to disk for them.
        assertTrue(!settingsFile().exists() || !JSONObject(settingsFile().readText())
            .has(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
    }

    @Test
    fun windowVisibilitySettingsAreRegisteredInWindowCategory() {
        val defs = SettingsManager.SCHEMA.filter { it.category == SettingsManager.CAT_WINDOW }

        assertEquals(2, defs.size)
        defs.forEach { def ->
            assertEquals(SettingType.BOOLEAN, def.type)
            assertEquals(false, def.defaultValue)
            assertFalse(def.description.isBlank())
            assertFalse(def.title.isBlank())
        }
        assertEquals(
            setOf(
                SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR,
                SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS
            ),
            defs.map { it.key }.toSet()
        )
        // The Window category must render as its own group in the settings screen.
        assertEquals("Window", SettingsManager.CAT_WINDOW)
    }

    @Test
    fun windowVisibilitySettingsPersistAndSurviveReload() {
        val sm = manager()
        sm.set(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR, true)
        sm.set(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS, true)

        val persisted = JSONObject(settingsFile().readText())
        assertTrue(persisted.getBoolean(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR))
        assertTrue(persisted.getBoolean(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))

        // A fresh manager over the same file is the restart / activity-recreation path.
        val restarted = manager()
        assertEquals(true, restarted.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR))
        assertEquals(true, restarted.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
    }

    @Test
    fun windowVisibilitySettingsRejectNonBooleanValues() {
        val sm = manager()

        sm.set(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR, "true")
        sm.set(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS, 1)

        // Rejected values never reach the effective model nor the file.
        assertEquals(false, sm.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR))
        assertEquals(false, sm.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
        assertTrue(!settingsFile().exists() || !JSONObject(settingsFile().readText())
            .has(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR))

        // A boolean written straight into settings.json is accepted on load.
        settingsFile().writeText(
            JSONObject().put(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS, true).toString()
        )
        assertEquals(true, manager().get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
    }

    @Test
    fun windowVisibilitySettingsResetAndNotifyListeners() {
        val sm = manager()
        val seen = mutableListOf<Pair<String, Any>>()
        sm.addChangeListener { key, value -> seen.add(key to value) }

        sm.set(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS, true)
        assertTrue(sm.isModified(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))

        sm.reset(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS)
        assertFalse(sm.isModified(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
        assertEquals(false, sm.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
        assertFalse(
            JSONObject(settingsFile().readText()).has(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS)
        )

        // set() + reset() each notify once with a boolean for this key.
        val forKey = seen.filter { it.first == SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS }
        assertEquals(listOf(true, false), forKey.map { it.second })
    }

    @Test
    fun windowVisibilitySettingsSurviveMythicSchemaReplacement() {
        val sm = manager()
        sm.set(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR, true)
        sm.set(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS, true)

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        // Crest-owned window.* definitions and values must not be replaced.
        assertTrue(
            SettingsManager.SCHEMA.any { it.key == SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR }
        )
        assertTrue(
            SettingsManager.SCHEMA.any { it.key == SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS }
        )
        assertEquals(true, sm.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_STATUS_BAR))
        assertEquals(true, sm.get<Boolean>(SettingsManager.KEY_WINDOW_HIDE_EXTRA_KEYS))
    }

    @Test
    fun rc2MigrationRunsOnceAndExplicitWordWrapSurvivesRestart() {
        // First process: migration pass runs and is persisted internally.
        val sm1 = manager()
        assertTrue(sm1.replaceEditorDefinitions(mythicSchemaJson()))
        sm1.set(SettingsManager.KEY_EDITOR_WORD_WRAP, "on")
        val persistedAfterSet = settingsFile().readText()
        assertEquals("on", JSONObject(persistedAfterSet).getString(SettingsManager.KEY_EDITOR_WORD_WRAP))

        // Second process: baked schema restored, fresh manager instance.
        SettingsManager.SCHEMA = bakedSchemaSnapshot!!
        val sm2 = manager()
        assertTrue(sm2.replaceEditorDefinitions(mythicSchemaJson()))

        // Explicit "on" (equal to the OLD baked default) must survive:
        // R3 must not re-run, and the unchanged user layer is not rewritten.
        assertEquals("on", sm2.get<String>(SettingsManager.KEY_EDITOR_WORD_WRAP))
        assertEquals(persistedAfterSet, settingsFile().readText())
    }

    @Test
    fun rc3ValuesBeyondBakedRangesSurviveHandshake() {
        settingsFile().writeText(
            JSONObject()
                .put(SettingsManager.KEY_EDITOR_FONT_SIZE, 50)
                .put(SettingsManager.KEY_EDITOR_TAB_SIZE, 16)
                .toString()
        )

        val sm = manager()
        // Deferred validation: pre-handshake effective passes values through.
        assertEquals(50, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(16, sm.get<Int>(SettingsManager.KEY_EDITOR_TAB_SIZE))

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))

        assertEquals(50, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(16, sm.get<Int>(SettingsManager.KEY_EDITOR_TAB_SIZE))
        val persisted = JSONObject(settingsFile().readText())
        assertEquals(50, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(16, persisted.getInt(SettingsManager.KEY_EDITOR_TAB_SIZE))
    }

    @Test
    fun rc3SetBeyondBakedRangeBeforeHandshakeIsRetained() {
        val sm = manager()

        // Baked fontSize max is 32; Mythic max is 100. Pre-registration
        // editor writes defer range validation instead of clamping to 32.
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 50)
        assertEquals(50, JSONObject(settingsFile().readText()).getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(50, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))

        assertTrue(sm.replaceEditorDefinitions(mythicSchemaJson()))
        assertEquals(50, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun deepSnapshotMutationsCannotAffectUserModelOrHash() {
        settingsFile().writeText(
            JSONObject()
                .put(SettingsManager.KEY_FILES_EXCLUDE, JSONObject().put("**/build", true))
                .put("custom.nested", JSONObject().put("list", JSONArray().put(1).put(2)))
                .put(SettingsManager.KEY_EDITOR_FONT_SIZE, 20)
                .toString()
        )
        val sm = manager()
        val snapshot = sm.getUserModelSnapshot()
        val hashBefore = snapshot.serializedHash

        // Mutate every nested container handed out in the snapshot.
        @Suppress("UNCHECKED_CAST")
        (snapshot.model[SettingsManager.KEY_FILES_EXCLUDE] as MutableMap<String, Any>)["**/evil"] = true
        (snapshot.model["custom.nested"] as JSONObject).put("injected", true)
        ((snapshot.model["custom.nested"] as JSONObject).getJSONArray("list") as JSONArray).put(99)
        (snapshot.model as MutableMap<String, Any>).remove(SettingsManager.KEY_EDITOR_FONT_SIZE)

        val fresh = sm.getUserModelSnapshot()
        assertEquals(hashBefore, fresh.serializedHash)
        assertEquals(snapshot.revision, fresh.revision)
        @Suppress("UNCHECKED_CAST")
        val excludes = fresh.model[SettingsManager.KEY_FILES_EXCLUDE] as Map<String, Any>
        assertFalse(excludes.containsKey("**/evil"))
        val nested = fresh.model["custom.nested"] as JSONObject
        assertFalse(nested.has("injected"))
        assertEquals(2, nested.getJSONArray("list").length())
        assertEquals(20, fresh.model[SettingsManager.KEY_EDITOR_FONT_SIZE])
    }

    @Test
    fun revisionBumpsOnlyWhenSerializedUserModelChanges() {
        val sm = manager()
        val seen = mutableListOf<Pair<Long, String>>()
        sm.addUserModelChangeListener { rev, hash -> seen.add(rev to hash) }

        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 14)
        assertEquals(1, seen.size)
        val revAfterFirstSet = sm.getUserModelSnapshot().revision
        assertEquals(seen[0].first, revAfterFirstSet)
        assertEquals(seen[0].second, sm.getUserModelSnapshot().serializedHash)

        // Identical write: serialized form unchanged, no bump, no notification.
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 14)
        assertEquals(1, seen.size)
        assertEquals(revAfterFirstSet, sm.getUserModelSnapshot().revision)

        // Explicit-default removal is a UserModel change even though effective is unchanged.
        sm.reset(SettingsManager.KEY_EDITOR_FONT_SIZE)
        assertEquals(2, seen.size)
        assertEquals(revAfterFirstSet + 1, seen[1].first)
    }

    @Test
    fun bufferMergeCleanAppliesAndPersists() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)

        val outcome = sm.applyBufferMerge(base, """{"editor.fontSize":20}""")

        assertTrue(outcome is SettingsManager.BufferMergeOutcome.Success)
        outcome as SettingsManager.BufferMergeOutcome.Success
        assertTrue(outcome.conflicts.isEmpty())
        assertEquals(20, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(20, JSONObject(settingsFile().readText()).getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun bufferMergeConflictKeepsDiskAndIsIdempotent() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 18)

        val first = sm.applyBufferMerge(base, """{"editor.fontSize":20}""")
        assertTrue(first is SettingsManager.BufferMergeOutcome.Success)
        first as SettingsManager.BufferMergeOutcome.Success
        assertEquals(listOf(SettingsManager.KEY_EDITOR_FONT_SIZE), first.conflicts)
        assertEquals(18, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(18, JSONObject(settingsFile().readText()).getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))

        val second = sm.applyBufferMerge(
            SettingsBaseState.Valid(first.nextBase), """{"editor.fontSize":20}"""
        )
        assertTrue(second is SettingsManager.BufferMergeOutcome.Success)
        second as SettingsManager.BufferMergeOutcome.Success
        assertEquals(listOf(SettingsManager.KEY_EDITOR_FONT_SIZE), second.conflicts)
        assertEquals(18, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun bufferMergeInvalidJsonAndInvalidValuesNeverTouchDisk() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        val diskBefore = settingsFile().readText()

        val parseOutcome = sm.applyBufferMerge(base, "{oops")
        assertTrue(parseOutcome is SettingsManager.BufferMergeOutcome.ParseFailure)
        assertEquals(diskBefore, settingsFile().readText())
        assertEquals(14, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))

        val invalidOutcome = sm.applyBufferMerge(base, """{"editor.fontSize":"big"}""")
        assertTrue(invalidOutcome is SettingsManager.BufferMergeOutcome.Success)
        invalidOutcome as SettingsManager.BufferMergeOutcome.Success
        assertEquals(listOf(SettingsManager.KEY_EDITOR_FONT_SIZE), invalidOutcome.invalidKeys)
        assertEquals(14, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun untrustedBaseRecoveryOverlaysBufferOntoManagerState() {
        settingsFile().writeText("{corrupt")
        val sm = manager()
        assertTrue(File(tempFolder.root, "settings.json.bak").exists())

        val outcome = sm.applyBufferMerge(
            SettingsBaseState.UntrustedInvalidDisk, """{"editor.fontSize":22}"""
        )

        assertTrue(outcome is SettingsManager.BufferMergeOutcome.Success)
        assertEquals(22, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(22, JSONObject(settingsFile().readText()).getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun untrustedBaseWithNowValidDiskRequiresReopen() {
        settingsFile().writeText("{corrupt")
        val sm = manager()
        // Disk becomes valid externally; untrusted buffer must not merge blindly.
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 30).toString())

        val outcome = sm.applyBufferMerge(
            SettingsBaseState.UntrustedInvalidDisk, """{"editor.fontSize":22}"""
        )

        assertTrue(outcome is SettingsManager.BufferMergeOutcome.UntrustedBase)
        // Manager adopted the valid disk during reconciliation.
        assertEquals(30, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun conditionalPersistRetriesAfterExternalChangeBeforeRename() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        var fired = false
        sm.persistCheckpointHook = { stage ->
            if (stage == SettingsManager.PersistStage.BeforeDiskHashCheck && !fired) {
                fired = true
                settingsFile().writeText(
                    JSONObject()
                        .put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14)
                        .put(SettingsManager.KEY_EDITOR_TAB_SIZE, 9)
                        .toString()
                )
            }
        }
        try {
            val outcome = sm.applyBufferMerge(base, """{"editor.fontSize":20}""")
            assertTrue(outcome is SettingsManager.BufferMergeOutcome.Success)
        } finally {
            sm.persistCheckpointHook = null
        }
        val persisted = JSONObject(settingsFile().readText())
        assertEquals(20, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(9, persisted.getInt(SettingsManager.KEY_EDITOR_TAB_SIZE))
    }

    @Test
    fun conditionalPersistExhaustsRetriesAndPreservesExternalDisk() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        var writes = 0
        sm.persistCheckpointHook = { stage ->
            if (stage == SettingsManager.PersistStage.BeforeDiskHashCheck) {
                writes++
                // External writer preserves current keys, changes only tabSize.
                val current = JSONObject(settingsFile().readText())
                settingsFile().writeText(
                    current.put(SettingsManager.KEY_EDITOR_TAB_SIZE, 20 + writes).toString()
                )
            }
        }
        var outcome: SettingsManager.BufferMergeOutcome? = null
        try {
            outcome = sm.applyBufferMerge(base, """{"editor.fontSize":20}""")
        } finally {
            sm.persistCheckpointHook = null
        }
        assertTrue(outcome is SettingsManager.BufferMergeOutcome.PersistFailed)
        assertTrue((outcome as SettingsManager.BufferMergeOutcome.PersistFailed).diskChangedExhausted)
        val persisted = JSONObject(settingsFile().readText())
        assertEquals(20 + writes, persisted.getInt(SettingsManager.KEY_EDITOR_TAB_SIZE))
        // External writes preserved the on-disk fontSize; the buffer's 20 never landed.
        assertEquals(14, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        val tmpLeftovers = tempFolder.root.listFiles()?.filter { it.name.contains(".tmp.") } ?: emptyList()
        assertTrue("temp files left behind: $tmpLeftovers", tmpLeftovers.isEmpty())
    }

    @Test
    fun postPersistVerificationDetectsExternalOverwriteAndRetries() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        var fired = false
        sm.persistCheckpointHook = { stage ->
            if (stage == SettingsManager.PersistStage.AfterRename && !fired) {
                fired = true
                // External writer preserves current keys, adds its tabSize change.
                val current = JSONObject(settingsFile().readText())
                settingsFile().writeText(
                    current.put(SettingsManager.KEY_EDITOR_TAB_SIZE, 7).toString()
                )
            }
        }
        try {
            val outcome = sm.applyBufferMerge(base, """{"editor.fontSize":20}""")
            assertTrue(outcome is SettingsManager.BufferMergeOutcome.Success)
        } finally {
            sm.persistCheckpointHook = null
        }
        val persisted = JSONObject(settingsFile().readText())
        assertEquals(20, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(7, persisted.getInt(SettingsManager.KEY_EDITOR_TAB_SIZE))
    }

    @Test
    fun afterDiskHashCheckExternalWriteLosesToRenameWithoutCorruption() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        var fired = false
        sm.persistCheckpointHook = { stage ->
            if (stage == SettingsManager.PersistStage.AfterDiskHashCheck && !fired) {
                fired = true
                // External write lands after validation, before rename:
                // documented TOCTOU residue — rename wins, file stays valid.
                val current = JSONObject(settingsFile().readText())
                settingsFile().writeText(
                    current.put(SettingsManager.KEY_EDITOR_TAB_SIZE, 3).toString()
                )
            }
        }
        try {
            val outcome = sm.applyBufferMerge(base, """{"editor.fontSize":20}""")
            assertTrue(outcome is SettingsManager.BufferMergeOutcome.Success)
        } finally {
            sm.persistCheckpointHook = null
        }
        val persisted = JSONObject(settingsFile().readText())
        assertEquals(20, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertFalse(persisted.has(SettingsManager.KEY_EDITOR_TAB_SIZE))
    }

    @Test
    fun missingBaseIsRefusedWithoutTouchingDisk() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val diskBefore = settingsFile().readText()

        val outcome = sm.applyBufferMerge(SettingsBaseState.Missing, """{"editor.fontSize":20}""")

        assertTrue(outcome is SettingsManager.BufferMergeOutcome.UntrustedBase)
        assertEquals(diskBefore, settingsFile().readText())
        assertEquals(14, sm.get<Int>(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun snapshotHashAlwaysMatchesSnapshotModelUnderConcurrentCommits() {
        val sm = manager()
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val writer = thread(start = true) {
            try {
                repeat(40) { i ->
                    sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, if (i % 2 == 0) 12 else 18)
                }
            } catch (t: Throwable) {
                errors.add(t)
            }
        }
        var lastRevision = -1L
        repeat(200) {
            val snapshot = sm.getUserModelSnapshot()
            val ownHash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(snapshot.serialized.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            assertEquals(ownHash, snapshot.serializedHash)
            // The snapshot's serialized form parses back to its exact model.
            assertEquals(snapshot.model, sm.parseUserModelJson(snapshot.serialized))
            assertTrue("revision went backwards", snapshot.revision >= lastRevision)
            lastRevision = snapshot.revision
        }
        writer.join()
        assertTrue("writer errors: $errors", errors.isEmpty())
    }

    // Save-and-close path (persistAndCloseTab routes settings.json through
    // applyBufferMerge and closes only on clean Success). These cover the
    // manager outcomes that gate the VM's close decision.

    @Test
    fun saveAndCloseUiAndEditorChangesBothSurviveMerge() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        // Settings UI change lands on disk after the buffer was loaded.
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 18)
        // Buffer (based on the loaded snapshot) changes a different key.
        val outcome = sm.applyBufferMerge(
            base, """{"editor.fontSize":14,"editor.tabSize":8}"""
        )
        assertTrue(outcome is SettingsManager.BufferMergeOutcome.Success)
        outcome as SettingsManager.BufferMergeOutcome.Success
        assertTrue(outcome.conflicts.isEmpty())
        // Clean outcome => VM closes the tab; both changes are on disk.
        val persisted = JSONObject(settingsFile().readText())
        assertEquals(18, persisted.getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
        assertEquals(8, persisted.getInt(SettingsManager.KEY_EDITOR_TAB_SIZE))
    }

    @Test
    fun saveAndCloseConflictOutcomeKeepsDiskValues() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        sm.set(SettingsManager.KEY_EDITOR_FONT_SIZE, 18)

        val outcome = sm.applyBufferMerge(base, """{"editor.fontSize":20}""")

        // Non-clean outcome => VM keeps the tab open and dirty (buffer intact).
        assertTrue(outcome is SettingsManager.BufferMergeOutcome.Success)
        outcome as SettingsManager.BufferMergeOutcome.Success
        assertEquals(listOf(SettingsManager.KEY_EDITOR_FONT_SIZE), outcome.conflicts)
        assertEquals(18, JSONObject(settingsFile().readText()).getInt(SettingsManager.KEY_EDITOR_FONT_SIZE))
    }

    @Test
    fun saveAndCloseInvalidJsonOutcomeKeepsDiskUntouched() {
        settingsFile().writeText(JSONObject().put(SettingsManager.KEY_EDITOR_FONT_SIZE, 14).toString())
        val sm = manager()
        val base = SettingsBaseState.Valid(sm.parseUserModelJson(settingsFile().readText())!!)
        val diskBefore = settingsFile().readText()

        val outcome = sm.applyBufferMerge(base, "{not json")

        assertTrue(outcome is SettingsManager.BufferMergeOutcome.ParseFailure)
        assertEquals(diskBefore, settingsFile().readText())
    }
}
