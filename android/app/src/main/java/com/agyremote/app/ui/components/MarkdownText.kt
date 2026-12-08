package com.agyremote.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyCanvas
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import kotlinx.coroutines.delay
import java.net.URLDecoder
import kotlin.math.ceil

// ---------------------------------------------------------------------------
// Pure Kotlin Markdown AST & Parser (100% JVM unit-testable)
// ---------------------------------------------------------------------------

enum class TableAlignment {
    LEFT,
    CENTER,
    RIGHT
}

sealed interface MarkdownInline {
    data class Text(val text: String) : MarkdownInline
    data class Bold(val children: List<MarkdownInline>) : MarkdownInline
    data class Italic(val children: List<MarkdownInline>) : MarkdownInline
    data class Strikethrough(val children: List<MarkdownInline>) : MarkdownInline
    data class InlineCode(val code: String) : MarkdownInline
    data class Link(val label: List<MarkdownInline>, val url: String) : MarkdownInline
}

data class MarkdownListItem(
    val ordered: Boolean,
    val number: Int? = null,
    val indentLevel: Int = 0,
    val inlines: List<MarkdownInline>
)

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val inlines: List<MarkdownInline>) : MarkdownBlock
    data class Paragraph(val inlines: List<MarkdownInline>) : MarkdownBlock
    data class CodeBlock(
        val language: String,
        val code: String,
        val isClosed: Boolean = true
    ) : MarkdownBlock

    data class BlockQuote(val blocks: List<MarkdownBlock>) : MarkdownBlock
    data class ListBlock(val items: List<MarkdownListItem>) : MarkdownBlock
    data class Table(
        val headers: List<List<MarkdownInline>>,
        val alignments: List<TableAlignment>,
        val rows: List<List<List<MarkdownInline>>>
    ) : MarkdownBlock

    data object HorizontalRule : MarkdownBlock
}

object MarkdownParser {
    private val headingRegex = Regex("^ {0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*$")
    private val fenceOpenRegex = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
    private val hrRegex = Regex("^ {0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
    private val blockquoteRegex = Regex("^ {0,3}>\\s?(.*)$")
    private val unorderedListRegex = Regex("^([ \\t]*)([-*+•])\\s+(.*)$")
    private val orderedListRegex = Regex("^([ \\t]*)(\\d{1,4})[.)]\\s+(.*)$")
    private val tableSepCellRegex = Regex("^:?-{2,}:?$")

    fun parse(markdown: String, isStreaming: Boolean = false): List<MarkdownBlock> {
        if (markdown.isEmpty()) return emptyList()
        val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n")
        return parseLines(lines, isStreaming)
    }

    private fun parseLines(lines: List<String>, isStreaming: Boolean): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        var i = 0
        val n = lines.size

        while (i < n) {
            val line = lines[i]
            if (line.isBlank()) {
                i++
                continue
            }

            // 1. Fenced Code Block (``` or ~~~)
            val fenceMatch = fenceOpenRegex.matchEntire(line)
            if (fenceMatch != null) {
                val fence = fenceMatch.groupValues[1]
                val fenceChar = fence[0]
                val fenceLen = fence.length
                val info = fenceMatch.groupValues[2].trim()
                val language = info.substringBefore(' ').trim()
                val codeLines = mutableListOf<String>()
                var closed = false
                i++
                while (i < n) {
                    val candidate = lines[i]
                    if (isClosingFence(candidate, fenceChar, fenceLen)) {
                        closed = true
                        i++
                        break
                    }
                    codeLines.add(candidate)
                    i++
                }
                blocks.add(
                    MarkdownBlock.CodeBlock(
                        language = language,
                        code = codeLines.joinToString("\n"),
                        isClosed = closed
                    )
                )
                continue
            }

            // 2. Markdown Pipe Table (checked before HR so header + |---| parses as table)
            if (isTableStart(lines, i)) {
                val headerCells = splitTableRow(lines[i])
                val sepCells = splitTableRow(lines[i + 1])
                val colCount = maxOf(headerCells.size, sepCells.size)
                val alignments = List(colCount) { idx ->
                    parseAlignment(sepCells.getOrNull(idx).orEmpty())
                }
                val parsedHeaders = List(colCount) { idx ->
                    parseInlines(headerCells.getOrNull(idx).orEmpty().trim())
                }
                val parsedRows = mutableListOf<List<List<MarkdownInline>>>()
                i += 2
                while (i < n) {
                    val rowLine = lines[i]
                    if (rowLine.isBlank() ||
                        !containsUnescapedPipe(rowLine) ||
                        fenceOpenRegex.matches(rowLine) ||
                        headingRegex.matches(rowLine) ||
                        blockquoteRegex.matches(rowLine) ||
                        hrRegex.matches(rowLine)
                    ) {
                        break
                    }
                    val rowCells = splitTableRow(rowLine)
                    parsedRows.add(
                        List(colCount) { idx ->
                            parseInlines(rowCells.getOrNull(idx).orEmpty().trim())
                        }
                    )
                    i++
                }
                blocks.add(
                    MarkdownBlock.Table(
                        headers = parsedHeaders,
                        alignments = alignments,
                        rows = parsedRows
                    )
                )
                continue
            }

            // 3. Heading (# .. ####)
            val headingMatch = headingRegex.matchEntire(line)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length.coerceAtMost(4)
                val text = headingMatch.groupValues[2].trim()
                blocks.add(MarkdownBlock.Heading(level = level, inlines = parseInlines(text)))
                i++
                continue
            }

            // 4. Horizontal Rule (---, ***, ___)
            if (hrRegex.matches(line)) {
                blocks.add(MarkdownBlock.HorizontalRule)
                i++
                continue
            }

            // 5. BlockQuote (> ...)
            if (blockquoteRegex.matches(line)) {
                val quoteLines = mutableListOf<String>()
                while (i < n) {
                    val qm = blockquoteRegex.matchEntire(lines[i]) ?: break
                    quoteLines.add(qm.groupValues[1])
                    i++
                }
                val innerBlocks = parseLines(quoteLines, isStreaming)
                if (innerBlocks.isNotEmpty()) {
                    blocks.add(MarkdownBlock.BlockQuote(innerBlocks))
                }
                continue
            }

            // 6. List Block (unordered & ordered with nested indentation)
            if (matchListLine(line) != null) {
                val rawItems = mutableListOf<RawListItem>()
                while (i < n) {
                    val cur = lines[i]
                    if (cur.isBlank()) {
                        val nextNonBlank = findNextNonBlank(lines, i + 1)
                        if (nextNonBlank == i + 1 && matchListLine(lines[nextNonBlank]) != null) {
                            i = nextNonBlank
                            continue
                        }
                        break
                    }
                    if (hrRegex.matches(cur) ||
                        fenceOpenRegex.matches(cur) ||
                        headingRegex.matches(cur) ||
                        blockquoteRegex.matches(cur) ||
                        isTableStart(lines, i)
                    ) {
                        break
                    }
                    val matched = matchListLine(cur)
                    if (matched != null) {
                        rawItems.add(matched)
                        i++
                    } else if (rawItems.isNotEmpty() && (cur.startsWith(" ") || cur.startsWith("\t"))) {
                        val last = rawItems.last()
                        last.text.append('\n').append(cur.trim())
                        i++
                    } else {
                        break
                    }
                }
                val normalizedItems = normalizeListIndents(rawItems)
                blocks.add(MarkdownBlock.ListBlock(normalizedItems))
                continue
            }

            // 7. Paragraph (merge consecutive plain lines)
            val paraLines = mutableListOf<String>()
            while (i < n) {
                val cur = lines[i]
                if (cur.isBlank() ||
                    fenceOpenRegex.matches(cur) ||
                    headingRegex.matches(cur) ||
                    hrRegex.matches(cur) ||
                    blockquoteRegex.matches(cur) ||
                    isTableStart(lines, i) ||
                    matchListLine(cur) != null
                ) {
                    break
                }
                paraLines.add(cur)
                i++
            }
            if (paraLines.isNotEmpty()) {
                blocks.add(MarkdownBlock.Paragraph(parseInlines(paraLines.joinToString("\n"))))
            } else {
                // Safety fallback: always advance
                i++
            }
        }

