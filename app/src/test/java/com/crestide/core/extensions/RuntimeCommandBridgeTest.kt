package com.crestide.core.extensions

import com.crestide.core.extensions.commands.RuntimeCommandRegistry
import com.crestide.core.extensions.host.CapabilityGranter
import com.crestide.core.extensions.host.ExtensionHost
import com.crestide.core.extensions.host.ExtensionTransport
import com.crestide.core.extensions.host.RpcProxyId
import com.crestide.core.extensions.loader.ExtensionRegistry
import com.crestide.core.extensions.loader.ExtensionScanner
import com.crestide.core.extensions.model.ExtensionState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Covers the runtime command bridge: ownership rules in [RuntimeCommandRegistry] and the
 * host -> extension request plumbing used for runtime command execution.
 */
class RuntimeCommandBridgeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- RuntimeCommandRegistry ownership ---

    @Test
    fun `registers and unregisters a runtime command`() {
        val registry = RuntimeCommandRegistry()

        assertTrue(registry.register("ext.a", "demo.run").isSuccess)
        assertEquals("ext.a", registry.ownerOf("demo.run"))
        assertEquals(1, registry.size())

        assertTrue(registry.unregister("ext.a", "demo.run"))
        assertNull(registry.ownerOf("demo.run"))
        assertEquals(0, registry.size())
    }

    @Test
    fun `rejects duplicate ids from another extension without overwriting`() {
        val registry = RuntimeCommandRegistry()
        assertTrue(registry.register("ext.a", "demo.run").isSuccess)

        val conflict = registry.register("ext.b", "demo.run")

        assertTrue(conflict.isFailure)
        assertTrue(conflict.exceptionOrNull()?.message.orEmpty().contains("already registered by 'ext.a'"))
        assertEquals("ext.a", registry.ownerOf("demo.run"))
    }

    @Test
    fun `rejects ids already contributed by an extension manifest`() {
        val registry = RuntimeCommandRegistry { setOf("pyright.restart") }

        val conflict = registry.register("ext.a", "pyright.restart")

        assertTrue(conflict.isFailure)
        assertTrue(conflict.exceptionOrNull()?.message.orEmpty().contains("manifest"))
        assertNull(registry.ownerOf("pyright.restart"))
    }

    @Test
    fun `same extension may re-register and a stale dispose must not unregister the newer one`() {
        val registry = RuntimeCommandRegistry()
        assertTrue(registry.register("ext.a", "demo.run").isSuccess)
        assertTrue(registry.register("ext.a", "demo.run").isSuccess)

        // ext.b attempts to remove ext.a's command: must be a no-op.
        assertFalse(registry.unregister("ext.b", "demo.run"))
        assertEquals("ext.a", registry.ownerOf("demo.run"))

        assertTrue(registry.unregister("ext.a", "demo.run"))
        assertNull(registry.ownerOf("demo.run"))
    }

    @Test
    fun `release removes only the deactivated extension's commands`() {
        val registry = RuntimeCommandRegistry()
        registry.register("ext.a", "a.one")
        registry.register("ext.a", "a.two")
        registry.register("ext.b", "b.one")

        val released = registry.release("ext.a").toSet()

        assertEquals(setOf("a.one", "a.two"), released)
        assertNull(registry.ownerOf("a.one"))
        assertEquals("ext.b", registry.ownerOf("b.one"))
        assertEquals(1, registry.size())
    }

    @Test
    fun `empty ids are rejected`() {
        val registry = RuntimeCommandRegistry()
        assertTrue(registry.register("ext.a", "").isFailure)
        assertTrue(registry.register("", "demo.run").isFailure)
    }

    // --- ExtensionHost request plumbing ---

    @Test
    fun `host resolves request with the worker result and preserves args`() {
        val (host, transport, _) = hostWith("crest.rt", main = "main.js")
        assertTrue(host.activate("crest.rt"))

        var result: Any? = null
        var error: String? = null
        val requestId = host.sendRequestToExtension(
            extensionId = "crest.rt",
            proxyId = RpcProxyId.EXT_HOST_COMMANDS,
            method = "execute",
            params = JSONObject().put("commandId", "demo.echo").put("args", JSONObject().put("value", 42)),
            onSuccess = { result = it },
            onError = { error = it }
        )
        assertNotNull(requestId)

        val dispatched = transport.sent.last()
        assertEquals("ExtHostCommands", dispatched.getString("proxy"))
        assertEquals(42, dispatched.getJSONObject("params").getJSONObject("args").getInt("value"))

        transport.reply(requestId!!, JSONObject().put("echoed", 42))
        awaitUntil { result != null }

        assertEquals(42, (result as JSONObject).getInt("echoed"))
        assertNull(error)
    }

    @Test
    fun `host propagates worker error exactly once`() {
        val (host, transport, _) = hostWith("crest.rt", main = "main.js")
        assertTrue(host.activate("crest.rt"))

        var successes = 0
        var errors = 0
        var message: String? = null
        val requestId = host.sendRequestToExtension(
            extensionId = "crest.rt",
            proxyId = RpcProxyId.EXT_HOST_COMMANDS,
            method = "execute",
            params = JSONObject().put("commandId", "demo.boom"),
            onSuccess = { successes++ },
            onError = { errors++; message = it }
        )!!

        transport.replyError(requestId, "kaboom")
        awaitUntil { errors == 1 }
        // A late duplicate response must not settle the same request twice.
        transport.replyError(requestId, "kaboom again")
        Thread.sleep(100)

        assertEquals(0, successes)
        assertEquals(1, errors)
        assertEquals("kaboom", message)
    }

    @Test
    fun `deactivation fails in-flight requests and blocks new ones`() {
        val (host, transport, _) = hostWith("crest.rt", main = "main.js")
        assertTrue(host.activate("crest.rt"))

        var deactivatedError: String? = null
        val requestId = host.sendRequestToExtension(
            extensionId = "crest.rt",
            proxyId = RpcProxyId.EXT_HOST_COMMANDS,
            method = "execute",
            params = JSONObject().put("commandId", "demo.slow"),
            onSuccess = {},
            onError = { deactivatedError = it }
        )!!

        host.deactivate("crest.rt")
        awaitUntil { deactivatedError != null }
        assertTrue(deactivatedError.orEmpty().contains("deactivated"))

        var lateError: String? = null
        val lateId = host.sendRequestToExtension(
            extensionId = "crest.rt",
            proxyId = RpcProxyId.EXT_HOST_COMMANDS,
            method = "execute",
            params = JSONObject().put("commandId", "demo.slow"),
            onSuccess = {},
            onError = { lateError = it }
        )
        assertNull(lateId)
        assertTrue(lateError.orEmpty().contains("not active"))

        // The worker reply for the deactivated request must be dropped, not crash the host.
        transport.reply(requestId, JSONObject())
        Thread.sleep(50)
    }

    @Test
    fun `worker crash fails in-flight requests`() {
        val (host, transport, registry) = hostWith("crest.rt", main = "main.js")
        assertTrue(host.activate("crest.rt"))

        var crashError: String? = null
        host.sendRequestToExtension(
            extensionId = "crest.rt",
            proxyId = RpcProxyId.EXT_HOST_COMMANDS,
            method = "execute",
            params = JSONObject().put("commandId", "demo.crashy"),
            onSuccess = {},
            onError = { crashError = it }
        )

        transport.reportWorkerError("crest.rt", "ReferenceError: boom")
        awaitUntil { crashError != null }
        // reportWorkerError runs on the RPC dispatcher; the state transition follows the
        // pending-request failure, so wait for it instead of reading it immediately.
        awaitUntil { registry.getById("crest.rt")?.state == ExtensionState.ERROR }

        assertTrue(crashError.orEmpty().contains("crashed"))
        assertEquals("ReferenceError: boom", registry.getById("crest.rt")?.errorMessage)
    }

    @Test
    fun `requests time out instead of leaking pending entries`() {
        val (host, _, _) = hostWith("crest.rt", main = "main.js")
        host.requestTimeoutMs = 50
        assertTrue(host.activate("crest.rt"))

        var timeoutError: String? = null
        host.sendRequestToExtension(
            extensionId = "crest.rt",
            proxyId = RpcProxyId.EXT_HOST_COMMANDS,
            method = "execute",
            params = JSONObject().put("commandId", "demo.hang"),
            onSuccess = {},
            onError = { timeoutError = it }
        )

        awaitUntil(2_000) { timeoutError != null }
        assertTrue(timeoutError.orEmpty().contains("timed out"))
    }

    // --- helpers ---

    private class FakeTransport : ExtensionTransport {
        val sent = mutableListOf<JSONObject>()
        private var incoming: ((String) -> Unit)? = null

        override fun sendToExtension(messageJson: String) {
            sent.add(JSONObject(messageJson))
        }

        override fun setIncomingHandler(handler: (String) -> Unit) {
            incoming = handler
        }

        override fun dispose() {}

        fun reply(requestId: String, result: Any?) {
            incoming?.invoke(
                JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", requestId)
                    put("result", result ?: JSONObject.NULL)
                }.toString()
            )
        }

        fun replyError(requestId: String, message: String) {
            incoming?.invoke(
                JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", requestId)
                    put("error", JSONObject().put("message", message))
                }.toString()
            )
        }

        fun reportWorkerError(extensionId: String, message: String) {
            incoming?.invoke(
                JSONObject().apply {
                    put("__workerError", true)
                    put("extensionId", extensionId)
                    put("message", message)
                }.toString()
            )
        }
    }

    private fun hostWith(
        id: String,
        main: String
    ): Triple<ExtensionHost, FakeTransport, ExtensionRegistry> {
        val extDir = tempFolder.newFolder(id)
        File(extDir, "extension.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "$id",
              "name": "Runtime Test",
              "version": "0.1.0",
              "main": "$main",
              "capabilities": ["commands"]
            }
            """.trimIndent()
        )
        File(extDir, main).writeText("module.exports.activate = () => {};")

        val registry = ExtensionRegistry(ExtensionScanner(tempFolder.root))
        registry.refresh()
        val transport = FakeTransport()
        val host = ExtensionHost(
            registry = registry,
            capabilityGranter = CapabilityGranter(),
            transport = transport,
            onDeactivated = {}
        )
        return Triple(host, transport, registry)
    }

    private fun awaitUntil(timeoutMs: Long = 2_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("Condition not met within ${timeoutMs}ms")
    }
}
