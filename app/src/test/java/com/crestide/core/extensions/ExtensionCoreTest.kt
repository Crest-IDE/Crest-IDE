package com.crestide.core.extensions

import com.crestide.core.extensions.contributions.ContributionApplier
import com.crestide.core.extensions.host.CapabilityGranter
import com.crestide.core.extensions.host.ExtensionHost
import com.crestide.core.extensions.host.RpcProxyId
import com.crestide.core.extensions.host.RpcRequest
import com.crestide.core.extensions.loader.ExtensionManifestParser
import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.loader.ExtensionScanner
import com.crestide.core.extensions.loader.ExtensionStateStore
import com.crestide.core.extensions.model.Disposable
import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.extensions.model.ExtensionState
import com.crestide.core.logger.AppLogger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExtensionCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parses valid manifest with capabilities and contributions`() {
        val json = """
            {
              "schemaVersion": 1,
              "id": "crest.python-pack",
              "name": "Python Pack",
              "version": "1.0.0",
              "main": "dist/extension.js",
              "activationEvents": ["onLanguage:python"],
              "capabilities": ["commands", "editor:read"],
              "contributes": {
                "commands": [
                  { "command": "python.run", "title": "Run Python File", "category": "Python" }
                ],
                "languages": [
                  { "id": "python", "extensions": [".py"], "grammar": "grammars/python.wasm" }
                ],
                "themes": [
                  { "id": "crest-dark", "label": "Crest Dark", "path": "themes/dark.json" }
                ]
              }
            }
        """.trimIndent()

        val result = ExtensionManifestParser.parse(json)
        assertTrue(result.isSuccess)
        val manifest = result.getOrThrow()
        assertEquals("crest.python-pack", manifest.id)
        assertTrue(ExtensionCapability.COMMANDS in manifest.capabilities)
        assertEquals(1, manifest.contributes.commands.size)
        assertEquals(1, manifest.contributes.languages.size)
        assertEquals(1, manifest.contributes.themes.size)
    }

    @Test
    fun `rejects path traversal and unsupported schema versions`() {
        val traversalJson = """
            {
              "schemaVersion": 1,
              "id": "bad.ext",
              "name": "Bad",
              "version": "1.0.0",
              "main": "../../etc/passwd"
            }
        """.trimIndent()
        assertTrue(ExtensionManifestParser.parse(traversalJson).isFailure)

        val futureSchemaJson = """
            {
              "schemaVersion": 99,
              "id": "future.ext",
              "name": "Future",
              "version": "1.0.0"
            }
        """.trimIndent()
        assertTrue(ExtensionManifestParser.parse(futureSchemaJson).isFailure)
    }

    @Test
    fun `registry applies and disposes contributions on state changes`() {
        val extDir = tempFolder.newFolder("sample-ext")
        File(extDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "crest.sample",
              "name": "Sample",
              "version": "0.1.0",
              "activationEvents": ["onCommand:sample.hello"],
              "capabilities": ["commands"]
            }
            """.trimIndent()
        )

        var disposed = false
        var appliedCount = 0
        val applier = ContributionApplier {
            appliedCount++
            Disposable { disposed = true }
        }

        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root), listOf(applier))
        registry.refresh()

        assertEquals(1, registry.extensions.value.size)
        assertEquals(1, appliedCount)
        assertFalse(disposed)

        registry.updateState("crest.sample", ExtensionState.DISABLED)
        assertTrue(disposed)
    }

    @Test
    fun `extension host enforces capabilities on rpc calls`() {
        val extDir = tempFolder.newFolder("cap-ext")
        File(extDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "crest.cap",
              "name": "Cap Test",
              "version": "0.1.0",
              "activationEvents": ["onLanguage:kotlin"],
              "capabilities": ["editor:read"]
            }
            """.trimIndent()
        )

        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root))
        registry.refresh()

        val host = ExtensionHost(registry, CapabilityGranter())
        host.registerHandler(RpcProxyId.MAIN_THREAD_EDITOR, "getText", ExtensionCapability.EDITOR_READ) { _, _ ->
            "fun main() {}"
        }
        host.registerHandler(RpcProxyId.MAIN_THREAD_WORKSPACE, "writeFile", ExtensionCapability.WORKSPACE_WRITE) { _, _ ->
            true
        }

        host.onActivationEvent("onLanguage:kotlin")
        assertEquals(ExtensionState.ACTIVE, registry.getById("crest.cap")?.state)

        val allowedReq = RpcRequest(
            id = "1",
            extensionId = "crest.cap",
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR.value,
            method = "getText"
        ).toJson()
        val allowedResp = JSONObject(host.handleIncomingRpc(allowedReq).toJson())
        assertEquals("fun main() {}", allowedResp.getString("result"))

        val deniedReq = RpcRequest(
            id = "2",
            extensionId = "crest.cap",
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE.value,
            method = "writeFile"
        ).toJson()
        val deniedResp = JSONObject(host.handleIncomingRpc(deniedReq).toJson())
        assertNotNull(deniedResp.optJSONObject("error"))
        assertTrue(deniedResp.getJSONObject("error").getString("message").contains("workspace:write"))
    }

    @Test
    fun `allows double-dot filenames and deduplicates extension ids`() {
        val valid = ExtensionManifestParser.parse(
            """
            {
              "schemaVersion": 1,
              "id": "crest.dots",
              "name": "Dots",
              "version": "1.0.0",
              "main": "dist/foo..bar.js"
            }
            """.trimIndent()
        )
        assertTrue(valid.isSuccess)

        val dirA = tempFolder.newFolder("a-ext")
        val dirB = tempFolder.newFolder("b-ext")
        val manifest = """
            {
              "schemaVersion": 1,
              "id": "crest.dup",
              "name": "Dup",
              "version": "1.0.0"
            }
        """.trimIndent()
        File(dirA, "extension.json").writeText(manifest)
        File(dirB, "extension.json").writeText(manifest)

        val scanned = ExtensionScanner(tempFolder.root).scanAll()
        assertEquals(1, scanned.size)
    }

    @Test
    fun `host rejects spoofed token and marks worker activation errors`() {
        val extDir = tempFolder.newFolder("auth-ext")
        File(extDir, "main.js").writeText("exports.activate = function() {};")
        File(extDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "crest.auth",
              "name": "Auth",
              "version": "0.1.0",
              "main": "main.js",
              "capabilities": ["editor:read"]
            }
            """.trimIndent()
        )

        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root))
        registry.refresh()

        var incomingHandler: ((String) -> Unit)? = null
        val sentMessages = mutableListOf<String>()
        var deactivatedId: String? = null
        val fakeTransport = object : com.crestide.core.extensions.host.ExtensionTransport {
            override fun sendToExtension(messageJson: String) {
                sentMessages.add(messageJson)
            }
            override fun setIncomingHandler(handler: (String) -> Unit) {
                incomingHandler = handler
            }
            override fun dispose() {}
        }

        val host = ExtensionHost(
            registry = registry,
            capabilityGranter = CapabilityGranter(),
            transport = fakeTransport,
            onDeactivated = { deactivatedId = it }
        )
        host.registerHandler(RpcProxyId.MAIN_THREAD_EDITOR, "getText", ExtensionCapability.EDITOR_READ) { _, _ -> "ok" }

        assertTrue(host.activate("crest.auth"))
        val activateMsg = JSONObject(sentMessages.first())
        val activateRpcId = activateMsg.getString("id")

        // Spoofed RPC without matching token must be rejected
        val spoofed = RpcRequest(
            id = "99",
            extensionId = "crest.auth",
            proxyId = RpcProxyId.MAIN_THREAD_EDITOR.value,
            method = "getText",
            authToken = "wrong-token"
        ).toJson()
        val spoofedResp = JSONObject(host.handleIncomingRpc(spoofed).toJson())
        assertTrue(spoofedResp.getJSONObject("error").getString("message").contains("auth token"))

        // Deactivate triggers cleanup callback
        host.deactivate("crest.auth")
        assertEquals("crest.auth", deactivatedId)

        // Re-enable and re-activate, then simulate worker-side activation failure
        registry.updateState("crest.auth", ExtensionState.INSTALLED)
        assertTrue(host.activate("crest.auth"))
        val secondActivateId = JSONObject(sentMessages.last()).getString("id")
        incomingHandler?.invoke(
            JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", secondActivateId)
                put("error", JSONObject().put("message", "SyntaxError in main.js"))
            }.toString()
        )
        assertEquals(ExtensionState.ERROR, registry.getById("crest.auth")?.state)
        assertNotNull(activateRpcId)
    }

    @Test
    fun `state store persists disabled extension ids across instances`() {
        val storeA = ExtensionStateStore(tempFolder.root)
        assertTrue(storeA.loadDisabledIds().isEmpty())

        storeA.setDisabled("crest.demo", disabled = true)
        storeA.setDisabled("crest.other", disabled = true)
        storeA.setDisabled("crest.demo", disabled = false)

        val storeB = ExtensionStateStore(tempFolder.root)
        val reloaded = storeB.loadDisabledIds()
        assertEquals(setOf("crest.other"), reloaded)
    }

    @Test
    fun `host captures worker logs and transitions active extensions on worker crash`() {
        val extDir = tempFolder.newFolder("crash-ext")
        File(extDir, "main.js").writeText("exports.activate = function() {};")
        File(extDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "crest.crash",
              "name": "Crash Test",
              "version": "0.1.0",
              "main": "main.js"
            }
            """.trimIndent()
        )

        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root))
        registry.refresh()

        var incomingHandler: ((String) -> Unit)? = null
        val deactivated = mutableListOf<String>()
        val fakeTransport = object : com.crestide.core.extensions.host.ExtensionTransport {
            override fun sendToExtension(messageJson: String) {}
            override fun setIncomingHandler(handler: (String) -> Unit) {
                incomingHandler = handler
            }
            override fun dispose() {}
        }

        AppLogger.clear()
        val host = ExtensionHost(
            registry = registry,
            capabilityGranter = CapabilityGranter(),
            transport = fakeTransport,
            onDeactivated = { deactivated.add(it) }
        )

        assertTrue(host.activate("crest.crash"))
        assertEquals(ExtensionState.ACTIVE, registry.getById("crest.crash")?.state)

        incomingHandler?.invoke(
            JSONObject().apply {
                put("__workerLog", true)
                put("level", "warn")
                put("message", "worker debug ping")
            }.toString()
        )
        assertTrue(AppLogger.getAllLogs().contains("worker debug ping"))

        incomingHandler?.invoke(
            JSONObject().apply {
                put("__workerError", true)
                put("message", "ReferenceError: boom")
            }.toString()
        )
        val ext = registry.getById("crest.crash")
        assertEquals(ExtensionState.ERROR, ext?.state)
        assertEquals("ReferenceError: boom", ext?.errorMessage)
        assertEquals(listOf("crest.crash"), deactivated)

        // Verify deactivateAll clears active extensions cleanly
        registry.updateState("crest.crash", ExtensionState.INSTALLED)
        assertTrue(host.activate("crest.crash"))
        host.deactivateAll()
        assertEquals(ExtensionState.DISABLED, registry.getById("crest.crash")?.state)
    }

    @Test
    fun `workspace rpc handler confines reads and writes to workspace root`() {
        val extRoot = tempFolder.newFolder("ext-root")
        val workspaceRoot = tempFolder.newFolder("ws-root")
        File(workspaceRoot, "src").mkdirs()
        File(workspaceRoot, "src/App.kt").writeText("fun app() {}")
        File(workspaceRoot, "README.md").writeText("# Crest")

        val extDir = File(extRoot, "ws-ext").apply { mkdirs() }
        File(extDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "crest.ws",
              "name": "Workspace Test",
              "version": "0.1.0",
              "capabilities": ["workspace:read", "workspace:write"]
            }
            """.trimIndent()
        )

        val registry = ExtensionRegistry(ExtensionScanner(extRoot))
        registry.refresh()

        val host = ExtensionHost(registry, CapabilityGranter())
        com.crestide.core.extensions.host.WorkspaceRpcHandler.register(host) { workspaceRoot }
        assertTrue(host.activate("crest.ws"))

        val readReq = RpcRequest(
            id = "w1",
            extensionId = "crest.ws",
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE.value,
            method = "readFile",
            params = JSONObject().put("path", "src/App.kt")
        ).toJson()
        assertEquals("fun app() {}", JSONObject(host.handleIncomingRpc(readReq).toJson()).getString("result"))

        val traversalReq = RpcRequest(
            id = "w2",
            extensionId = "crest.ws",
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE.value,
            method = "readFile",
            params = JSONObject().put("path", "../ext-root/ws-ext/extension.json")
        ).toJson()
        val traversalErr = JSONObject(host.handleIncomingRpc(traversalReq).toJson()).optJSONObject("error")
        assertNotNull(traversalErr)

        val writeReq = RpcRequest(
            id = "w3",
            extensionId = "crest.ws",
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE.value,
            method = "writeFile",
            params = JSONObject().put("path", "out/generated.txt").put("content", "hello")
        ).toJson()
        assertTrue(JSONObject(host.handleIncomingRpc(writeReq).toJson()).getBoolean("result"))
        assertEquals("hello", File(workspaceRoot, "out/generated.txt").readText())

        val findReq = RpcRequest(
            id = "w4",
            extensionId = "crest.ws",
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE.value,
            method = "findFiles",
            params = JSONObject().put("glob", "**/*.kt")
        ).toJson()
        val found = JSONObject(host.handleIncomingRpc(findReq).toJson()).getJSONArray("result")
        assertEquals(1, found.length())
        assertEquals("src/App.kt", found.getString(0))
    }

    @Test
    fun `theme applier registers vscode theme into ThemeRegistry and disposes cleanly`() {
        val extDir = tempFolder.newFolder("tokyo-theme")
        File(extDir, "themes").mkdirs()
        File(extDir, "themes/tokyo.json").writeText(
            """
            {
              "name": "Tokyo Night",
              "type": "dark",
              "colors": {
                "editor.background": "#1A1B26",
                "editor.foreground": "#C0CAF5",
                "sideBar.background": "#16161E",
                "button.background": "#7AA2F7"
              },
              "tokenColors": [
                { "scope": "keyword", "settings": { "foreground": "#BB9AF7" } },
                { "scope": ["string", "string.quoted"], "settings": { "foreground": "#9ECE6A" } }
              ]
            }
            """.trimIndent()
        )
        File(extDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "crest.tokyo-night",
              "name": "Tokyo Night",
              "version": "1.0.0",
              "contributes": {
                "themes": [
                  {
                    "id": "tokyo-night",
                    "label": "Tokyo Night",
                    "uiTheme": "dark",
                    "path": "themes/tokyo.json"
                  }
                ]
              }
            }
            """.trimIndent()
        )

        val themeRegistry = com.crestide.core.extensions.contributions.ThemeRegistry()
        val applier = com.crestide.core.extensions.contributions.ThemeContributionApplier(themeRegistry)
        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root), listOf(applier))
        registry.refresh()

        val resolved = themeRegistry.resolve("tokyo-night")
        assertEquals("Tokyo Night", resolved.label)
        assertEquals("#1A1B26", resolved.mythicCssVars["--mythic-editor-bg"])
        assertEquals("#BB9AF7", resolved.mythicCssVars["--mythic-token-keyword"])
        assertEquals("#9ECE6A", resolved.mythicCssVars["--mythic-token-string"])

        registry.updateState("crest.tokyo-night", ExtensionState.DISABLED)
        assertEquals("vs-dark", themeRegistry.resolve("tokyo-night").id)
    }
}
