package com.agyremote.app.ui.chat

import com.agyremote.app.data.dto.BlockType
import com.agyremote.app.data.repository.ErrorBannerItem
import com.agyremote.app.data.repository.StreamBlockItem
import com.agyremote.app.data.repository.ToolCallItem
import com.agyremote.app.data.repository.UserMessageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTimelineGrouperTest {

    @Test
    fun `groups consecutive thought and tool calls while splitting around user, text, and errors`() {
        val items = listOf(
            UserMessageItem(stableId = "u1", clientMsgId = "c1", text = "帮我改一下页面"),
            StreamBlockItem(blockId = "t1", type = BlockType.THOUGHT, content = "先看文件", offset = 4, isStreaming = false),
            ToolCallItem(callId = "tc1", tool = "read_file", argsPreview = """{"Path": "C:\\repo\\ChatScreen.kt"}""", status = "ok"),
            ToolCallItem(callId = "tc2", tool = "grep_search", argsPreview = """{"Query": "UserMessageBubble"}""", status = "ok"),
            StreamBlockItem(blockId = "txt1", type = BlockType.TEXT, content = "已经读完代码了", offset = 7, isStreaming = false),
            ToolCallItem(callId = "tc3", tool = "run_command", argsPreview = """{"CommandLine": "./gradlew test"}""", status = "ok"),
            ErrorBannerItem(stableId = "err1", code = "TIMEOUT", message = "超时"),
            StreamBlockItem(blockId = "t2", type = BlockType.THOUGHT, content = "重试一下", offset = 4, isStreaming = false)
        )

        val grouped = ChatTimelineGrouper.group(items)
        assertEquals(6, grouped.size)

        assertTrue(grouped[0] is ChatDisplayEntry.UserMessage)

        val exec1 = grouped[1] as ChatDisplayEntry.ExecutionGroup
        assertEquals("exec:blk:t1", exec1.stableKey)
        assertEquals(3, exec1.steps.size)

        assertTrue(grouped[2] is ChatDisplayEntry.AssistantText)

        val exec2 = grouped[3] as ChatDisplayEntry.ExecutionGroup
        assertEquals("exec:tool:tc3", exec2.stableKey)
        assertEquals(1, exec2.steps.size)

        assertTrue(grouped[4] is ChatDisplayEntry.ErrorBanner)

        val exec3 = grouped[5] as ChatDisplayEntry.ExecutionGroup
        assertEquals("exec:blk:t2", exec3.stableKey)
        assertEquals(1, exec3.steps.size)
    }

    @Test
    fun `groupKey stays stable as new steps append to an active execution group`() {
        val step1 = StreamBlockItem(
            blockId = "b_first",
            type = BlockType.THOUGHT,
            content = "思考中",
            offset = 3,
            isStreaming = true
        )
        val initial = ChatTimelineGrouper.group(listOf(step1))
        val firstKey = initial.single().stableKey

        val step2 = ToolCallItem(
            callId = "c_next",
            tool = "read_file",
            argsPreview = """{"path": "/tmp/a.kt"}""",
            status = "running"
        )
        val updated = ChatTimelineGrouper.group(listOf(step1.copy(isStreaming = false), step2))
        assertEquals(1, updated.size)
        assertEquals(firstKey, updated.single().stableKey)
        assertEquals(2, (updated.single() as ChatDisplayEntry.ExecutionGroup).steps.size)
    }

    @Test
    fun `summarizeGroup handles running, single, multi-step, and error states`() {
        val runningToolSummary = ChatTimelineGrouper.summarizeGroup(
            listOf(
                StreamBlockItem("t1", BlockType.THOUGHT, "plan", 4, isStreaming = false),
                ToolCallItem("tc1", "run_command", """{"CommandLine": "pytest -q"}""", status = "running")
            )
        )
        assertTrue(runningToolSummary.isRunning)
        assertEquals("正在执行 run_command", runningToolSummary.headline)
        assertEquals("pytest -q", runningToolSummary.detail)

        val runningThoughtSummary = ChatTimelineGrouper.summarizeGroup(
            listOf(
                ToolCallItem("tc1", "read_file", """{"path":"a.kt"}""", status = "ok"),
                StreamBlockItem("t1", BlockType.THOUGHT, "继续想", 3, isStreaming = true)
            )
        )
        assertTrue(runningThoughtSummary.isRunning)
        assertEquals("正在思考...", runningThoughtSummary.headline)
        assertEquals("已完成 1 次操作", runningThoughtSummary.detail)

        val singleThoughtSummary = ChatTimelineGrouper.summarizeGroup(
            listOf(StreamBlockItem("t1", BlockType.THOUGHT, "abcdef", 42, isStreaming = false))
        )
        assertFalse(singleThoughtSummary.isRunning)
        assertEquals("思考过程 · 42 字", singleThoughtSummary.headline)
        assertNull(singleThoughtSummary.detail)

        val singleToolSummary = ChatTimelineGrouper.summarizeGroup(
            listOf(ToolCallItem("tc1", "edit_file", """{"TargetFile":"C:/a/b/Main.kt"}""", status = "denied"))
        )
        assertFalse(singleToolSummary.isRunning)
        assertTrue(singleToolSummary.hasError)
        assertEquals("edit_file", singleToolSummary.headline)
        assertEquals("Main.kt · 已拒绝", singleToolSummary.detail)

        val multiCompletedSummary = ChatTimelineGrouper.summarizeGroup(
            listOf(
                StreamBlockItem("t1", BlockType.THOUGHT, "ok", 2, isStreaming = false),
                ToolCallItem("tc1", "read_file", """{"path":"a.kt"}""", status = "ok"),
                ToolCallItem("tc2", "run_command", """{"cmd":"echo hi"}""", status = "error")
            )
        )
        assertFalse(multiCompletedSummary.isRunning)
        assertTrue(multiCompletedSummary.hasError)
        assertEquals("已完成 3 个步骤", multiCompletedSummary.headline)
        assertEquals("思考 · 2 次工具调用 · 1 项异常", multiCompletedSummary.detail)
    }

    @Test
    fun `classifyTool categorizes tools accurately`() {
        assertEquals(ExecutionStepKind.COMMAND, ChatTimelineGrouper.classifyTool("run_command"))
        assertEquals(ExecutionStepKind.COMMAND, ChatTimelineGrouper.classifyTool("bash_exec"))
        assertEquals(ExecutionStepKind.FILE_READ, ChatTimelineGrouper.classifyTool("read_file"))
        assertEquals(ExecutionStepKind.FILE_READ, ChatTimelineGrouper.classifyTool("view_file_outline"))
        assertEquals(ExecutionStepKind.FILE_EDIT, ChatTimelineGrouper.classifyTool("replace_file_content"))
        assertEquals(ExecutionStepKind.FILE_EDIT, ChatTimelineGrouper.classifyTool("write_to_file"))
        assertEquals(ExecutionStepKind.SEARCH, ChatTimelineGrouper.classifyTool("grep_search"))
        assertEquals(ExecutionStepKind.SEARCH, ChatTimelineGrouper.classifyTool("find_by_name"))
        assertEquals(ExecutionStepKind.TOOL, ChatTimelineGrouper.classifyTool("custom_mcp_action"))
    }

    @Test
    fun `extractToolHint extracts paths, commands, queries, and handles truncated json safely`() {
        assertEquals(
            "ChatScreen.kt",
            ChatTimelineGrouper.extractToolHint(
                "read_file",
                """{"AbsolutePath": "c:\\Users\\LENOVO\\Desktop\\ChatScreen.kt"}"""
            )
        )
        assertEquals(
            "MainActivity.kt",
            ChatTimelineGrouper.extractToolHint(
                "write_to_file",
                """{"file_path": "/workspace/src/MainActivity.kt"}"""
            )
        )
        assertEquals(
            "git status --short",
            ChatTimelineGrouper.extractToolHint(
                "run_command",
                """{"CommandLine": "git status --short"}"""
            )
        )
        assertEquals(
            "ExecutionGroupBlock",
            ChatTimelineGrouper.extractToolHint(
                "grep_search",
                """{"Query": "ExecutionGroupBlock", "SearchPath": "src"}"""
            )
        )
        // Truncated JSON without closing quote
        val truncated = ChatTimelineGrouper.extractToolHint(
            "run_command",
            """{"command": "python -m pytest tests/test_desktop_controller_very_long_name_that_exceeds"""
        )
        assertTrue(truncated != null && truncated.endsWith("…") && truncated.length <= 40)

        // Blank or unreadable JSON object returns null safely
        assertNull(ChatTimelineGrouper.extractToolHint("custom_tool", """{"count": 12}"""))
        assertNull(ChatTimelineGrouper.extractToolHint("custom_tool", "   "))
    }
}
