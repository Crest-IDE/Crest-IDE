package com.crestide.workspace

import android.content.Context
import com.crestide.core.model.FileTypeRegistry
import com.crestide.ui.components.FileTreeItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Result of lazily listing the immediate children of one directory. */
sealed interface DirectoryListing {
    data class Success(val items: List<FileTreeItem>) : DirectoryListing
    data class Failed(val error: Throwable) : DirectoryListing
    data object Missing : DirectoryListing
}

object WorkspaceManager {

    fun getWorkspaceDir(context: Context): File {
        val workspace = File(context.filesDir, "workspace")
        val isNewWorkspace = !workspace.exists()
        if (isNewWorkspace) {
            workspace.mkdirs()
        }

        val prefs = context.getSharedPreferences("crest_workspace_prefs", Context.MODE_PRIVATE)
        val initialized = prefs.getBoolean("starter_files_initialized", false)
        if (!initialized) {
            if (isNewWorkspace || workspace.list().isNullOrEmpty()) {
                ensureStarterFiles(workspace)
            }
            prefs.edit().putBoolean("starter_files_initialized", true).apply()
        }
        return workspace
    }

    /**
     * Stable per-workspace id derived from the workspace's canonical path.
     * Today there is a single fixed workspace (`filesDir/workspace`), so this
     * is constant; it partitions storage correctly if multiple workspaces are
     * ever supported (mirrors VS Code's per-workspace storage directories).
     */
    fun getWorkspaceId(workspaceDir: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(workspaceDir.canonicalPath.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    /** App-private storage directory scoped to [getWorkspaceDir] (outside the user-visible tree). */
    fun getWorkspaceStorageDir(context: Context): File {
        val dir = File(context.filesDir, "workspace-storage/${getWorkspaceId(getWorkspaceDir(context))}")
        return dir.apply { mkdirs() }
    }

    /** File holding persisted Explorer/window UI state for the current workspace. */
    fun getWorkspaceStateFile(context: Context): File =
        File(getWorkspaceStorageDir(context), "ui-state.json")

    private fun ensureStarterFiles(workspace: File) {
        val starterFiles = mapOf(
            "index.html" to """<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <title>Crest Workspace</title>
  <link rel="stylesheet" href="style.css">
</head>
<body>
  <h1>Welcome to Crest-IDE</h1>
  <p>Real file system backed workspace initialized!</p>
  <script src="main.js"></script>
</body>
</html>""",
            "main.js" to """// Crest Mobile Workspace Starter Script
console.log("Hello from Crest-IDE!");

function calculateTotal(items) {
  return items.reduce((sum, item) => sum + item.price, 0);
}

const cart = [
  { name: "Crest App", price: 0 },
  { name: "Monaco Engine", price: 0 }
];

console.log("Total:", calculateTotal(cart));""",
            "style.css" to """/* Crest-IDE Starter Styles */
body {
  background-color: #1e1e1e;
  color: #cccccc;
  font-family: system-ui, -apple-system, sans-serif;
  padding: 24px;
}

h1 {
  color: #4ec9b0;
}""",
            "notes.txt" to """Crest-IDE Workspace Notes:
- High performance Android IDE
- Real internal storage backed file workspace
- Powered by Jetpack Compose & Monaco Editor
- Instant file & language switching"""
        )

        for ((filename, content) in starterFiles) {
            val file = File(workspace, filename)
            if (!file.exists()) {
                file.writeText(content)
            }
        }
    }

    /**
     * Fast-path: Lists only the root-level (depth 0) files and directories.
     * Completes in < 2ms, allowing the file drawer to populate instantly on app startup.
     */
    fun listRootFiles(
        dir: File,
        excludePatterns: Map<String, Boolean> = emptyMap(),
        showHiddenFiles: Boolean = false
    ): List<FileTreeItem> {
        val result = mutableListOf<FileTreeItem>()
        val files = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: return result

        for (file in files) {
            if (!showHiddenFiles && file.name.startsWith(".")) {
                continue
            }
            if (excludePatterns.isNotEmpty() && com.crestide.core.filesystem.GlobMatcher.isFileExcluded(file, dir, excludePatterns)) {
                continue
            }

            result.add(
                FileTreeItem(
                    id = file.absolutePath,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    level = 0,
                    path = file.absolutePath
                )
            )
        }
        return result
    }

    /**
     * Lazily lists the immediate children of one directory for the Explorer tree.
     *
     * Sorting ([FileTreeItem] directories first, then case-insensitive name), hidden-file
     * filtering, `files.exclude` matching and heavy-directory skipping match the existing
     * [listRootFiles] / [listFilesRecursively] behavior.
     *
     * Heavy directories (`.git`, `node_modules`, `.gradle`, `build`, `.svn`, `.hg`) are
     * never enumerated unless the caller explicitly passes that directory itself as
     * [rootDir]. Omitting [rootDir] (the `null` default) treats [directory] as its own
     * root for exclude matching, but it is *not* an explicit-root claim: a heavy
     * directory listed without [rootDir] safely returns an empty success instead of
     * being enumerated. This keeps heavy-directory protection safe for callers that
     * do not thread the workspace root through, while a workspace whose root really
     * is named e.g. `build` still lists normally when passed explicitly.
     */
    fun listDirectoryChildren(
        directory: File,
        level: Int = 0,
        rootDir: File? = null,
        excludePatterns: Map<String, Boolean> = emptyMap(),
        showHiddenFiles: Boolean = false
    ): DirectoryListing {
        try {
            if (!directory.exists() || !directory.isDirectory) {
                return DirectoryListing.Missing
            }
        } catch (e: SecurityException) {
            return DirectoryListing.Failed(e)
        }

        val effectiveRootDir = rootDir ?: directory
        val isExplicitRootDirectory = rootDir != null && try {
            directory.canonicalPath == rootDir.canonicalPath
        } catch (_: Exception) {
            directory.absolutePath == rootDir.absolutePath
        }
        if (!isExplicitRootDirectory && isHeavyDir(directory.name)) {
            return DirectoryListing.Success(emptyList())
        }

        val files = try {
            directory.listFiles()
        } catch (e: SecurityException) {
            return DirectoryListing.Failed(e)
        } ?: run {
            // listFiles() returns null both for unreadable directories and for a
            // directory deleted (or replaced by a file) between the existence
            // check above and this call. Re-check so the deletion race reports
            // Missing instead of a misleading IO failure.
            try {
                if (!directory.exists() || !directory.isDirectory) {
                    return DirectoryListing.Missing
                }
            } catch (e: SecurityException) {
                return DirectoryListing.Failed(e)
            }
            return DirectoryListing.Failed(
                java.io.IOException("Unable to list directory: ${directory.absolutePath}")
            )
        }

        val sortedFiles = files.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        val result = ArrayList<FileTreeItem>(sortedFiles.size)
        for (file in sortedFiles) {
            if (!showHiddenFiles && file.name.startsWith(".")) {
                continue
            }
            if (excludePatterns.isNotEmpty() && com.crestide.core.filesystem.GlobMatcher.isFileExcluded(file, effectiveRootDir, excludePatterns)) {
                continue
            }
            result.add(
                FileTreeItem(
                    id = file.absolutePath,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    level = level,
                    path = file.absolutePath
                )
            )
        }
        return DirectoryListing.Success(result)
    }

    private fun isHeavyDir(name: String): Boolean {
        return name == ".git" || name == "node_modules" || name == ".gradle" || name == "build" || name == ".svn" || name == ".hg"
    }

    fun listFilesRecursively(
        dir: File,
        level: Int = 0,
        excludePatterns: Map<String, Boolean> = emptyMap(),
        rootDir: File = dir,
        maxDepth: Int = 8,
        showHiddenFiles: Boolean = false
    ): List<FileTreeItem> {
        if (level > maxDepth) return emptyList()
        val result = mutableListOf<FileTreeItem>()
        val files = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: return result

        for (file in files) {
            if (!showHiddenFiles && file.name.startsWith(".")) {
                continue
            }
            if (excludePatterns.isNotEmpty() && com.crestide.core.filesystem.GlobMatcher.isFileExcluded(file, rootDir, excludePatterns)) {
                continue
            }

            val item = FileTreeItem(
                id = file.absolutePath,
                name = file.name,
                isDirectory = file.isDirectory,
                level = level,
                path = file.absolutePath
            )
            result.add(item)
            if (file.isDirectory && !isHeavyDir(file.name)) {
                result.addAll(listFilesRecursively(file, level + 1, excludePatterns, rootDir, maxDepth, showHiddenFiles))
            }
        }
        return result
    }

    fun detectLanguage(filename: String): String = FileTypeRegistry.detectLanguage(filename)

    fun validateName(parentDir: File, name: String): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return "A file or folder name must be provided."
        }
        val illegalChars = Regex("[/\\\\:*?\"<>|]")
        if (illegalChars.containsMatchIn(trimmed)) {
            return "The name is not valid as a file or folder name."
        }
        val target = File(parentDir, trimmed)
        if (target.exists()) {
            return "A file or folder '$trimmed' already exists at this location."
        }
        return null
    }

