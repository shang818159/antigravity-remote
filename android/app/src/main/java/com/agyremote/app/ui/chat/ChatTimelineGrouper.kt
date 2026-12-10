package com.agyremote.app.ui.chat

import com.agyremote.app.data.dto.BlockType
import com.agyremote.app.data.repository.ChatTimelineItem
import com.agyremote.app.data.repository.ErrorBannerItem
import com.agyremote.app.data.repository.StreamBlockItem
import com.agyremote.app.data.repository.ToolCallItem
import com.agyremote.app.data.repository.UserMessageItem
import java.util.Locale

sealed interface ChatDisplayEntry {
    val stableKey: String

    data class UserMessage(val item: UserMessageItem) : ChatDisplayEntry {
        override val stableKey: String get() = item.stableId
    }

    data class AssistantText(val item: StreamBlockItem) : ChatDisplayEntry {
        override val stableKey: String get() = item.stableId
    }

    data class ExecutionGroup(
        val groupKey: String,
        val steps: List<ChatTimelineItem>
    ) : ChatDisplayEntry {
        override val stableKey: String get() = groupKey
    }

    data class ErrorBanner(val item: ErrorBannerItem) : ChatDisplayEntry {
        override val stableKey: String get() = item.stableId
    }
}

enum class ExecutionStepKind {
    THOUGHT,
    COMMAND,
    FILE_READ,
    FILE_EDIT,
    SEARCH,
    TOOL
}

data class ExecutionGroupSummary(
    val headline: String,
    val detail: String?,
    val isRunning: Boolean,
    val hasError: Boolean,
    val stepCount: Int
)

/**
 * Pure Kotlin helper that groups consecutive thinking & tool-call timeline items into a single
 * Cursor-style collapsible execution group while preserving stable LazyColumn keys across
 * streaming appends.
 */
object ChatTimelineGrouper {

    private val pathKeys = listOf(
        "TargetFile",
        "AbsolutePath",
        "DirectoryPath",
        "SearchPath",
        "file_path",
        "filePath",
        "Path",
        "path",
        "file"
    )
    private val commandKeys = listOf("CommandLine", "command", "cmd")
    private val queryKeys = listOf("Query", "query", "pattern", "Url", "url")

    private val whitespaceRegex = Regex("\\s+")

    fun group(items: List<ChatTimelineItem>): List<ChatDisplayEntry> {
        if (items.isEmpty()) return emptyList()
        val entries = mutableListOf<ChatDisplayEntry>()
        val executionBuffer = mutableListOf<ChatTimelineItem>()

        fun flushExecutionBuffer() {
            if (executionBuffer.isNotEmpty()) {
                val snapshot = executionBuffer.toList()
                entries.add(
                    ChatDisplayEntry.ExecutionGroup(
                        groupKey = "exec:${snapshot.first().stableId}",
                        steps = snapshot
                    )
                )
                executionBuffer.clear()
            }
        }

        for (item in items) {
            when (item) {
                is StreamBlockItem -> {
                    if (item.type == BlockType.THOUGHT) {
                        executionBuffer.add(item)
                    } else {
                        flushExecutionBuffer()
                        entries.add(ChatDisplayEntry.AssistantText(item))
                    }
                }

                is ToolCallItem -> executionBuffer.add(item)

                is UserMessageItem -> {
                    flushExecutionBuffer()
                    entries.add(ChatDisplayEntry.UserMessage(item))
                }

                is ErrorBannerItem -> {
                    flushExecutionBuffer()
                    entries.add(ChatDisplayEntry.ErrorBanner(item))
                }
            }
        }

        flushExecutionBuffer()
        return entries
    }

    fun summarizeGroup(steps: List<ChatTimelineItem>): ExecutionGroupSummary {
        if (steps.isEmpty()) {
            return ExecutionGroupSummary(
                headline = "执行步骤",
                detail = null,
                isRunning = false,
                hasError = false,
                stepCount = 0
            )
        }

        val toolItems = steps.filterIsInstance<ToolCallItem>()
        val thoughtItems = steps.filterIsInstance<StreamBlockItem>()
        val runningTool = toolItems.lastOrNull { it.status == "running" }
        val runningThought = thoughtItems.lastOrNull { it.isStreaming }
        val errorCount = toolItems.count { it.status != "ok" && it.status != "running" }
        val hasError = errorCount > 0

        return when {
            runningTool != null -> ExecutionGroupSummary(
                headline = "正在执行 ${runningTool.tool}",
                detail = extractToolHint(runningTool.tool, runningTool.argsPreview),
                isRunning = true,
                hasError = hasError,
                stepCount = steps.size
            )

            runningThought != null -> ExecutionGroupSummary(
                headline = "正在思考...",
                detail = if (toolItems.isNotEmpty()) "已完成 ${toolItems.size} 次操作" else null,
                isRunning = true,
                hasError = hasError,
                stepCount = steps.size
            )

            steps.size == 1 && thoughtItems.size == 1 -> {
                val t = thoughtItems[0]
                ExecutionGroupSummary(
                    headline = "思考过程 · ${t.offset} 字",
                    detail = null,
                    isRunning = false,
                    hasError = false,
                    stepCount = 1
                )
            }

            steps.size == 1 && toolItems.size == 1 -> {
                val tc = toolItems[0]
                val hint = extractToolHint(tc.tool, tc.argsPreview)
                val statusDetail = when (tc.status) {
                    "denied" -> "已拒绝"
                    "error" -> "执行异常"
                    else -> null
                }
                val combinedDetail = listOfNotNull(hint, statusDetail).joinToString(" · ").ifBlank { null }
                ExecutionGroupSummary(
                    headline = tc.tool,
                    detail = combinedDetail,
                    isRunning = false,
                    hasError = hasError,
                    stepCount = 1
                )
            }

            else -> {
                val parts = mutableListOf<String>()
                if (thoughtItems.isNotEmpty()) {
                    parts.add(if (thoughtItems.size == 1) "思考" else "${thoughtItems.size} 次思考")
                }
                if (toolItems.isNotEmpty()) {
                    parts.add("${toolItems.size} 次工具调用")
                }
                if (errorCount > 0) {
                    parts.add("$errorCount 项异常")
                }
                ExecutionGroupSummary(
                    headline = "已完成 ${steps.size} 个步骤",
                    detail = parts.joinToString(" · ").ifBlank { null },
                    isRunning = false,
                    hasError = hasError,
                    stepCount = steps.size
                )
            }
        }
    }

