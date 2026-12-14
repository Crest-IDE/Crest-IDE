package com.crestide.runtime

import java.io.File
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
        } else try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectInput(File("/dev/null")).redirectOutput(out).redirectError(err).start()
            if (process.waitFor(60, TimeUnit.SECONDS)) process.exitValue() else {
                process.destroyForcibly()
                err.appendText("csu timed out\n")
                124
            }
        } catch (e: java.io.IOException) {
            err.writeText("Cannot start Android su: "+ e.message + "\n")
            127
        }
        Files.write(File(dir, "status").toPath(), code.toString().toByteArray(),
            java.nio.file.StandardOpenOption.CREATE_NEW)
    }
}
