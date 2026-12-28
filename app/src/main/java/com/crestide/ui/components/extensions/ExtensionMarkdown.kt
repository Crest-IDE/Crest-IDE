package com.crestide.ui.components.extensions

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crestide.icons.CrestIcons
import com.crestide.ui.theme.LocalCrestColors
import java.io.File

/**
 * Minimal, safe Markdown rendering for extension READMEs.
 *
 * Security model (README content is untrusted package data):
 * - Raw HTML is never interpreted: tags are stripped, text is drawn as
 *   plain Compose [Text]. No WebView, no script execution, no bridge access.
 * - Links are only annotated (tappable) when [isSafeHttpsUrl] accepts them
 *   (credential-free HTTPS); other links render as plain text.
 * - Remote images are never fetched (the project has no image loader and
 *   remote fetching for untrusted content would leak requests to arbitrary
 *   hosts); they render as labeled placeholders, tappable only for safe
 *   HTTPS URLs. Relative images inside an installed package are decoded
 *   from disk under a canonical-path guard, like the extension icon.
 * - The parser is total: malformed input (unclosed fences/emphasis/links)
 *   degrades to literal text instead of throwing.
 */
internal sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class ImageBlock(val alt: String, val url: String) : MarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
    data class ListBlock(val items: List<MarkdownListItem>) : MarkdownBlock
    data class TableBlock(val header: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Blockquote(val text: String) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
}

internal data class MarkdownListItem(
    val text: String,
    /** Nesting depth from leading indentation (0 = top level). */
    val indentLevel: Int,
    /** Explicit number for ordered items, null for bullets. */
    val orderedNumber: Int?
)

private val ATX_HEADING = Regex("""^(#{1,6})\s+(.*?)\s*#*\s*$""")
private val FENCE = Regex("""^```\s*([^`\s]*).*$""")
private val THEMATIC_BREAK = Regex("""^([-*_])(\s*\1\s*){2,}$""")
private val SETEXT_H1 = Regex("""^=+\s*$""")
private val SETEXT_H2 = Regex("""^-+\s*$""")
private val BLOCKQUOTE_PREFIX = Regex("""^>\s?""")
private val LIST_ITEM = Regex("""^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$""")
private val TABLE_SEPARATOR_CELL = Regex("""^:?-{1,}:?$""")
private val SINGLE_IMAGE = Regex("""^!\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)$""")

internal fun parseMarkdown(source: String): List<MarkdownBlock> {
    val lines = source.replace("\r\n", "\n").replace('\r', '\n').split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0

    fun isTableStart(index: Int): Boolean {
        if (index + 1 >= lines.size) return false
        if (!lines[index].contains('|')) return false
        val separator = splitTableRow(lines[index + 1]) ?: return false
        return separator.isNotEmpty() && separator.all { TABLE_SEPARATOR_CELL.matches(it.trim()) }
    }

    fun startsBlock(index: Int): Boolean {
        val trimmed = lines[index].trim()
        if (trimmed.isEmpty()) return true
        val fence = FENCE.matchEntire(trimmed)
        if (fence != null) return true
        if (ATX_HEADING.matches(trimmed)) return true
        if (LIST_ITEM.matches(lines[index])) return true
        if (trimmed.startsWith(">")) return true
        if (isTableStart(index)) return true
        return false
    }

    while (i < lines.size) {
        val rawLine = lines[i]
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) {
            i++
            continue
        }

        val fenceMatch = FENCE.matchEntire(trimmed)
        if (fenceMatch != null) {
            val language = fenceMatch.groupValues[1].takeIf { it.isNotBlank() }
            val code = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                if (code.isNotEmpty()) code.append('\n')
                code.append(lines[i])
                i++
            }
            if (i < lines.size) i++ // closing fence (unterminated fence runs to EOF)
            blocks += MarkdownBlock.CodeBlock(language, code.toString())
            continue
        }

        val headingMatch = ATX_HEADING.matchEntire(trimmed)
        if (headingMatch != null) {
            blocks += MarkdownBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2])
            i++
            continue
        }

        if (trimmed.startsWith(">")) {
            val quote = StringBuilder()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                if (quote.isNotEmpty()) quote.append(' ')
                quote.append(lines[i].trim().replace(BLOCKQUOTE_PREFIX, ""))
                i++
            }
            blocks += MarkdownBlock.Blockquote(quote.toString().trim())
            continue
        }

        if (isTableStart(i)) {
            val header = splitTableRow(lines[i]).orEmpty()
            i += 2 // header + separator
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                splitTableRow(lines[i])?.let { rows += it }
                i++
            }
            blocks += MarkdownBlock.TableBlock(header, rows)
            continue
        }

        if (LIST_ITEM.matches(rawLine)) {
            val items = mutableListOf<MarkdownListItem>()
            while (i < lines.size) {
                val match = LIST_ITEM.matchEntire(lines[i]) ?: break
                val indent = match.groupValues[1].length
                val marker = match.groupValues[2]
                val ordered = marker.firstOrNull()?.isDigit() == true
                items += MarkdownListItem(
                    text = match.groupValues[3].trim(),
                    indentLevel = (indent / 2).coerceAtMost(4),
                    orderedNumber = if (ordered) marker.dropLast(1).toIntOrNull() else null
                )
                i++
            }
            blocks += MarkdownBlock.ListBlock(items)
            continue
        }

        if (THEMATIC_BREAK.matches(trimmed)) {
            blocks += MarkdownBlock.HorizontalRule
            i++
            continue
        }

        // Paragraph, honoring setext headings and stopping at the next block.
        val paragraph = StringBuilder(trimmed)
        i++
        var setextLevel = 0
        while (i < lines.size) {
            val next = lines[i].trim()
            if (next.isEmpty()) break
            if (SETEXT_H1.matches(next)) {
                setextLevel = 1
                i++
                break
            }
            if (SETEXT_H2.matches(next)) {
                setextLevel = 2
                i++
                break
            }
            if (startsBlock(i)) break
            if (THEMATIC_BREAK.matches(next)) break
            paragraph.append(' ').append(next)
            i++
        }
        val paragraphText = paragraph.toString().trim()
        val imageMatch = if (setextLevel == 0) SINGLE_IMAGE.matchEntire(paragraphText) else null
        if (setextLevel > 0) {
            blocks += MarkdownBlock.Heading(setextLevel, paragraphText)
        } else if (imageMatch != null) {
            blocks += MarkdownBlock.ImageBlock(
                alt = imageMatch.groupValues[1],
                url = imageMatch.groupValues[2]
            )
        } else {
            blocks += MarkdownBlock.Paragraph(paragraphText)
        }
    }
    return blocks
}