    suspend fun createNewFile(parentDir: File, name: String): Result<File> = withContext(Dispatchers.IO) {
        try {
            val trimmed = name.trim()
            val validationError = validateName(parentDir, trimmed)
            if (validationError != null) {
                return@withContext Result.failure(IllegalArgumentException(validationError))
            }
            val newFile = File(parentDir, trimmed)
            if (newFile.createNewFile()) {
                Result.success(newFile)
            } else {
                Result.failure(IllegalStateException("Could not create file."))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun renameFile(oldFile: File, newName: String): Result<File> = withContext(Dispatchers.IO) {
        try {
            val parentDir = oldFile.parentFile ?: return@withContext Result.failure(IllegalArgumentException("Parent directory not found."))
            val trimmed = newName.trim()
            val validationError = validateName(parentDir, trimmed)
            if (validationError != null) {
                return@withContext Result.failure(IllegalArgumentException(validationError))
            }
            val newFile = File(parentDir, trimmed)
            if (oldFile.renameTo(newFile)) {
                Result.success(newFile)
            } else {
                Result.failure(IllegalStateException("Could not rename file."))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun createNewFolder(parentDir: File, name: String): Result<File> = withContext(Dispatchers.IO) {
        try {
            val trimmed = name.trim()
            val validationError = validateName(parentDir, trimmed)
            if (validationError != null) {
                return@withContext Result.failure(IllegalArgumentException(validationError))
            }
            val newDir = File(parentDir, trimmed)
            if (newDir.mkdirs()) {
                Result.success(newDir)
            } else {
                Result.failure(IllegalStateException("Could not create directory."))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun copyOrMoveItem(source: File, targetDir: File, isMove: Boolean): Result<File> = withContext(Dispatchers.IO) {
        try {
            if (!source.exists()) {
                return@withContext Result.failure(IllegalStateException("Source '${source.name}' no longer exists."))
            }
            if (!targetDir.exists() || !targetDir.isDirectory) {
                return@withContext Result.failure(IllegalArgumentException("Target directory is invalid."))
            }

            val srcCanonical = source.canonicalPath
            val destDirCanonical = targetDir.canonicalPath

            // Zed / VS Code rule: pasting a folder onto itself targets its parent directory
            val effectiveTargetDir = if (source.isDirectory && destDirCanonical == srcCanonical) {
                source.parentFile ?: targetDir
            } else {
                targetDir
            }
            val effectiveDestDirCanonical = effectiveTargetDir.canonicalPath

            if (source.isDirectory && effectiveDestDirCanonical.startsWith(srcCanonical + File.separator)) {
                val verb = if (isMove) "move" else "copy"
                return@withContext Result.failure(IllegalArgumentException("Cannot $verb '${source.name}' into itself."))
            }

            if (isMove) {
                val srcParentCanonical = source.parentFile?.canonicalPath
                if (srcParentCanonical == effectiveDestDirCanonical) {
                    return@withContext Result.success(source)
                }
                val destFile = File(effectiveTargetDir, source.name)
                if (destFile.exists()) {
                    return@withContext Result.failure(IllegalStateException("A file or folder '${source.name}' already exists at destination."))
                }
                if (source.renameTo(destFile)) {
                    return@withContext Result.success(destFile)
                }
                val copied = if (source.isDirectory) {
                    source.copyRecursively(destFile, overwrite = false)
                } else {
                    source.copyTo(destFile, overwrite = false)
                    true
                }
                if (!copied) {
                    return@withContext Result.failure(IllegalStateException("Could not move '${source.name}'."))
                }
                val deleted = if (source.isDirectory) source.deleteRecursively() else source.delete()
                if (!deleted) {
                    return@withContext Result.failure(IllegalStateException("Copied '${source.name}', but failed to remove original."))
                }
                Result.success(destFile)
            } else {
                val destFile = resolveUniqueCopyTarget(effectiveTargetDir, source.name, source.isDirectory)
                if (source.isDirectory) {
                    if (source.copyRecursively(destFile, overwrite = false)) {
                        Result.success(destFile)
                    } else {
                        Result.failure(IllegalStateException("Could not copy folder '${source.name}'."))
                    }
                } else {
                    source.copyTo(destFile, overwrite = false)
                    Result.success(destFile)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun resolveUniqueCopyTarget(targetDir: File, originalName: String, isDirectory: Boolean): File {
        val direct = File(targetDir, originalName)
        if (!direct.exists()) return direct

        val dotIndex = if (!isDirectory) originalName.lastIndexOf('.') else -1
        val hasExtension = dotIndex > 0
        var base = if (hasExtension) originalName.substring(0, dotIndex) else originalName
        val ext = if (hasExtension) originalName.substring(dotIndex) else ""

        // Match VS Code incrementalNaming ("simple"): foo copy.kt -> foo copy 2.kt
        val copySuffixRegex = Regex("""^(.+ copy)( \d+)?$""")
        var candidateName = originalName
        while (File(targetDir, candidateName).exists()) {
            val match = copySuffixRegex.matchEntire(base)
            base = if (match != null) {
                val prefix = match.groupValues[1]
                val numStr = match.groupValues[2].trim()
                val nextNum = if (numStr.isEmpty()) 2 else (numStr.toIntOrNull()?.plus(1) ?: 2)
                "$prefix $nextNum"
            } else {
                "$base copy"
            }
            candidateName = "$base$ext"
        }
        return File(targetDir, candidateName)
    }

    const val MAX_FILE_SIZE_BYTES = 5L * 1024 * 1024 // 5 MB

    fun isBinaryFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() == 0L) return false
        return try {
            file.inputStream().use { stream ->
                val buffer = ByteArray(512)
                val bytesRead = stream.read(buffer)
                if (bytesRead <= 0) return false
                // Check ELF header (Linux executable / library)
                if (bytesRead >= 4 && buffer[0] == 0x7F.toByte() && buffer[1] == 'E'.code.toByte() && buffer[2] == 'L'.code.toByte() && buffer[3] == 'F'.code.toByte()) {
                    return true
                }
                // Check for null bytes in initial sample
                for (i in 0 until bytesRead) {
                    if (buffer[i] == 0.toByte()) {
                        return true
                    }
                }
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    fun isCandidateAutoOpenFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() == 0L || file.length() > 2L * 1024 * 1024) return false
        val name = file.name
        if (!name.contains('.')) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        val knownCodeExts = setOf(
            "html", "htm", "js", "ts", "jsx", "tsx", "css", "json", "md",
            "txt", "py", "kt", "java", "c", "cpp", "h", "rs", "go",
            "xml", "yaml", "yml", "sh", "sql", "zig", "lua"
        )
        return knownCodeExts.contains(ext) && !isBinaryFile(file)
    }

    suspend fun readFileContent(file: File): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (!file.exists() || !file.isFile) {
                return@withContext Result.failure(IllegalArgumentException("File does not exist or is not a file: ${file.path}"))
            }
            if (file.length() > MAX_FILE_SIZE_BYTES) {
                val sizeMb = file.length() / (1024 * 1024)
                return@withContext Result.failure(IllegalArgumentException("File is too large (${sizeMb}MB). Crest-IDE limit is 5MB."))
            }
            if (isBinaryFile(file)) {
                return@withContext Result.failure(IllegalArgumentException("Cannot open binary or executable file: ${file.name}"))
            }
            Result.success(file.readText())
        } catch (e: OutOfMemoryError) {
            Result.failure(IllegalStateException("Out of memory reading ${file.name}"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun writeFileContent(file: File, content: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            file.writeText(content)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
