package com.crestide.workspace

import com.crestide.core.filesystem.GlobMatcher
import com.crestide.ui.components.FileTreeItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.regex.PatternSyntaxException

data class TextSearchOptions(
    val caseSensitive: Boolean = false,
    val wholeWord: Boolean = false,
    val useRegex: Boolean = false,
    val maxResults: Int = 2000,
    val maxFileSizeBytes: Long = 2L * 1024 * 1024
)

data class TextSearchMatch(
    val lineNumber: Int,
    val column: Int,
    val before: String,
    val matchText: String,
    val after: String
)

data class FileTextSearchResult(
    val filePath: String,
    val fileName: String,
    val relativePath: String,
    val matches: List<TextSearchMatch>
)

data class TextSearchSummary(
    val fileResults: List<FileTextSearchResult>,
    val totalMatchCount: Int,
    val limitHit: Boolean,
    val invalidRegexError: String? = null
)

/**
 * VS Code-inspired workspace text search engine.
 *
 * Scans workspace files off the main thread on [Dispatchers.IO], honoring:
 * - Case sensitivity, whole-word, and regular expression options
 * - Workspace exclude settings and include/exclude globs via [GlobMatcher]
 * - Binary file skipping (extension + first 1024-byte NUL probe) and file size limits
 * - Cooperative coroutine cancellation and bounded result caps
 * - O(N) line/column offset resolution and VS Code-style preview clipping
 */
object WorkspaceTextSearch {

    private const val BINARY_PROBE_BYTES = 1024
    private const val MAX_BEFORE_CHARS = 26
    private const val MAX_PREVIEW_CHARS = 250
    private const val LONG_LINE_BEFORE_CONTEXT = 20
    private const val ELLIPSIS = "…"

    private val WORD_BOUNDARY_REGEX = Regex("\\b")

    private val BINARY_EXTENSIONS = setOf(
        // Images
        "png", "jpg", "jpeg", "gif", "bmp", "webp", "ico", "icns", "tiff", "tif", "psd", "heic", "heif", "avif",
        // Audio / Video
        "mp3", "wav", "ogg", "flac", "aac", "m4a", "mp4", "mkv", "avi", "mov", "webm", "wmv", "flv",
        // Archives / Packages
        "zip", "jar", "war", "ear", "aar", "apk", "aab", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst",
        // Compiled / Native / Bytecode
        "class", "dex", "odex", "vdex", "art", "so", "dll", "dylib", "exe", "bin", "o", "a", "obj", "lib", "pyc", "pyo", "wasm",
        // Fonts / Binary documents / Databases / Keystores
        "ttf", "otf", "woff", "woff2", "eot", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "sqlite", "db", "realm", "keystore", "jks", "p12"
    )

