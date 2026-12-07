package com.crestide.core.extensions

import com.crestide.core.diagnostics.MarkerData
import com.crestide.core.diagnostics.MarkerService
import com.crestide.core.diagnostics.MarkerSeverity
import com.crestide.core.extensions.host.CapabilityGranter
import com.crestide.core.extensions.host.DiagnosticsRpcHandler
import com.crestide.core.extensions.host.EditorLanguageFeatureTarget
import com.crestide.core.extensions.host.ExtensionHost
import com.crestide.core.extensions.host.ExtensionTransport
import com.crestide.core.extensions.host.LanguageFeaturesRpcHandler
import com.crestide.core.extensions.host.ProcessRpcHandler
import com.crestide.core.extensions.host.RpcProxyId
import com.crestide.core.extensions.host.RpcRequest
import com.crestide.core.extensions.host.RpcResponse
import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.loader.ExtensionScanner
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LspFoundationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val processHandlers = mutableListOf<ProcessRpcHandler>()

    @After
    fun tearDown() {
        processHandlers.forEach { it.disposeAll() }
        processHandlers.clear()
    }

    private class FakeTransport : ExtensionTransport {
        val outgoingToExtension = CopyOnWriteArrayList<JSONObject>()
        var onIncoming: ((String) -> Unit)? = null
        var onMessageToExtension: ((JSONObject) -> Unit)? = null

        override fun sendToExtension(messageJson: String) {
            val obj = JSONObject(messageJson)
            outgoingToExtension.add(obj)
            onMessageToExtension?.invoke(obj)
        }

        override fun setIncomingHandler(handler: (messageJson: String) -> Unit) {
            onIncoming = handler
        }

        override fun dispose() {
            outgoingToExtension.clear()
        }
    }

    private fun createExtension(id: String, capabilities: List<String>): File {
        val extDir = tempFolder.newFolder(id)
        File(extDir, "extension.json").writeText(
            JSONObject().apply {
                put("schemaVersion", 1)
                put("id", id)
                put("name", id)
                put("version", "1.0.0")
                put("main", "index.js")
                put("activationEvents", JSONArray(listOf("*")))
                put("capabilities", JSONArray(capabilities))
            }.toString()
        )
        File(extDir, "index.js").writeText("exports.activate = function() {};")
        return extDir
    }

    private fun createMockLspScript(): File {
        val script = tempFolder.newFile("mock_lsp.py")
        script.writeText(
            """
            import sys, json

            def send(obj):
                body = json.dumps(obj).encode('utf-8')
                header = f"Content-Length: {len(body)}\r\n\r\n".encode('ascii')
                sys.stdout.buffer.write(header + body)
                sys.stdout.buffer.flush()

            sys.stderr.write("mock-lsp-started\n")
            sys.stderr.flush()

            buf = b""
            while True:
                chunk = sys.stdin.buffer.read1(4096) if hasattr(sys.stdin.buffer, "read1") else sys.stdin.buffer.read(1)
                if not chunk:
                    break
                buf += chunk
                while b"\r\n\r\n" in buf:
                    header_end = buf.index(b"\r\n\r\n")
                    header = buf[:header_end].decode("ascii", errors="ignore")
                    length = 0
                    for line in header.split("\r\n"):
                        if line.lower().startswith("content-length:"):
                            length = int(line.split(":", 1)[1].strip())
                    body_start = header_end + 4
                    if len(buf) < body_start + length:
                        break
                    body = buf[body_start:body_start + length].decode("utf-8")
                    buf = buf[body_start + length:]
                    msg = json.loads(body)
                    method = msg.get("method")
                    if method == "initialize":
                        send({"jsonrpc": "2.0", "id": msg["id"], "result": {"capabilities": {"completionProvider": {"triggerCharacters": ["."]}}}})
                    elif method == "textDocument/completion":
                        send({"jsonrpc": "2.0", "id": msg["id"], "result": {"isIncomplete": False, "items": [{"label": "mockSymbol", "kind": 3}]}})
                    elif method == "shutdown":
                        send({"jsonrpc": "2.0", "id": msg["id"], "result": None})
                    elif method == "exit":
                        sys.exit(0)
            """.trimIndent()
        )
        return script
    }

    private fun frameLsp(obj: JSONObject): String {
        val json = obj.toString()
        val byteLen = json.toByteArray(Charsets.UTF_8).size
        return "Content-Length: $byteLen\r\n\r\n$json"
    }

    @Test
    fun `process RPC spawns mock LSP, exchanges Content-Length frames, and cleans up on deactivate`() {
        createExtension("crest.mock-lsp", listOf("terminal:exec", "editor:read"))
        val mockScript = createMockLspScript()

        val transport = FakeTransport()
        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root), emptyList())
        registry.refresh()
        val host = ExtensionHost(registry, CapabilityGranter(), transport)

        val processRpc = ProcessRpcHandler { cmd, _, _ -> ProcessBuilder(cmd) }
        processHandlers.add(processRpc)
        processRpc.register(host)

        val stdoutAcc = StringBuilder()
        val stderrLatch = CountDownLatch(1)
        val completionFrameLatch = CountDownLatch(1)
        val exitLatch = CountDownLatch(1)
        val exitCodeRef = AtomicReference<Int>()

        transport.onMessageToExtension = { msg ->
            if (msg.optString("proxy") == RpcProxyId.EXT_HOST_PROCESS.value) {
                when (msg.optString("method")) {
                    "onStdout" -> {
                        synchronized(stdoutAcc) {
                            stdoutAcc.append(msg.getJSONObject("params").getString("data"))
                            if (stdoutAcc.toString().contains("mockSymbol")) {
                                completionFrameLatch.countDown()
                            }
                        }
                    }
                    "onStderr" -> {
                        if (msg.getJSONObject("params").getString("data").contains("mock-lsp-started")) {
                            stderrLatch.countDown()
                        }
                    }
                    "onExit" -> {
                        exitCodeRef.set(msg.getJSONObject("params").getInt("exitCode"))
                        exitLatch.countDown()
                    }
                }
            }
        }

        assertTrue(host.activate("crest.mock-lsp"))
        val token = transport.outgoingToExtension
            .first { it.optString("method") == "activate" }
            .getJSONObject("params")
            .getString("token")

        val spawnResp = host.handleIncomingRpc(
            RpcRequest(
                id = "req_spawn",
                extensionId = "crest.mock-lsp",
                proxyId = RpcProxyId.MAIN_THREAD_PROCESS.value,
                method = "spawn",
                params = JSONObject().apply {
                    put("command", "python3")
                    put("args", JSONArray(listOf(mockScript.absolutePath)))
                },
                authToken = token
            ).toJson()
        )
        assertEquals(null, spawnResp.error)
        val processId = (spawnResp.result as JSONObject).getString("processId")
        assertTrue(stderrLatch.await(5, TimeUnit.SECONDS))

        val initFrame = frameLsp(JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "initialize")
            put("params", JSONObject())
        })
        val compFrame = frameLsp(JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 2)
            put("method", "textDocument/completion")
            put("params", JSONObject())
        })

        val writeResp = host.handleIncomingRpc(
            RpcRequest(
                id = "req_write",
                extensionId = "crest.mock-lsp",
                proxyId = RpcProxyId.MAIN_THREAD_PROCESS.value,
                method = "writeStdin",
                params = JSONObject().apply {
                    put("processId", processId)
                    put("data", initFrame + compFrame)
                },
                authToken = token
            ).toJson()
        )
        assertEquals(null, writeResp.error)
        assertTrue(completionFrameLatch.await(5, TimeUnit.SECONDS))

        // Send exit notification and verify onExit event
        host.handleIncomingRpc(
            RpcRequest(
                id = "req_exit",
                extensionId = "crest.mock-lsp",
                proxyId = RpcProxyId.MAIN_THREAD_PROCESS.value,
                method = "writeStdin",
                params = JSONObject().apply {
                    put("processId", processId)
                    put("data", frameLsp(JSONObject().put("jsonrpc", "2.0").put("method", "exit")))
                },
                authToken = token
            ).toJson()
        )
        assertTrue(exitLatch.await(5, TimeUnit.SECONDS))
        assertEquals(0, exitCodeRef.get())

        // Verify capability enforcement
        createExtension("crest.no-exec", listOf("editor:read"))
        registry.refresh()
        assertTrue(host.activate("crest.no-exec"))
        val noExecToken = transport.outgoingToExtension
            .last { it.optString("method") == "activate" }
            .getJSONObject("params")
            .getString("token")
        val deniedResp = host.handleIncomingRpc(
            RpcRequest(
                id = "req_denied",
                extensionId = "crest.no-exec",
                proxyId = RpcProxyId.MAIN_THREAD_PROCESS.value,
                method = "spawn",
                params = JSONObject().put("command", "python3"),
                authToken = noExecToken
            ).toJson()
        )
        assertNotNull(deniedResp.error)
    }

    @Test
    fun `language features RPC registers provider, resolves completion, and handles cancellation`() {
        createExtension("crest.lang-ext", listOf("editor:read"))
        val transport = FakeTransport()
        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root), emptyList())
        registry.refresh()
        val host = ExtensionHost(registry, CapabilityGranter(), transport)

        val registeredHandles = mutableListOf<Int>()
        val unregisteredHandles = mutableListOf<Int>()
        val langHandler = LanguageFeaturesRpcHandler(
            host = host,
            editorTarget = object : EditorLanguageFeatureTarget {
                override fun registerCompletionProvider(
                    handle: Int,
                    languageIds: List<String>,
                    triggerCharacters: List<String>,
                    supportsResolve: Boolean
                ) {
                    registeredHandles.add(handle)
                }

                override fun unregisterCompletionProvider(handle: Int) {
                    unregisteredHandles.add(handle)
                }
            }
        ).also { it.register() }

        assertTrue(host.activate("crest.lang-ext"))
        val token = transport.outgoingToExtension
            .first { it.optString("method") == "activate" }
            .getJSONObject("params")
            .getString("token")

        val regResp = host.handleIncomingRpc(
            RpcRequest(
                id = "reg_1",
                extensionId = "crest.lang-ext",
                proxyId = RpcProxyId.MAIN_THREAD_LANGUAGE_FEATURES.value,
                method = "registerCompletionsProvider",
                params = JSONObject().apply {
                    put("handle", 7)
                    put("languageIds", JSONArray(listOf("python")))
                    put("triggerCharacters", JSONArray(listOf(".")))
                },
                authToken = token
            ).toJson()
        )
        assertEquals(null, regResp.error)
        assertEquals(listOf(7), registeredHandles)

        val completionResult = AtomicReference<Any?>()
        val completionLatch = CountDownLatch(1)
        transport.onMessageToExtension = { msg ->
            if (msg.optString("proxy") == RpcProxyId.EXT_HOST_LANGUAGE_FEATURES.value &&
                msg.optString("method") == "provideCompletionItems"
            ) {
                val resp = RpcResponse(
                    id = msg.getString("id"),
                    result = JSONObject().put(
                        "suggestions",
                        JSONArray().put(JSONObject().put("label", "helloWorld"))
                    )
                )
                transport.onIncoming?.invoke(resp.toJson())
            }
        }

        langHandler.provideCompletionItems(
            editorRequestId = "ed_1",
            handle = 7,
            uri = "/workspace/test.py",
            lineNumber = 1,
            column = 5,
            context = null,
            onResult = { res ->
                completionResult.set(res)
                completionLatch.countDown()
            },
            onError = { completionLatch.countDown() }
        )

        assertTrue(completionLatch.await(3, TimeUnit.SECONDS))
        val resObj = completionResult.get() as JSONObject
        assertEquals("helloWorld", resObj.getJSONArray("suggestions").getJSONObject(0).getString("label"))

        // Verify cancellation sends cancelRequest to ExtHostLanguageFeatures
        val cancelLatch = CountDownLatch(1)
        transport.onMessageToExtension = { msg ->
            if (msg.optString("proxy") == RpcProxyId.EXT_HOST_LANGUAGE_FEATURES.value &&
                msg.optString("method") == "cancelRequest"
            ) {
                cancelLatch.countDown()
            }
        }
        val cancelledError = AtomicReference<String>()
        langHandler.provideCompletionItems(
            editorRequestId = "ed_cancel",
            handle = 7,
            uri = "/workspace/test.py",
            lineNumber = 1,
            column = 5,
            context = null,
            onResult = {},
            onError = { err -> cancelledError.set(err) }
        )
        langHandler.cancelRequest("ed_cancel")
        assertTrue(cancelLatch.await(3, TimeUnit.SECONDS))
        assertEquals("Cancelled", cancelledError.get())

        // Verify cleanup on extension deactivation
        langHandler.disposeForExtension("crest.lang-ext")
        assertEquals(listOf(7), unregisteredHandles)
        assertFalse(registeredHandles.isEmpty())
    }

    @Test
    fun `diagnostics RPC scopes owners per extension, aggregates markers, and cleans up on deactivate`() {
        createExtension("crest.diag-a", listOf("editor:decorations"))
        createExtension("crest.diag-b", listOf("editor:decorations"))
        val transport = FakeTransport()
        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root), emptyList())
        registry.refresh()
        val host = ExtensionHost(registry, CapabilityGranter(), transport)

        val markerService = MarkerService()
        val diagHandler = DiagnosticsRpcHandler(markerService).also { it.register(host) }

        val notifiedUris = mutableListOf<Set<String>>()
        markerService.addListener { uris -> notifiedUris.add(uris) }

        assertTrue(host.activate("crest.diag-a"))
        assertTrue(host.activate("crest.diag-b"))
        val tokenA = transport.outgoingToExtension
            .first { it.optString("extensionId") == "crest.diag-a" && it.optString("method") == "activate" }
            .getJSONObject("params").getString("token")
        val tokenB = transport.outgoingToExtension
            .first { it.optString("extensionId") == "crest.diag-b" && it.optString("method") == "activate" }
            .getJSONObject("params").getString("token")

        val respA = host.handleIncomingRpc(
            RpcRequest(
                id = "diag_1",
                extensionId = "crest.diag-a",
                proxyId = RpcProxyId.MAIN_THREAD_DIAGNOSTICS.value,
                method = "changeMany",
                params = JSONObject().apply {
                    put("owner", "linter")
                    put("entries", JSONArray().put(JSONObject().apply {
                        put("uri", "file:///data/user/0/com.crestide/app.py")
                        put("markers", JSONArray().put(JSONObject().apply {
                            put("severity", MarkerSeverity.ERROR.value)
                            put("message", "Syntax error")
                            put("startLineNumber", 2)
                            put("startColumn", 1)
                            put("endLineNumber", 2)
                            put("endColumn", 8)
                        }))
                    }))
                },
                authToken = tokenA
            ).toJson()
        )
        assertEquals(null, respA.error)

        val respB = host.handleIncomingRpc(
            RpcRequest(
                id = "diag_2",
                extensionId = "crest.diag-b",
                proxyId = RpcProxyId.MAIN_THREAD_DIAGNOSTICS.value,
                method = "changeMany",
                params = JSONObject().apply {
                    put("owner", "linter")
                    put("entries", JSONArray().put(JSONObject().apply {
                        put("uri", "/data/data/com.crestide/app.py")
                        put("markers", JSONArray().put(JSONObject().apply {
                            put("severity", MarkerSeverity.WARNING.value)
                            put("message", "Unused variable")
                            put("startLineNumber", 4)
                            put("startColumn", 5)
                            put("endLineNumber", 4)
                            put("endColumn", 9)
                        }))
                    }))
                },
                authToken = tokenB
            ).toJson()
        )
        assertEquals(null, respB.error)

        // Normalized URI aggregates markers from both extensions independently
        val combined = markerService.read(uri = "/data/data/com.crestide/app.py")
        assertEquals(2, combined.size)
        assertTrue(notifiedUris.any { "/data/data/com.crestide/app.py" in it })

        // Deactivating diag-a clears only diag-a's markers; diag-b remains
        diagHandler.disposeForExtension("crest.diag-a")
        val remaining = markerService.read(uri = "/data/data/com.crestide/app.py")
        assertEquals(1, remaining.size)
        assertEquals("Unused variable", remaining[0].message)
    }
}