    fun classifyTool(toolName: String): ExecutionStepKind {
        val lower = toolName.lowercase(Locale.ROOT)
        return when {
            lower.contains("command") ||
                lower.contains("shell") ||
                lower.contains("bash") ||
                lower.contains("terminal") ||
                lower.contains("exec") ||
                lower.contains("run_") -> ExecutionStepKind.COMMAND

            lower.contains("write") ||
                lower.contains("edit") ||
                lower.contains("replace") ||
                lower.contains("patch") ||
                lower.contains("multi_replace") ||
                lower.contains("delete") ||
                lower.contains("create") -> ExecutionStepKind.FILE_EDIT

            lower.contains("grep") ||
                lower.contains("search") ||
                lower.contains("find") ||
                lower.contains("glob") ||
                lower.contains("web") -> ExecutionStepKind.SEARCH

            lower.contains("read") ||
                lower.contains("view") ||
                lower.contains("open") ||
                lower.contains("list") ||
                lower.contains("cat") ||
                lower.contains("outline") ||
                lower.contains("status") ||
                lower.contains("diff") -> ExecutionStepKind.FILE_READ

            else -> ExecutionStepKind.TOOL
        }
    }

    /**
     * Extracts a compact single-line hint (basename, command snippet, or search query) from tool
     * `argsPreview` safely even when truncated or partially malformed.
     */
    fun extractToolHint(toolName: String, argsPreview: String): String? {
        val raw = argsPreview.trim()
        if (raw.isEmpty()) return null

        val kind = classifyTool(toolName)
        val extracted = when (kind) {
            ExecutionStepKind.COMMAND ->
                extractJsonField(raw, commandKeys)
                    ?: extractJsonField(raw, pathKeys)?.let { shortenPathToBasename(it) }

            ExecutionStepKind.SEARCH ->
                extractJsonField(raw, queryKeys)
                    ?: extractJsonField(raw, pathKeys)?.let { shortenPathToBasename(it) }

            ExecutionStepKind.FILE_READ,
            ExecutionStepKind.FILE_EDIT ->
                extractJsonField(raw, pathKeys)?.let { shortenPathToBasename(it) }
                    ?: extractJsonField(raw, queryKeys)

            ExecutionStepKind.TOOL,
            ExecutionStepKind.THOUGHT ->
                extractJsonField(raw, pathKeys)?.let { shortenPathToBasename(it) }
                    ?: extractJsonField(raw, commandKeys)
                    ?: extractJsonField(raw, queryKeys)
        }

        val candidate = extracted ?: if (!raw.startsWith("{") && !raw.startsWith("[")) {
            raw
        } else {
            null
        }

        val sanitized = candidate
            ?.replace(whitespaceRegex, " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        return if (sanitized.length > 40) {
            sanitized.take(39).trimEnd() + "…"
        } else {
            sanitized
        }
    }

    private fun extractJsonField(jsonLike: String, keys: List<String>): String? {
        for (key in keys) {
            val regex = Regex(
                """"${Regex.escape(key)}"\s*:\s*"((?:[^"\\]|\\.)*)(?:"|$)""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            val match = regex.find(jsonLike)
            if (match != null) {
                val decoded = unescapeBasicJson(match.groupValues[1]).trim()
                if (decoded.isNotEmpty()) return decoded
            }
        }
        return null
    }

    private fun unescapeBasicJson(value: String): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    '\\', '"', '/' -> sb.append(next)
                    'n', 'r', 't' -> sb.append(' ')
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun shortenPathToBasename(rawPath: String): String {
        val trimmed = rawPath.trim().trimEnd('/', '\\')
        if (trimmed.isEmpty()) return ""
        val lastSep = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        return if (lastSep in 0 until trimmed.lastIndex) {
            trimmed.substring(lastSep + 1)
        } else {
            trimmed
        }
    }
}