    suspend fun search(
        query: String,
        fileList: List<FileTreeItem>,
        options: TextSearchOptions = TextSearchOptions(),
        activeExcludes: Map<String, Boolean> = emptyMap(),
        includeGlob: String = "",
        excludeGlob: String = "",
        workspaceRootPath: String? = null
    ): TextSearchSummary {
        if (query.isEmpty() || options.maxResults <= 0) {
            return TextSearchSummary(
                fileResults = emptyList(),
                totalMatchCount = 0,
                limitHit = false
            )
        }

        val (compiledRegex, regexError) = compileQueryRegex(query, options)
        if (compiledRegex == null) {
            return TextSearchSummary(
                fileResults = emptyList(),
                totalMatchCount = 0,
                limitHit = false,
                invalidRegexError = regexError
            )
        }

        val includePatterns = parseGlobPatterns(includeGlob)
        val excludePatterns = parseGlobPatterns(excludeGlob)
        val normalizedRoot = workspaceRootPath?.replace('\\', '/')?.trimEnd('/')

        return withContext(Dispatchers.IO) {
            val fileResults = ArrayList<FileTextSearchResult>()
            val seenPaths = HashSet<String>()
            var totalMatchCount = 0
            var limitHit = false

            for (item in fileList) {
                currentCoroutineContext().ensureActive()

                if (totalMatchCount >= options.maxResults) {
                    limitHit = true
                    break
                }

                if (item.isDirectory) continue
                if (!seenPaths.add(item.path)) continue

                val relativePath = resolveRelativePath(item.path, item.name, normalizedRoot)

                if (activeExcludes.isNotEmpty() && GlobMatcher.isExcluded(relativePath, activeExcludes)) {
                    continue
                }
                if (excludePatterns.isNotEmpty() && excludePatterns.any { GlobMatcher.matches(it, relativePath) }) {
                    continue
                }
                if (includePatterns.isNotEmpty() && includePatterns.none { GlobMatcher.matches(it, relativePath) }) {
                    continue
                }

                val file = File(item.path)
                val text = readTextFileIfSearchable(file, options.maxFileSizeBytes) ?: continue

                val fileMatches = ArrayList<TextSearchMatch>()
                var lineOffsets: LineOffsets? = null
                var currentLineIdx = 0

                for (match in compiledRegex.findAll(text)) {
                    if (totalMatchCount >= options.maxResults) {
                        limitHit = true
                        break
                    }

                    val offsets = lineOffsets ?: computeLineOffsets(text).also { lineOffsets = it }
                    val matchStart = match.range.first
                    val matchEnd = match.range.last + 1

                    val lastLineIdx = offsets.starts.size - 1
                    while (currentLineIdx < lastLineIdx && matchStart >= offsets.starts[currentLineIdx + 1]) {
                        currentLineIdx++
                    }

                    val lineStart = offsets.starts[currentLineIdx]
                    val lineEnd = offsets.ends[currentLineIdx]
                    val lineText = text.substring(lineStart, lineEnd)

                    val matchCol0 = (matchStart - lineStart).coerceIn(0, lineText.length)
                    val matchEndCol0 = (matchEnd - lineStart).coerceIn(matchCol0, lineText.length)

                    val (before, matchText, after) = buildMatchPreview(lineText, matchCol0, matchEndCol0)

                    fileMatches.add(
                        TextSearchMatch(
                            lineNumber = currentLineIdx + 1,
                            column = matchCol0 + 1,
                            before = before,
                            matchText = matchText,
                            after = after
                        )
                    )
                    totalMatchCount++

                    if (totalMatchCount >= options.maxResults) {
                        limitHit = true
                        break
                    }
                }

                if (fileMatches.isNotEmpty()) {
                    fileResults.add(
                        FileTextSearchResult(
                            filePath = item.path,
                            fileName = item.name,
                            relativePath = relativePath,
                            matches = fileMatches
                        )
                    )
                }

                if (limitHit) break
            }

            TextSearchSummary(
                fileResults = fileResults,
                totalMatchCount = totalMatchCount,
                limitHit = limitHit
            )
        }
    }

    private fun compileQueryRegex(query: String, options: TextSearchOptions): Pair<Regex?, String?> {
        val regexOptions = buildSet {
            if (!options.caseSensitive) add(RegexOption.IGNORE_CASE)
            if (options.useRegex) add(RegexOption.MULTILINE)
        }
        return try {
            val regex = if (options.useRegex) {
                // Validate raw pattern first so unbalanced parens cannot be closed by "(?:...)"
                val raw = Regex(query, regexOptions)
                if (options.wholeWord) {
                    Regex("\\b(?:$query)\\b", regexOptions)
                } else {
                    raw
                }
            } else {
                val escaped = Regex.escape(query)
                val pattern = if (options.wholeWord) {
                    val prefix = if (isAsciiWordChar(query.first())) "\\b" else ""
                    val suffix = if (isAsciiWordChar(query.last())) "\\b" else ""
                    "$prefix$escaped$suffix"
                } else {
                    escaped
                }
                Regex(pattern, regexOptions)
            }
            regex to null
        } catch (e: PatternSyntaxException) {
            null to (e.description ?: e.message)
        }
    }

    private fun isAsciiWordChar(ch: Char): Boolean {
        return ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'
    }

    private fun parseGlobPatterns(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(',')
            .map { it.trim().removePrefix("./") }
            .filter { it.isNotEmpty() }
    }

    private fun resolveRelativePath(
        filePath: String,
        fileName: String,
        normalizedRoot: String?
    ): String {
        val normalizedPath = filePath.replace('\\', '/')
        if (normalizedRoot != null && normalizedRoot.isNotEmpty()) {
            val prefix = "$normalizedRoot/"
            if (normalizedPath.startsWith(prefix)) {
                return normalizedPath.substring(prefix.length)
            }
            if (normalizedPath == normalizedRoot) {
                return fileName
            }
        }
        return normalizedPath
    }

