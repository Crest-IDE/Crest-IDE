package com.crestide.runtime

import com.termux.terminal.PtyProcess
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.TimeUnit

internal class CrestSuRequest private constructor(private val dir: File, val command: String) {
    companion object {
        fun parse(files: File, request: String): CrestSuRequest? {
            val parts = request.split(';', limit = 3)
            if (parts.size != 3 || parts[0] != "csu" ||
                !Regex("csu[.][A-Za-z0-9]{16}").matches(parts[1]) ||
                parts[2].length !in 1..1024 || parts[2].any { it !in ' '..'~' }) return null
            return CrestSuRequest(File(File(files, "tmp"), parts[1]), parts[2])
        }
    }

    // Called on an IO thread after the native confirmation. Never retry a failed command.
    fun respond(approved: Boolean) {
        if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        val out = Files.createFile(File(dir, "out").toPath()).toFile()
        val err = Files.createFile(File(dir, "err").toPath()).toFile()
        val code = if (!approved) {
            err.writeText("csu cancelled\n")
            126
        } else runPty(out, err)
        Files.write(File(dir, "status").toPath(), code.toString().toByteArray(),
            java.nio.file.StandardOpenOption.CREATE_NEW)
    }

    private fun runPty(out: File, err: File): Int {
        val process = try {
            PtyProcess.start("su", "/", arrayOf("su", "-c", command), environment())
        } catch (e: Exception) {
            err.writeText("Cannot start Android su: " + e.message + "\n")
            return 127
        }

        var output: OutputStream? = null
        var reader: Thread? = null
        return try {
            val stream = out.outputStream()
            output = stream
            // A PTY merges stdout and stderr. The guest csu script only
            // concatenates both files, so the merged stream goes to `out`;
            // `err` stays reserved for csu-level diagnostics below.
            val pump = Thread({
                try {
                    process.inputStream.use { it.copyTo(stream) }
                } catch (_: IOException) {
                } finally {
                    try { stream.close() } catch (_: IOException) {}
                }
            }, "CrestSuPtyReader[pid=${process.pid}]")
            pump.isDaemon = true
            pump.start()
            reader = pump

            val exit = process.waitFor(60, TimeUnit.SECONDS)
            if (exit == null) {
                process.destroy()
                process.close()
                pump.join(2000)
                err.appendText("csu timed out\n")
                124
            } else {
                pump.join(5000)
                process.close()
                pump.join(1000)
                if (exit < 0) 128 - exit else exit
            }
        } catch (e: InterruptedException) {
            process.destroy()
            process.close()
            try { reader?.join(1000) } catch (_: InterruptedException) {}
            Thread.currentThread().interrupt()
            err.appendText("csu cancelled\n")
            130
        } catch (e: Exception) {
            process.destroy()
            process.close()
            err.writeText("Cannot start Android su: " + e.message + "\n")
            127
        } finally {
            process.close()
            try { output?.close() } catch (_: IOException) {}
        }
    }

    private fun environment(): Array<String> {
        val env = System.getenv().toMutableMap()
        fun default(name: String, value: String) {
            if (env[name].isNullOrBlank()) env[name] = value
        }
        default("PATH", "/system/bin:/system/xbin")
        default("SHELL", "/system/bin/sh")
        default("TERM", "xterm-256color")
        default("HOME", "/")
        default("ANDROID_ROOT", "/system")
        default("ANDROID_DATA", "/data")
        return env.map { (name, value) -> "$name=$value" }.toTypedArray()
    }
}
