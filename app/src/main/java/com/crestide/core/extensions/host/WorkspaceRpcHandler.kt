package com.crestide.core.extensions.host

import com.crestide.core.extensions.model.ExtensionCapability
import com.crestide.core.filesystem.GlobMatcher
import org.json.JSONArray
import java.io.File

/**
 * Registers scoped `MainThreadWorkspace` RPC handlers modeled after Zed's
 * `WorktreeDelegate` and VS Code's `workspace.fs`. All file paths are strictly
 * confined to the active workspace root via canonical path verification.
 */
object WorkspaceRpcHandler {

    private const val MAX_READ_BYTES = 2 * 1024 * 1024 // 2 MB guard for worker memory
    private val DEFAULT_IGNORED_DIRS = setOf(".git", "node_modules", "build", ".gradle")

    fun register(host: ExtensionHost, getWorkspaceRoot: () -> File?) {
        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE,
            method = "getRootPath",
            requiredCapability = ExtensionCapability.WORKSPACE_READ
        ) { _, _ ->
            getWorkspaceRoot()?.canonicalPath ?: ""
        }

        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE,
            method = "readFile",
            requiredCapability = ExtensionCapability.WORKSPACE_READ
        ) { _, params ->
            val relPath = params.optString("path").trim()
            val target = resolveSafeWorkspaceFile(getWorkspaceRoot(), relPath)
            require(target.exists() && target.isFile) { "File not found: $relPath" }
            require(target.length() <= MAX_READ_BYTES) {
                "File exceeds maximum extension read size (2 MB): $relPath"
            }
            target.readText()
        }

        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE,
            method = "writeFile",
            requiredCapability = ExtensionCapability.WORKSPACE_WRITE
        ) { _, params ->
            val relPath = params.optString("path").trim()
            val content = params.optString("content", "")
            val target = resolveSafeWorkspaceFile(getWorkspaceRoot(), relPath)
            target.parentFile?.mkdirs()
            target.writeText(content)
            true
        }

        host.registerHandler(
            proxyId = RpcProxyId.MAIN_THREAD_WORKSPACE,
            method = "findFiles",
            requiredCapability = ExtensionCapability.WORKSPACE_READ
        ) { _, params ->
            val root = getWorkspaceRoot()?.canonicalFile
                ?: throw IllegalStateException("No active workspace")
            val pattern = params.optString("glob", "**/*").trim().ifEmpty { "**/*" }
            val maxResults = params.optInt("maxResults", 200).coerceIn(1, 1000)

            val matches = JSONArray()
            val rootPath = root.toPath()
            val stack = ArrayDeque<File>()
            if (root.exists() && root.isDirectory) stack.add(root)

            while (stack.isNotEmpty() && matches.length() < maxResults) {
                val dir = stack.removeFirst()
                val children = dir.listFiles()?.sortedBy { it.name } ?: continue
                for (child in children) {
                    if (matches.length() >= maxResults) break
                    if (child.isDirectory) {
                        if (child.name !in DEFAULT_IGNORED_DIRS) {
                            stack.addLast(child)
                        }
                    } else if (child.isFile) {
                        val rel = rootPath.relativize(child.canonicalFile.toPath())
                            .toString()
                            .replace(File.separatorChar, '/')
                        if (GlobMatcher.matches(pattern, rel)) {
                            matches.put(rel)
                        }
                    }
                }
            }
            matches
        }
    }

    internal fun resolveSafeWorkspaceFile(root: File?, relativePath: String): File {
        val canonicalRoot = root?.canonicalFile
            ?: throw IllegalStateException("No active workspace")
        require(relativePath.isNotEmpty() && !relativePath.startsWith("/")) {
            "Path must be relative to workspace root: '$relativePath'"
        }
        val resolved = File(canonicalRoot, relativePath).canonicalFile
        require(resolved.toPath().startsWith(canonicalRoot.toPath())) {
            "Path escapes workspace root: '$relativePath'"
        }
        return resolved
    }
}