    private fun readTextFileIfSearchable(file: File, maxFileSizeBytes: Long): String? {
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        if (hasBinaryExtension(file.name)) return null

        val length = file.length()
        if (length <= 0L || length > maxFileSizeBytes) return null

        return try {
            val probeSize = minOf(length, BINARY_PROBE_BYTES.toLong()).toInt()
            val probeBuffer = ByteArray(probeSize)
            val bytesRead = FileInputStream(file).use { input ->
                var offset = 0
                while (offset < probeSize) {
                    val read = input.read(probeBuffer, offset, probeSize - offset)
                    if (read <= 0) break
                    offset += read
                }
                offset
            }
            if (bytesRead <= 0) return null

            for (i in 0 until bytesRead) {
                if (probeBuffer[i] == 0.toByte()) {
                    return null
                }
            }

            val content = if (length <= bytesRead) {
                String(probeBuffer, 0, bytesRead, Charsets.UTF_8)
            } else {
                file.readText(Charsets.UTF_8)
            }
            if (content.startsWith('\uFEFF')) content.substring(1) else content
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun hasBinaryExtension(fileName: String): Boolean {
        val dotIndex = fileName.lastIndexOf('.')
        if (dotIndex < 0 || dotIndex == fileName.lastIndex) return false
        val ext = fileName.substring(dotIndex + 1).lowercase()
        return ext in BINARY_EXTENSIONS
    }

    private class LineOffsets(
        val starts: IntArray,
        val ends: IntArray
    )

    private fun computeLineOffsets(text: String): LineOffsets {
        val len = text.length
        val starts = ArrayList<Int>(64)
        val ends = ArrayList<Int>(64)

        var lineStart = 0
        var i = 0
        while (i < len) {
            val c = text[i]
            if (c == '\r') {
                starts.add(lineStart)
                ends.add(i)
                i += if (i + 1 < len && text[i + 1] == '\n') 2 else 1
                lineStart = i
            } else if (c == '\n') {
                starts.add(lineStart)
                ends.add(i)
                i += 1
                lineStart = i
            } else {
                i += 1
            }
        }

        if (lineStart < len || starts.isEmpty() || (len > 0 && (text[len - 1] == '\n' || text[len - 1] == '\r'))) {
            starts.add(lineStart)
            ends.add(len)
        }

        return LineOffsets(starts.toIntArray(), ends.toIntArray())
    }

    /**
     * Produces a VS Code `MatchImpl.preview()`-compatible snippet:
     * - Long/minified lines (> 250 chars) are sliced starting at most 20 chars before the match.
     * - `before` is left-trimmed to at most 26 chars with a leading '…' when truncated.
     * - `matchText` and `after` are capped so `before + matchText + after` <= 250 chars.
     */
    internal fun buildMatchPreview(
        lineText: String,
        matchStartCol0: Int,
        matchEndCol0: Int
    ): Triple<String, String, String> {
        val sliceStart = if (lineText.length > MAX_PREVIEW_CHARS) {
            (matchStartCol0 - LONG_LINE_BEFORE_CONTEXT).coerceAtLeast(0)
        } else {
            0
        }

        var hasNonWhitespaceBeforeSlice = false
        if (sliceStart > 0) {
            for (i in 0 until sliceStart) {
                if (!lineText[i].isWhitespace()) {
                    hasNonWhitespaceBeforeSlice = true
                    break
                }
            }
        }

        val rawBefore = lineText.substring(sliceStart, matchStartCol0)
        val before = trimBefore(rawBefore, forceEllipsis = hasNonWhitespaceBeforeSlice)

        var charsRemaining = (MAX_PREVIEW_CHARS - before.length).coerceAtLeast(0)
        val matchLen = (matchEndCol0 - matchStartCol0).coerceAtLeast(0)
        val clippedMatchLen = minOf(matchLen, charsRemaining)
        val matchText = lineText.substring(matchStartCol0, matchStartCol0 + clippedMatchLen)
        charsRemaining = (charsRemaining - matchText.length).coerceAtLeast(0)

        val afterEnd = minOf(lineText.length, matchEndCol0 + charsRemaining)
        val after = lineText.substring(matchEndCol0, afterEnd)

        return Triple(before, matchText, after)
    }

    private fun trimBefore(rawBefore: String, forceEllipsis: Boolean): String {
        val trimmed = rawBefore.trimStart()
        if (!forceEllipsis && trimmed.length <= MAX_BEFORE_CHARS) {
            return trimmed
        }

        val contentBudget = MAX_BEFORE_CHARS - ELLIPSIS.length
        if (forceEllipsis && trimmed.length <= contentBudget) {
            return ELLIPSIS + trimmed
        }

        // Prefer cutting at a word boundary while staying within the 26-char total limit
        for (match in WORD_BOUNDARY_REGEX.findAll(trimmed)) {
            val idx = match.range.first
            if (idx <= 0) continue
            val candidate = trimmed.substring(idx).trimStart()
            if (candidate.length <= contentBudget) {
                return ELLIPSIS + candidate
            }
        }

        return ELLIPSIS + trimmed.takeLast(contentBudget)
    }
}