/** Splits one table row on unescaped pipes; null when the line has no pipe. */
private fun splitTableRow(line: String): List<String>? {
    if (!line.contains('|')) return null
    var row = line.trim()
    if (row.startsWith("|")) row = row.substring(1)
    if (row.endsWith("|") && !row.endsWith("\\|")) row = row.dropLast(1)
    val cells = mutableListOf<String>()
    val current = StringBuilder()
    var index = 0
    while (index < row.length) {
        val ch = row[index]
        if (ch == '\\' && index + 1 < row.length && row[index + 1] == '|') {
            current.append('|')
            index += 2
        } else if (ch == '|') {
            cells += current.toString().trim()
            current.clear()
            index++
        } else {
            current.append(ch)
            index++
        }
    }
    cells += current.toString().trim()
    return cells
}

@Composable
internal fun MarkdownDocument(
    source: String,
    modifier: Modifier = Modifier,
    baseDir: File? = null
) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    val blocks = androidx.compose.runtime.remember(source) { parseMarkdown(source) }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> MarkdownText(
                    text = block.text,
                    fontSize = when (block.level) {
                        1 -> 22.sp
                        2 -> 18.sp
                        3 -> 16.sp
                        else -> 14.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textActive,
                    onOpenUrl = { openHttpsUrl(context, it) }
                )

                is MarkdownBlock.Paragraph -> MarkdownText(
                    text = block.text,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    color = colors.textPrimary.copy(alpha = 0.92f),
                    onOpenUrl = { openHttpsUrl(context, it) }
                )

                is MarkdownBlock.ImageBlock -> MarkdownImageBlock(block = block, baseDir = baseDir)

                is MarkdownBlock.CodeBlock -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.inputBg)
                        .padding(10.dp)
                ) {
                    Text(
                        text = block.code,
                        color = colors.textPrimary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    )
                }

                is MarkdownBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    block.items.forEach { item ->
                        Row(modifier = Modifier.padding(start = (item.indentLevel * 16).dp)) {
                            Text(
                                text = item.orderedNumber?.let { "$it." } ?: "•",
                                color = colors.textSecondary,
                                fontSize = 13.5.sp,
                                modifier = Modifier.width(22.dp)
                            )
                            MarkdownText(
                                text = item.text,
                                fontSize = 13.5.sp,
                                lineHeight = 19.sp,
                                color = colors.textPrimary.copy(alpha = 0.92f),
                                onOpenUrl = { openHttpsUrl(context, it) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                is MarkdownBlock.TableBlock -> Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    Column {
                        MarkdownTableRow(block.header, header = true)
                        HorizontalDivider(color = colors.border)
                        block.rows.forEach { row ->
                            MarkdownTableRow(row, header = false)
                            HorizontalDivider(color = colors.border.copy(alpha = 0.5f))
                        }
                    }
                }

                is MarkdownBlock.Blockquote -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.surface.copy(alpha = 0.6f))
                        .drawBehind {
                            drawRect(
                                color = colors.accentPrimary,
                                topLeft = Offset.Zero,
                                size = Size(3.dp.toPx(), size.height)
                            )
                        }
                ) {
                    MarkdownText(
                        text = block.text,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        fontStyle = FontStyle.Italic,
                        color = colors.textSecondary,
                        onOpenUrl = { openHttpsUrl(context, it) },
                        modifier = Modifier.padding(
                            start = 13.dp,
                            end = 10.dp,
                            top = 6.dp,
                            bottom = 6.dp
                        )
                    )
                }

                MarkdownBlock.HorizontalRule -> HorizontalDivider(color = colors.border)
            }
        }
    }
}

