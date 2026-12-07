package com.crestide.core.extensions.host

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.logger.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Abstraction for creating OS/PRoot [ProcessBuilder] instances, keeping extension
 * process management decoupled from the terminal UI and testable on JVM.
 */
fun interface ExtensionProcessLauncher {
    fun createProcessBuilder(
        command: List<String>,
        cwd: String?,
        env: Map<String, String>
    ): ProcessBuilder
}

/**
 * Manages extension-spawned background processes (e.g. stdio language servers)
 * and bridges `spawn`, `writeStdin`, `kill`, `onStdout`, `onStderr`, and `onExit`
 * over `MainThreadProcess` <-> `ExtHostProcess` RPC.
 */
class ProcessRpcHandler(
    private val launcher: ExtensionProcessLauncher
) {
    private data class ManagedProcess(
        val id: String,
        val extensionId: String,
        val process: Process,
        val stdinLock: Any = Any(),
        val disposed: AtomicBoolean = AtomicBoolean(false)
    ) {
        val outputStream: OutputStream get() = process.outputStream
    }

    private val processes = ConcurrentHashMap<String, ManagedProcess>()

    fun register(host: ExtensionHost) {
        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_PROCESS,
            method = "spawn",
            requiredCapability = ExtensionCapability.TERMINAL_EXEC
        ) { extId, params, resolve, reject ->
            val command = params.optString("command", "").trim()
            if (command.isEmpty()) {
                reject("Missing 'command'")
                return@registerAsyncHandler
            }
            val args = parseArgs(params.optJSONArray("args"))
            val cwd = params.optString("cwd", "").takeIf { it.isNotEmpty() }
            val env = parseEnv(params.optJSONObject("env"))
            val fullCommand = listOf(command) + args

            runCatching {
                val pb = launcher.createProcessBuilder(fullCommand, cwd, env)
                if (cwd != null && pb.directory() == null) {
                    val dir = File(cwd)
                    if (dir.isDirectory) pb.directory(dir)
                }
                if (env.isNotEmpty()) {
                    pb.environment().putAll(env)
                }
                val proc = pb.start()
                val processId = UUID.randomUUID().toString()
                val managed = ManagedProcess(processId, extId, proc)
                processes[processId] = managed

                val stdoutThread = startStreamPump(
                    stream = proc.inputStream,
                    managed = managed,
                    host = host,
                    method = "onStdout"
                )
                val stderrThread = startStreamPump(
                    stream = proc.errorStream,
                    managed = managed,
                    host = host,
                    method = "onStderr"
                )
                startExitWatcher(managed, host, stdoutThread, stderrThread)
                AppLogger.i(TAG, "Spawned process '$command' (id=$processId, ext=$extId)")
                JSONObject().put("processId", processId)
            }.onSuccess { result ->
                resolve(result)
            }.onFailure { err ->
                AppLogger.w(TAG, "Failed to spawn '$command' for '$extId': ${err.message}")
                reject(err.message ?: "Failed to spawn process")
            }
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_PROCESS,
            method = "writeStdin",
            requiredCapability = ExtensionCapability.TERMINAL_EXEC
        ) { extId, params, resolve, reject ->
            val processId = params.optString("processId", "")
            val data = params.optString("data", "")
            val managed = processes[processId]
            if (managed == null || managed.extensionId != extId) {
                reject("Unknown process '$processId'")
                return@registerAsyncHandler
            }
            if (managed.disposed.get() || !managed.process.isAlive) {
                reject("Process '$processId' is not running")
                return@registerAsyncHandler
            }
            runCatching {
                val bytes = data.toByteArray(Charsets.UTF_8)
                synchronized(managed.stdinLock) {
                    managed.outputStream.write(bytes)
                    managed.outputStream.flush()
                }
                AppLogger.d(TAG, "writeStdin id=${processId.take(8)} bytes=${bytes.size}")
                true
            }.onSuccess { resolve(it) }
                .onFailure { err -> reject(err.message ?: "Failed to write stdin") }
        }

        host.registerAsyncHandler(
            proxyId = RpcProxyId.MAIN_THREAD_PROCESS,
            method = "kill",
            requiredCapability = ExtensionCapability.TERMINAL_EXEC
        ) { extId, params, resolve, reject ->
            val processId = params.optString("processId", "")
            val managed = processes[processId]
            if (managed == null) {
                resolve(false)
                return@registerAsyncHandler
            }
            if (managed.extensionId != extId) {
                reject("Unknown process '$processId'")
                return@registerAsyncHandler
            }
            destroyManagedProcess(managed)
            resolve(true)
        }
    }

    fun disposeForExtension(extensionId: String) {
        val owned = processes.values.filter { it.extensionId == extensionId }
        if (owned.isEmpty()) return
        AppLogger.i(TAG, "Cleaning up ${owned.size} process(es) for deactivated extension '$extensionId'")
        owned.forEach { destroyManagedProcess(it) }
    }

    fun disposeAll() {
        val all = processes.values.toList()
        if (all.isEmpty()) return
        AppLogger.i(TAG, "Disposing all ${all.size} extension process(es)")
        all.forEach { destroyManagedProcess(it) }
    }

    private fun destroyManagedProcess(managed: ManagedProcess) {
        managed.disposed.set(true)
        processes.remove(managed.id)
        runCatching { managed.process.outputStream.close() }
        runCatching { managed.process.destroy() }
        if (runCatching { managed.process.isAlive }.getOrDefault(false)) {
            runCatching { managed.process.destroyForcibly() }
        }
    }

    private fun startStreamPump(
        stream: InputStream,
        managed: ManagedProcess,
        host: ExtensionHost,
        method: String
    ): Thread = thread(isDaemon = true, name = "crest-lsp-${managed.id.take(8)}-$method") {
        val reader = InputStreamReader(stream, Charsets.UTF_8)
        val buffer = CharArray(4096)
        try {
            while (!managed.disposed.get()) {
                val read = reader.read(buffer)
                if (read == -1) break
                if (read > 0) {
                    val chunk = String(buffer, 0, read)
                    host.sendEventToExtension(
                        extensionId = managed.extensionId,
                        proxyId = RpcProxyId.EXT_HOST_PROCESS,
                        method = method,
                        params = JSONObject().apply {
                            put("processId", managed.id)
                            put("data", chunk)
                        }
                    )
                }
            }
        } catch (err: Exception) {
            if (!managed.disposed.get()) {
                AppLogger.d(TAG, "Stream pump $method ended for ${managed.id}: ${err.message}")
            }
        } finally {
            runCatching { reader.close() }
        }
    }

    private fun startExitWatcher(
        managed: ManagedProcess,
        host: ExtensionHost,
        stdoutThread: Thread,
        stderrThread: Thread
    ) {
        thread(isDaemon = true, name = "crest-lsp-${managed.id.take(8)}-wait") {
            val exitCode = runCatching { managed.process.waitFor() }.getOrDefault(-1)
            runCatching { stdoutThread.join(500L) }
            runCatching { stderrThread.join(500L) }
            processes.remove(managed.id)
            if (!managed.disposed.get()) {
                AppLogger.i(TAG, "Process ${managed.id} exited with code=$exitCode")
                host.sendEventToExtension(
                    extensionId = managed.extensionId,
                    proxyId = RpcProxyId.EXT_HOST_PROCESS,
                    method = "onExit",
                    params = JSONObject().apply {
                        put("processId", managed.id)
                        put("exitCode", exitCode)
                    }
                )
            }
        }
    }

    private fun parseArgs(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                add(array.optString(i, ""))
            }
        }
    }

    private fun parseEnv(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = linkedMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = obj.optString(key, "")
        }
        return map
    }

    private companion object {
        const val TAG = "ExtProcessRpc"
    }
}