        return blocks
    }

    private data class RawListItem(
        val ordered: Boolean,
        val number: Int?,
        val indentSpaces: Int,
        val text: StringBuilder
    )

    private fun matchListLine(line: String): RawListItem? {
        if (hrRegex.matches(line)) return null
        val uMatch = unorderedListRegex.matchEntire(line)
        if (uMatch != null) {
            return RawListItem(
                ordered = false,
                number = null,
                indentSpaces = countIndentSpaces(uMatch.groupValues[1]),
                text = StringBuilder(uMatch.groupValues[3])
            )
        }
        val oMatch = orderedListRegex.matchEntire(line)
        if (oMatch != null) {
            return RawListItem(
                ordered = true,
                number = oMatch.groupValues[2].toIntOrNull() ?: 1,
                indentSpaces = countIndentSpaces(oMatch.groupValues[1]),
                text = StringBuilder(oMatch.groupValues[3])
            )
        }
        return null
    }

    private fun countIndentSpaces(prefix: String): Int {
        var count = 0
        for (ch in prefix) {
            count += if (ch == '\t') 2 else 1
        }
        return count
    }

    private fun normalizeListIndents(rawItems: List<RawListItem>): List<MarkdownListItem> {
        val indentLevels = mutableListOf<Int>()
        return rawItems.map { item ->
            while (indentLevels.isNotEmpty() && item.indentSpaces < indentLevels.last()) {
                indentLevels.removeAt(indentLevels.lastIndex)
            }
            val level = if (indentLevels.isEmpty()) {
                indentLevels.add(item.indentSpaces)
                0
            } else if (item.indentSpaces > indentLevels.last()) {
                indentLevels.add(item.indentSpaces)
                (indentLevels.size - 1).coerceAtMost(4)
            } else {
                (indentLevels.size - 1).coerceAtMost(4)
            }
            MarkdownListItem(
                ordered = item.ordered,
                number = item.number,
                indentLevel = level,
                inlines = parseInlines(item.text.toString())
            )
        }
    }

    private fun findNextNonBlank(lines: List<String>, start: Int): Int {
        for (idx in start until lines.size) {
            if (lines[idx].isNotBlank()) return idx
        }
        return -1
    }

    private fun isClosingFence(line: String, fenceChar: Char, minLen: Int): Boolean {
        val trimmedStart = line.trimStart(' ')
        val leadingSpaces = line.length - trimmedStart.length
        if (leadingSpaces > 3) return false
        val trimmed = trimmedStart.trimEnd()
        if (trimmed.length < minLen) return false
        return trimmed.all { it == fenceChar }
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean {
        if (index + 1 >= lines.size) return false
        val header = lines[index]
        val sep = lines[index + 1]
        if (!containsUnescapedPipe(header) || !containsUnescapedPipe(sep)) return false
        val sepCells = splitTableRow(sep)
        if (sepCells.isEmpty()) return false
        val trimmedSep = sep.trim()
        if (sepCells.size == 1 && !trimmedSep.startsWith("|") && !trimmedSep.endsWith("|")) {
            return false
        }
        return sepCells.all { cell ->
            val t = cell.trim()
            t.isNotEmpty() && tableSepCellRegex.matches(t)
        }
    }

    private fun containsUnescapedPipe(line: String): Boolean {
        var inCode = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (ch == '\\' && i + 1 < line.length) {
                i += 2
                continue
            }
            if (ch == '`') {
                inCode = !inCode
            } else if (ch == '|' && !inCode) {
                return true
            }
            i++
        }
        return false
    }

    private fun splitTableRow(line: String): List<String> {
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var inCode = false
        var i = 0
        val trimmed = line.trim()
        val start = if (trimmed.startsWith("|")) 1 else 0
        val end = if (trimmed.endsWith("|") && trimmed.length > 1 && trimmed[trimmed.length - 2] != '\\') {
            trimmed.length - 1
        } else {
            trimmed.length
        }
        i = start
        while (i < end) {
            val ch = trimmed[i]
            if (ch == '\\' && i + 1 < end && trimmed[i + 1] == '|') {
                current.append('|')
                i += 2
                continue
            }
            if (ch == '`') {
                inCode = !inCode
                current.append(ch)
            } else if (ch == '|' && !inCode) {
                cells.add(current.toString())
                current.setLength(0)
            } else {
                current.append(ch)
            }
            i++
        }
        cells.add(current.toString())
        return cells
    }

    private fun parseAlignment(sepCell: String): TableAlignment {
        val t = sepCell.trim()
        val left = t.startsWith(":")
        val right = t.endsWith(":")
        return when {
            left && right -> TableAlignment.CENTER
            right -> TableAlignment.RIGHT
            else -> TableAlignment.LEFT
        }
    }

    // -----------------------------------------------------------------------
    // Recursive Inline Parser
    // -----------------------------------------------------------------------

    fun parseInlines(text: String): List<MarkdownInline> {
        if (text.isEmpty()) return emptyList()
        val result = mutableListOf<MarkdownInline>()
        val plain = StringBuilder()
        var i = 0
        val len = text.length

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                result.add(MarkdownInline.Text(plain.toString()))
                plain.setLength(0)
            }
        }

        while (i < len) {
            val ch = text[i]

            // 1. Escaped markdown punctuation
            if (ch == '\\' && i + 1 < len && isEscapable(text[i + 1])) {
                plain.append(text[i + 1])
                i += 2
                continue
            }

            // 2. Inline code (`...` or ``...``)
            if (ch == '`') {
                var ticks = 0
                while (i + ticks < len && text[i + ticks] == '`') ticks++
                val closeIdx = findClosingBackticks(text, i + ticks, ticks)
                if (closeIdx != -1) {
                    flushPlain()
                    var inner = text.substring(i + ticks, closeIdx)
                    if (inner.length >= 2 && inner.startsWith(" ") && inner.endsWith(" ") && inner.any { it != ' ' }) {
                        inner = inner.substring(1, inner.length - 1)
                    }
                    result.add(MarkdownInline.InlineCode(inner))
                    i = closeIdx + ticks
                    continue
                } else {
                    plain.append(text.substring(i, i + ticks))
                    i += ticks
                    continue
                }
            }

            // 3. Markdown Link: [label](url)
            if (ch == '[') {
                val parsedLink = tryParseLink(text, i)
                if (parsedLink != null) {
                    flushPlain()
                    result.add(parsedLink.node)
                    i = parsedLink.nextIndex
                    continue
                }
            }

            // 4. Bold + Italic (***...***)
            if (text.startsWith("***", i) && i + 3 < len && !text[i + 3].isWhitespace()) {
                val closeIdx = findClosingDelimiter(text, i + 3, "***", requireWordBoundary = false)
                if (closeIdx != -1 && closeIdx > i + 3) {
                    flushPlain()
                    val inner = text.substring(i + 3, closeIdx)
                    result.add(
                        MarkdownInline.Bold(
                            listOf(MarkdownInline.Italic(parseInlines(inner)))
                        )
                    )
                    i = closeIdx + 3
                    continue
                }
            }

            // 5. Bold (**...** or __...__)
            if (text.startsWith("**", i) && i + 2 < len && !text[i + 2].isWhitespace()) {
                val closeIdx = findClosingDelimiter(text, i + 2, "**", requireWordBoundary = false)
                if (closeIdx != -1 && closeIdx > i + 2) {
                    flushPlain()
                    val inner = text.substring(i + 2, closeIdx)
                    result.add(MarkdownInline.Bold(parseInlines(inner)))
                    i = closeIdx + 2
                    continue
                }
            }
            if (text.startsWith("__", i) &&
                i + 2 < len &&
                !text[i + 2].isWhitespace() &&
                (i == 0 || !text[i - 1].isAsciiWordChar())
            ) {
                val closeIdx = findClosingDelimiter(text, i + 2, "__", requireWordBoundary = true)
                if (closeIdx != -1 && closeIdx > i + 2) {
                    flushPlain()
                    val inner = text.substring(i + 2, closeIdx)
                    result.add(MarkdownInline.Bold(parseInlines(inner)))
                    i = closeIdx + 2
                    continue
                }
            }

            // 6. Strikethrough (~~...~~)
            if (text.startsWith("~~", i) && i + 2 < len && !text[i + 2].isWhitespace()) {
                val closeIdx = findClosingDelimiter(text, i + 2, "~~", requireWordBoundary = false)
                if (closeIdx != -1 && closeIdx > i + 2) {
                    flushPlain()
                    val inner = text.substring(i + 2, closeIdx)
                    result.add(MarkdownInline.Strikethrough(parseInlines(inner)))
                    i = closeIdx + 2
                    continue
                }
            }

            // 7. Italic (*...* or _..._)
            if (ch == '*' && !text.startsWith("**", i) && i + 1 < len && !text[i + 1].isWhitespace()) {
                val closeIdx = findClosingSingleAsterisk(text, i + 1)
                if (closeIdx != -1 && closeIdx > i + 1) {
                    flushPlain()
                    val inner = text.substring(i + 1, closeIdx)
                    result.add(MarkdownInline.Italic(parseInlines(inner)))
                    i = closeIdx + 1
                    continue
                }
            }
            if (ch == '_' &&
                !text.startsWith("__", i) &&
                i + 1 < len &&
                !text[i + 1].isWhitespace() &&
                (i == 0 || !text[i - 1].isAsciiWordChar())
            ) {
                val closeIdx = findClosingDelimiter(text, i + 1, "_", requireWordBoundary = true)
                if (closeIdx != -1 && closeIdx > i + 1) {
                    flushPlain()
                    val inner = text.substring(i + 1, closeIdx)
                    result.add(MarkdownInline.Italic(parseInlines(inner)))
                    i = closeIdx + 1
                    continue
                }
            }

            // 8. Bare https:// or http:// auto-link
            if ((text.startsWith("https://", i) || text.startsWith("http://", i)) &&
                (i == 0 || !text[i - 1].isAsciiWordChar())
            ) {
                val end = scanBareUrlEnd(text, i)
                val url = text.substring(i, end)
                if (url.length > 8) {
                    flushPlain()
                    result.add(MarkdownInline.Link(listOf(MarkdownInline.Text(url)), url))
                    i = end
                    continue
                }
            }

            plain.append(ch)
            i++
        }

        flushPlain()
        return result
    }

    private data class LinkParseResult(
        val node: MarkdownInline.Link,
        val nextIndex: Int
    )

    private fun tryParseLink(text: String, start: Int): LinkParseResult? {
        val len = text.length
        var i = start + 1
        var bracketDepth = 1
        while (i < len && bracketDepth > 0) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < len) {
                i += 2
                continue
            }
            if (ch == '`') {
                var ticks = 0
                while (i + ticks < len && text[i + ticks] == '`') ticks++
                val closeTick = findClosingBackticks(text, i + ticks, ticks)
                if (closeTick != -1) {
                    i = closeTick + ticks
                    continue
                }
            }
            if (ch == '[') bracketDepth++
            else if (ch == ']') bracketDepth--
            i++
        }
        if (bracketDepth != 0) return null
        val closeBracket = i - 1
        if (closeBracket + 1 >= len || text[closeBracket + 1] != '(') return null

        var urlPos = closeBracket + 2
        var parenDepth = 1
        while (urlPos < len && parenDepth > 0) {
            val ch = text[urlPos]
            if (ch == '\\' && urlPos + 1 < len) {
                urlPos += 2
                continue
            }
            if (ch == '(') parenDepth++
            else if (ch == ')') parenDepth--
            urlPos++
        }
        if (parenDepth != 0) return null
        val closeParen = urlPos - 1
        val rawLabel = text.substring(start + 1, closeBracket)
        val rawUrl = text.substring(closeBracket + 2, closeParen).trim()
        if (rawUrl.isEmpty()) return null

        val displayLabel = simplifyLinkLabel(rawLabel, rawUrl)
        val labelInlines = if (displayLabel == rawLabel) {
            parseInlines(rawLabel)
        } else {
            listOf(MarkdownInline.Text(displayLabel))
        }
        return LinkParseResult(
            node = MarkdownInline.Link(label = labelInlines, url = rawUrl),
            nextIndex = closeParen + 1
        )
    }

    /**
     * Simplifies noisy `file:///C:/Users/.../ChatScreen.kt#L10-L20` labels to clean
     * basenames (`ChatScreen.kt#L10-L20`) while keeping concise human labels untouched.
     */
    fun simplifyLinkLabel(rawLabel: String, url: String): String {
        val trimmedLabel = rawLabel.trim()
        val isFileUrl = url.startsWith("file://", ignoreCase = true)
        if (!isFileUrl) {
            return if (trimmedLabel.isNotEmpty()) rawLabel else url
        }

        val labelLooksNoisy = trimmedLabel.isEmpty() ||
            trimmedLabel.startsWith("file://", ignoreCase = true) ||
            trimmedLabel.contains('/') ||
            trimmedLabel.contains('\\')
        if (!labelLooksNoisy) return rawLabel

        val source = if (trimmedLabel.contains('/') || trimmedLabel.contains('\\')) trimmedLabel else url
        val anchorIdx = source.indexOf('#')
        val pathPart = if (anchorIdx >= 0) source.substring(0, anchorIdx) else source
        val anchorPart = if (anchorIdx >= 0) source.substring(anchorIdx) else ""
        val cleaned = pathPart
            .removePrefix("file:///")
            .removePrefix("file://")
            .trimEnd('/', '\\')
        val decoded = runCatching { URLDecoder.decode(cleaned, "UTF-8") }.getOrDefault(cleaned)
        val lastSep = maxOf(decoded.lastIndexOf('/'), decoded.lastIndexOf('\\'))
        val basename = if (lastSep >= 0) decoded.substring(lastSep + 1) else decoded
        return if (basename.isNotBlank()) "$basename$anchorPart" else trimmedLabel.ifEmpty { url }
    }

    /**
     * Extracts a clean local path for copy-to-clipboard when tapping a `file:///` link.
     */
    fun cleanUrlForCopy(url: String): String {
        if (!url.startsWith("file://", ignoreCase = true)) return url
        val withoutScheme = url.removePrefix("file:///").removePrefix("file://")
        return runCatching { URLDecoder.decode(withoutScheme, "UTF-8") }.getOrDefault(withoutScheme)
    }

    private fun findClosingBackticks(text: String, start: Int, count: Int): Int {
        var i = start
        val len = text.length
        while (i < len) {
            if (text[i] == '`') {
                var run = 0
                while (i + run < len && text[i + run] == '`') run++
                if (run == count) return i
                i += run
            } else {
                i++
            }
        }
        return -1
    }

    private fun findClosingDelimiter(
        text: String,
        start: Int,
        delimiter: String,
        requireWordBoundary: Boolean
    ): Int {
        var i = start
        val len = text.length
        val dLen = delimiter.length
        while (i <= len - dLen) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < len) {
                i += 2
                continue
            }
            if (ch == '`') {
                var ticks = 0
                while (i + ticks < len && text[i + ticks] == '`') ticks++
                val closeTick = findClosingBackticks(text, i + ticks, ticks)
                if (closeTick != -1) {
                    i = closeTick + ticks
                    continue
                }
            }
            if (text.startsWith(delimiter, i)) {
                val prevNonSpace = i > start && !text[i - 1].isWhitespace()
                val rightOk = !requireWordBoundary ||
                    (i + dLen == len || !text[i + dLen].isAsciiWordChar())
                if (prevNonSpace && rightOk) {
                    return i
                }
            }
            i++
        }
        return -1
    }

    private fun findClosingSingleAsterisk(text: String, start: Int): Int {
        var i = start
        val len = text.length
        while (i < len) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < len) {
                i += 2
                continue
            }
            if (ch == '`') {
                var ticks = 0
                while (i + ticks < len && text[i + ticks] == '`') ticks++
                val closeTick = findClosingBackticks(text, i + ticks, ticks)
                if (closeTick != -1) {
                    i = closeTick + ticks
                    continue
                }
            }
            if (text.startsWith("**", i)) {
                // Skip nested bold span cleanly
                val nestedClose = findClosingDelimiter(text, i + 2, "**", requireWordBoundary = false)
                if (nestedClose != -1) {
                    i = nestedClose + 2
                    continue
                }
                i += 2
                continue
            }
            if (ch == '*' && i > start && !text[i - 1].isWhitespace()) {
                return i
            }
            i++
        }
        return -1
    }

    private fun scanBareUrlEnd(text: String, start: Int): Int {
        var i = start
        val len = text.length
        var openParens = 0
        while (i < len) {
            val ch = text[i]
            if (ch.isWhitespace() || ch.code > 127 || ch in "<>\"'`") break
            if (ch == '(') openParens++
            else if (ch == ')') {
                if (openParens == 0) break
                openParens--
            }
            i++
        }
        while (i > start && text[i - 1] in ".,;:!?]") {
            i--
        }
        return i
    }

    private fun isEscapable(ch: Char): Boolean = ch in "\\`*_{}[]()#+-.!~|>"

    private fun Char.isAsciiWordChar(): Boolean =
        (this in 'a'..'z') || (this in 'A'..'Z') || (this in '0'..'9')

    fun plainText(inlines: List<MarkdownInline>): String = buildString {
        for (node in inlines) {
            when (node) {
                is MarkdownInline.Text -> append(node.text)
                is MarkdownInline.InlineCode -> append(node.code)
                is MarkdownInline.Bold -> append(plainText(node.children))
                is MarkdownInline.Italic -> append(plainText(node.children))
                is MarkdownInline.Strikethrough -> append(plainText(node.children))
                is MarkdownInline.Link -> append(plainText(node.label))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Native Jetpack Compose Markdown Renderer
// ---------------------------------------------------------------------------

private val ReaderSlate = Color(0xFF0F172A)
private val ReaderQuoteText = Color(0xFF334155)
private val InlineCodeBg = Color(0xFFEEF2F8)
private val InlineCodeFg = Color(0xFF2850B8)
private val BlockquoteBg = Color(0xFFF6F8FC)
private val CodeSurfaceBg = Color(0xFF161B26)
private val CodeHeaderBg = Color(0xFF1E2534)
private val CodeSurfaceBorder = Color(0xFF263042)
private val CodeTextPrimary = Color(0xFFE6EDF3)
private val CodeTextMuted = Color(0xFF94A3B8)
private val CodeCopiedGreen = Color(0xFF34D399)
private val TableStripeBg = Color(0xFFFAFBFD)

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    fontScale: Float = 1.0f,
    isStreaming: Boolean = false,
    baseTextColor: Color = ReaderSlate,
    onCopyCode: ((String) -> Unit)? = null,
    onLinkClick: ((label: String, url: String) -> Unit)? = null
) {
    val blocks = remember(markdown, isStreaming) {
        MarkdownParser.parse(markdown, isStreaming)
    }
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current

    val effectiveLinkHandler: (String, String) -> Unit = remember(onLinkClick, uriHandler, clipboard) {
        { label, url ->
            if (onLinkClick != null) {
                onLinkClick(label, url)
            } else if (url.startsWith("https://", ignoreCase = true) ||
                url.startsWith("http://", ignoreCase = true)
            ) {
                runCatching { uriHandler.openUri(url) }
            } else {
                clipboard.setText(AnnotatedString(MarkdownParser.cleanUrlForCopy(url)))
            }
        }
    }

    val effectiveCopyCode: (String) -> Unit = remember(onCopyCode, clipboard) {
        { code ->
            clipboard.setText(AnnotatedString(code))
            onCopyCode?.invoke(code)
        }
    }

    if (blocks.isEmpty()) {
        if (isStreaming) {
            Text(
                text = "▍",
                color = AgyPrimary,
                fontSize = (15f * fontScale).sp,
                modifier = modifier
            )
        }
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEachIndexed { index, block ->
            val isLastBlock = index == blocks.lastIndex
            RenderMarkdownBlock(
                block = block,
                fontScale = fontScale,
                baseTextColor = baseTextColor,
                showStreamingCursor = isStreaming && isLastBlock,
                onCopyCode = effectiveCopyCode,
                onLinkClick = effectiveLinkHandler
            )
        }
    }
}

@Composable
private fun RenderMarkdownBlock(
    block: MarkdownBlock,
    fontScale: Float,
    baseTextColor: Color,
    showStreamingCursor: Boolean,
    onCopyCode: (String) -> Unit,
    onLinkClick: (label: String, url: String) -> Unit
) {
    val bodySizeSp = 15f * fontScale
    val bodyLineHeightSp = bodySizeSp * 1.55f

    when (block) {
        is MarkdownBlock.Heading -> {
            val (sizeSp, topPad, bottomPad, weight) = when (block.level) {
                1 -> HeadingSpec(20f * fontScale, 6.dp, 2.dp, FontWeight.Bold)
                2 -> HeadingSpec(18f * fontScale, 5.dp, 2.dp, FontWeight.Bold)
                3 -> HeadingSpec(16.5f * fontScale, 4.dp, 1.dp, FontWeight.Bold)
                else -> HeadingSpec(15.2f * fontScale, 3.dp, 1.dp, FontWeight.SemiBold)
            }
            val annotated = buildInlineAnnotatedString(
                inlines = block.inlines,
                fontScale = fontScale,
                appendCursor = showStreamingCursor,
                onLinkClick = onLinkClick
            )
            Column(modifier = Modifier.padding(top = topPad, bottom = bottomPad)) {
                Text(
                    text = annotated,
                    style = TextStyle(
                        fontSize = sizeSp.sp,
                        lineHeight = (sizeSp * 1.38f).sp,
                        fontWeight = weight,
                        color = ReaderSlate,
                        letterSpacing = (-0.15).sp
                    )
                )
                if (block.level == 1) {
                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(thickness = 1.dp, color = AgyBorder)
                }
            }
        }

        is MarkdownBlock.Paragraph -> {
            val annotated = buildInlineAnnotatedString(
                inlines = block.inlines,
                fontScale = fontScale,
                appendCursor = showStreamingCursor,
                onLinkClick = onLinkClick
            )
            Text(
                text = annotated,
                style = TextStyle(
                    fontSize = bodySizeSp.sp,
                    lineHeight = bodyLineHeightSp.sp,
                    color = baseTextColor
                )
            )
        }

        is MarkdownBlock.ListBlock -> {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                block.items.forEachIndexed { idx, item ->
                    val isLastItem = idx == block.items.lastIndex
                    val indentDp = (item.indentLevel * 16).dp
                    val bullet = if (item.ordered) {
                        "${item.number ?: (idx + 1)}."
                    } else {
                        when (item.indentLevel) {
                            0 -> "•"
                            1 -> "◦"
                            else -> "▪"
                        }
                    }
                    val markerColor = if (item.ordered) {
                        AgyTextSecondary
                    } else if (item.indentLevel == 0) {
                        AgyPrimary
                    } else {
                        Color(0xFF64748B)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = indentDp),
                        verticalAlignment = Alignment.Top
                    ) {
                        DisableSelection {
                            Text(
                                text = bullet,
                                style = TextStyle(
                                    fontSize = bodySizeSp.sp,
                                    lineHeight = bodyLineHeightSp.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = markerColor
                                ),
                                modifier = Modifier
                                    .widthIn(min = if (item.ordered) 22.dp else 16.dp)
                                    .padding(end = 6.dp)
                            )
                        }
                        val annotated = buildInlineAnnotatedString(
                            inlines = item.inlines,
                            fontScale = fontScale,
                            appendCursor = showStreamingCursor && isLastItem,
                            onLinkClick = onLinkClick
                        )
                        Text(
                            text = annotated,
                            style = TextStyle(
                                fontSize = bodySizeSp.sp,
                                lineHeight = bodyLineHeightSp.sp,
                                color = baseTextColor
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        is MarkdownBlock.BlockQuote -> {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BlockquoteBg,
                border = BorderStroke(1.dp, AgyBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.5.dp)
                            .fillMaxHeight()
                            .background(AgyPrimary)
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        block.blocks.forEachIndexed { idx, inner ->
                            RenderMarkdownBlock(
                                block = inner,
                                fontScale = fontScale,
                                baseTextColor = ReaderQuoteText,
                                showStreamingCursor = showStreamingCursor && idx == block.blocks.lastIndex,
                                onCopyCode = onCopyCode,
                                onLinkClick = onLinkClick
                            )
                        }
                    }
                }
            }
        }

        is MarkdownBlock.CodeBlock -> {
            FencedCodeBlockView(
                block = block,
                fontScale = fontScale,
                isStreaming = showStreamingCursor && !block.isClosed,
                onCopy = { onCopyCode(block.code) }
            )
        }

        is MarkdownBlock.Table -> {
            MarkdownTableView(
                table = block,
                fontScale = fontScale,
                onLinkClick = onLinkClick
            )
        }

        MarkdownBlock.HorizontalRule -> {
            HorizontalDivider(
                thickness = 1.dp,
                color = AgyBorder,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }
    }
}

private data class HeadingSpec(
    val sizeSp: Float,
    val topPad: Dp,
    val bottomPad: Dp,
    val weight: FontWeight
)

@Composable
private fun FencedCodeBlockView(
    block: MarkdownBlock.CodeBlock,
    fontScale: Float,
    isStreaming: Boolean,
    onCopy: () -> Unit
) {
    var copied by remember(block.code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CodeSurfaceBg,
        border = BorderStroke(1.dp, CodeSurfaceBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Code block top bar: language tag + one-tap copy button
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CodeHeaderBg)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = block.language.ifBlank { "code" },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = CodeTextMuted
                        )
                        if (isStreaming) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "生成中…",
                                fontSize = 12.sp,
                                color = AgyPrimary
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            onCopy()
                            copied = true
                        },
                        shape = CircleShape,
                        color = Color(0xFF283247)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制代码",
                                tint = if (copied) CodeCopiedGreen else CodeTextPrimary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (copied) "已复制" else "复制",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (copied) CodeCopiedGreen else CodeTextPrimary
                            )
                        }
                    }
                }
            }

            // Horizontally scrollable monospace code body (never wraps awkwardly)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                Text(
                    text = if (isStreaming) "${block.code} ▍" else block.code,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = (12.5f * fontScale).sp,
                        lineHeight = (19f * fontScale).sp,
                        color = CodeTextPrimary
                    ),
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableView(
    table: MarkdownBlock.Table,
    fontScale: Float,
    onLinkClick: (label: String, url: String) -> Unit
) {
    val colCount = table.headers.size
    if (colCount == 0) return

    val colWidths = remember(table, fontScale) {
        List(colCount) { colIdx ->
            var maxUnits = visualUnits(MarkdownParser.plainText(table.headers[colIdx]))
            for (row in table.rows) {
                val cellUnits = visualUnits(MarkdownParser.plainText(row.getOrNull(colIdx).orEmpty()))
                if (cellUnits > maxUnits) maxUnits = cellUnits
            }
            val rawDp = (ceil(maxUnits * 8.2f) + 28f) * fontScale
            rawDp.coerceIn(82f * fontScale, 240f * fontScale).dp
        }
    }

    val cellFontSize = (13.5f * fontScale).sp
    val cellLineHeight = (20f * fontScale).sp
    val totalTableWidth = colWidths.fold(0.dp) { acc, w -> acc + w } + ((colCount - 1).coerceAtLeast(0)).dp

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AgyCardBg,
        border = BorderStroke(1.dp, AgyBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            Column(modifier = Modifier.width(totalTableWidth)) {
                // Header row
                Row(
                    modifier = Modifier
                        .width(totalTableWidth)
                        .background(AgyCanvas)
                        .height(IntrinsicSize.Min)
                ) {
                    table.headers.forEachIndexed { colIdx, cellInlines ->
                        val align = table.alignments.getOrNull(colIdx) ?: TableAlignment.LEFT
                        val annotated = buildInlineAnnotatedString(
                            inlines = cellInlines,
                            fontScale = fontScale * 0.92f,
                            appendCursor = false,
                            onLinkClick = onLinkClick
                        )
                        Box(
                            modifier = Modifier
                                .width(colWidths[colIdx])
                                .fillMaxHeight()
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            contentAlignment = alignmentToBoxAlignment(align)
                        ) {
                            Text(
                                text = annotated,
                                style = TextStyle(
                                    fontSize = cellFontSize,
                                    lineHeight = cellLineHeight,
                                    fontWeight = FontWeight.Bold,
                                    color = ReaderSlate,
                                    textAlign = alignmentToTextAlign(align)
                                )
                            )
                        }
                        if (colIdx < colCount - 1) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(AgyBorder)
                            )
                        }
                    }
                }

                // Data rows
                table.rows.forEachIndexed { rowIdx, rowCells ->
                    HorizontalDivider(
                        modifier = Modifier.width(totalTableWidth),
                        thickness = 1.dp,
                        color = AgyBorder
                    )
                    val rowBg = if (rowIdx % 2 == 1) TableStripeBg else AgyCardBg
                    Row(
                        modifier = Modifier
                            .width(totalTableWidth)
                            .background(rowBg)
                            .height(IntrinsicSize.Min)
                    ) {
                        for (colIdx in 0 until colCount) {
                            val align = table.alignments.getOrNull(colIdx) ?: TableAlignment.LEFT
                            val cellInlines = rowCells.getOrNull(colIdx).orEmpty()
                            val annotated = buildInlineAnnotatedString(
                                inlines = cellInlines,
                                fontScale = fontScale * 0.92f,
                                appendCursor = false,
                                onLinkClick = onLinkClick
                            )
                            Box(
                                modifier = Modifier
                                    .width(colWidths[colIdx])
                                    .fillMaxHeight()
                                    .padding(horizontal = 11.dp, vertical = 8.dp),
                                contentAlignment = alignmentToBoxAlignment(align)
                            ) {
                                Text(
                                    text = annotated,
                                    style = TextStyle(
                                        fontSize = cellFontSize,
                                        lineHeight = cellLineHeight,
                                        color = ReaderSlate,
                                        textAlign = alignmentToTextAlign(align)
                                    )
                                )
                            }
                            if (colIdx < colCount - 1) {
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .fillMaxHeight()
                                        .background(AgyBorder)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun visualUnits(text: String): Float {
    var units = 0f
    for (ch in text) {
        units += if (ch.code > 127) 1.75f else 1.0f
    }
    return units
}

private fun alignmentToBoxAlignment(align: TableAlignment): Alignment = when (align) {
    TableAlignment.LEFT -> Alignment.CenterStart
    TableAlignment.CENTER -> Alignment.Center
    TableAlignment.RIGHT -> Alignment.CenterEnd
}

private fun alignmentToTextAlign(align: TableAlignment): TextAlign = when (align) {
    TableAlignment.LEFT -> TextAlign.Start
    TableAlignment.CENTER -> TextAlign.Center
    TableAlignment.RIGHT -> TextAlign.End
}

private fun buildInlineAnnotatedString(
    inlines: List<MarkdownInline>,
    fontScale: Float,
    appendCursor: Boolean,
    onLinkClick: (label: String, url: String) -> Unit
): AnnotatedString = buildAnnotatedString {
    appendInlines(inlines, fontScale, onLinkClick)
    if (appendCursor) {
        withStyle(SpanStyle(color = AgyPrimary, fontWeight = FontWeight.Bold)) {
            append(" ▍")
        }
    }
}

private fun AnnotatedString.Builder.appendInlines(
    inlines: List<MarkdownInline>,
    fontScale: Float,
    onLinkClick: (label: String, url: String) -> Unit
) {
    for (node in inlines) {
        when (node) {
            is MarkdownInline.Text -> append(node.text)

            is MarkdownInline.Bold -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = ReaderSlate)) {
                    appendInlines(node.children, fontScale, onLinkClick)
                }
            }

            is MarkdownInline.Italic -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlines(node.children, fontScale, onLinkClick)
                }
            }

            is MarkdownInline.Strikethrough -> {
                withStyle(
                    SpanStyle(
                        textDecoration = TextDecoration.LineThrough,
                        color = AgyTextSecondary
                    )
                ) {
                    appendInlines(node.children, fontScale, onLinkClick)
                }
            }

            is MarkdownInline.InlineCode -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = (13.4f * fontScale).sp,
                        color = InlineCodeFg,
                        background = InlineCodeBg
                    )
                ) {
                    append(node.code)
                }
            }

            is MarkdownInline.Link -> {
                val labelText = MarkdownParser.plainText(node.label).ifBlank { node.url }
                withLink(
                    LinkAnnotation.Clickable(
                        tag = node.url,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = AgyPrimary,
                                textDecoration = TextDecoration.Underline,
                                fontWeight = FontWeight.Medium
                            )
                        ),
                        linkInteractionListener = {
                            onLinkClick(labelText, node.url)
                        }
                    )
                ) {
                    appendInlines(node.label, fontScale, onLinkClick)
                }
            }
        }
    }
}