@Composable
private fun MarkdownImageBlock(block: MarkdownBlock.ImageBlock, baseDir: File?) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    val bitmap = remember(baseDir, block.url) {
        if (baseDir == null || block.url.contains("://") || block.url.startsWith("//")) {
            null
        } else {
            runCatching {
                if (block.url.startsWith("/") || block.url.startsWith("\\")) {
                    null
                } else {
                    val root = baseDir.canonicalFile
                    val candidate = File(root, block.url).canonicalFile
                    if (!candidate.isFile || !candidate.toPath().startsWith(root.toPath())) {
                        null
                    } else {
                        BitmapFactory.decodeFile(candidate.absolutePath)?.asImageBitmap()
                    }
                }
            }.getOrNull()
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = block.alt.ifBlank { null },
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .clip(RoundedCornerShape(6.dp))
        )
    } else {
        val safe = isSafeHttpsUrl(block.url)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(colors.surface.copy(alpha = 0.65f))
                .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                .then(if (safe) Modifier.clickable { openHttpsUrl(context, block.url) } else Modifier)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = CrestIcons.FileTextOutlined,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "[Image: ${block.alt.ifBlank { "image" }}]",
                color = if (safe) colors.accentPrimary else colors.textSecondary,
                fontSize = 12.5.sp,
                modifier = Modifier.weight(1f)
            )
            if (safe) {
                Icon(
                    imageVector = CrestIcons.ArrowUpRight,
                    contentDescription = "Open image",
                    tint = colors.textMuted,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableRow(cells: List<String>, header: Boolean) {
    val colors = LocalCrestColors.current
    val context = LocalContext.current
    Row {
        cells.forEach { cell ->
            Box(modifier = Modifier.widthIn(min = 110.dp, max = 240.dp)) {
                MarkdownText(
                    text = cell,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (header) colors.textActive else colors.textPrimary.copy(alpha = 0.92f),
                    onOpenUrl = { openHttpsUrl(context, it) },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun MarkdownText(
    text: String,
    fontSize: androidx.compose.ui.unit.TextUnit,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    lineHeight: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    fontWeight: FontWeight = FontWeight.Normal,
    fontStyle: FontStyle = FontStyle.Normal,
    onOpenUrl: (String) -> Unit
) {
    val colors = LocalCrestColors.current
    val annotated = androidx.compose.runtime.remember(text, colors.accentBlue, colors.inputBg, colors.accentPrimary) {
        buildMarkdownAnnotated(text, colors.accentBlue, colors.inputBg, colors.accentPrimary)
    }
    ClickableText(
        text = annotated,
        onClick = { offset ->
            annotated.getStringAnnotations(URL_ANNOTATION, offset, offset)
                .firstOrNull()
                ?.let { onOpenUrl(it.item) }
        },
        modifier = modifier,
        style = androidx.compose.ui.text.TextStyle(
            color = color,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = fontWeight,
            fontStyle = fontStyle
        )
    )
}

private const val URL_ANNOTATION = "crest.markdown.url"

private fun buildMarkdownAnnotated(
    text: String,
    linkColor: androidx.compose.ui.graphics.Color,
    codeBackground: androidx.compose.ui.graphics.Color,
    imageColor: androidx.compose.ui.graphics.Color
): AnnotatedString = buildAnnotatedString { appendInline(text, linkColor, codeBackground, imageColor, allowLinks = true) }

private fun AnnotatedString.Builder.appendInline(
    text: String,
    linkColor: androidx.compose.ui.graphics.Color,
    codeBackground: androidx.compose.ui.graphics.Color,
    imageColor: androidx.compose.ui.graphics.Color,
    allowLinks: Boolean
) {
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        when {
            ch == '\\' && i + 1 < text.length -> {
                append(text[i + 1])
                i += 2
            }

            ch == '<' -> {
                val close = text.indexOf('>', i)
                val tagContent = if (close > i) text.substring(i + 1, close).trim() else ""
                when {
                    close > i && (tagContent.startsWith("http://") || tagContent.startsWith("https://")) -> {
                        appendAutolink(tagContent, linkColor, allowLinks)
                        i = close + 1
                    }
                    close > i && tagContent.firstOrNull()?.let { it.isLetter() || it == '/' || it == '!' } == true -> {
                        // Raw HTML tag: stripped, inner text kept as normal text.
                        i = close + 1
                    }
                    else -> {
                        append(ch)
                        i++
                    }
                }
            }

            ch == '`' -> {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBackground
                        )
                    ) { append(text.substring(i + 1, close)) }
                    i = close + 1
                } else {
                    append(ch)
                    i++
                }
            }

            allowLinks && ch == '!' && i + 1 < text.length && text[i + 1] == '[' -> {
                val parsed = parseLinkTarget(text, i + 1)
                if (parsed != null) {
                    val (label, url, end) = parsed
                    val placeholder = "[Image: ${label.ifBlank { "image" }}]"
                    if (isSafeHttpsUrl(url)) {
                        pushStringAnnotation(URL_ANNOTATION, url)
                        withStyle(SpanStyle(color = imageColor, textDecoration = TextDecoration.Underline)) {
                            append(placeholder)
                        }
                        pop()
                    } else {
                        withStyle(SpanStyle(color = imageColor)) { append(placeholder) }
                    }
                    i = end
                } else {
                    append(ch)
                    i++
                }
            }

            allowLinks && ch == '[' -> {
                val parsed = parseLinkTarget(text, i)
                if (parsed != null) {
                    val (label, url, end) = parsed
                    if (isSafeHttpsUrl(url)) {
                        pushStringAnnotation(URL_ANNOTATION, url)
                        withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                            appendInline(label, linkColor, codeBackground, imageColor, allowLinks = false)
                        }
                        pop()
                    } else {
                        appendInline(label, linkColor, codeBackground, imageColor, allowLinks = false)
                    }
                    i = end
                } else {
                    append(ch)
                    i++
                }
            }

            (ch == '*' || ch == '_') -> {
                val triple = text.startsWith("$ch$ch$ch", i)
                val double = text.startsWith("$ch$ch", i)
                when {
                    triple -> {
                        val close = text.indexOf("$ch$ch$ch", i + 3)
                        if (close > i + 3) {
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) {
                                appendInline(text.substring(i + 3, close), linkColor, codeBackground, imageColor, allowLinks)
                            }
                            i = close + 3
                        } else {
                            append(ch)
                            i++
                        }
                    }
                    double -> {
                        val close = text.indexOf("$ch$ch", i + 2)
                        if (close > i + 2) {
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                appendInline(text.substring(i + 2, close), linkColor, codeBackground, imageColor, allowLinks)
                            }
                            i = close + 2
                        } else {
                            append(ch)
                            i++
                        }
                    }
                    else -> {
                        val close = text.indexOf(ch, i + 1)
                        if (close > i + 1 && text[i + 1] != ' ' && text[close - 1] != ' ') {
                            withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                                appendInline(text.substring(i + 1, close), linkColor, codeBackground, imageColor, allowLinks)
                            }
                            i = close + 1
                        } else {
                            append(ch)
                            i++
                        }
                    }
                }
            }

            ch == '~' && text.startsWith("~~", i) -> {
                val close = text.indexOf("~~", i + 2)
                if (close > i + 2) {
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        appendInline(text.substring(i + 2, close), linkColor, codeBackground, imageColor, allowLinks)
                    }
                    i = close + 2
                } else {
                    append(ch)
                    i++
                }
            }

            else -> {
                append(ch)
                i++
            }
        }
    }
}

private fun AnnotatedString.Builder.appendAutolink(
    url: String,
    linkColor: androidx.compose.ui.graphics.Color,
    allowLinks: Boolean
) {
    if (allowLinks && isSafeHttpsUrl(url)) {
        pushStringAnnotation(URL_ANNOTATION, url)
        withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(url) }
        pop()
    } else {
        append(url)
    }
}

/** Parses `[label](url)` starting at the `[` at [start]; returns label, url, index past `)`. */
private fun parseLinkTarget(text: String, start: Int): Triple<String, String, Int>? {
    val labelEnd = text.indexOf(']', start + 1)
    if (labelEnd < 0 || labelEnd + 1 >= text.length || text[labelEnd + 1] != '(') return null
    val urlEnd = text.indexOf(')', labelEnd + 2)
    if (urlEnd < 0) return null
    val url = text.substring(labelEnd + 2, urlEnd).trim().split(' ').firstOrNull().orEmpty()
    return Triple(text.substring(start + 1, labelEnd), url, urlEnd + 1)
}

