package com.agyremote.app.data.repository

import com.agyremote.app.core.network.ParsedWsEvent
import com.agyremote.app.data.dto.ActiveStreamSnapshot
import com.agyremote.app.data.dto.ApprovalDecision
import com.agyremote.app.data.dto.ApprovalRequiredPayload
import com.agyremote.app.data.dto.ApprovalResolvedPayload
import com.agyremote.app.data.dto.BlockFinishedPayload
import com.agyremote.app.data.dto.BlockStartedPayload
import com.agyremote.app.data.dto.BlockType
import com.agyremote.app.data.dto.RunFinishedPayload
import com.agyremote.app.data.dto.RunStartedPayload
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.ServerWsPayload
import com.agyremote.app.data.dto.SyncCompletePayload
import com.agyremote.app.data.dto.ThoughtDeltaPayload
import com.agyremote.app.data.dto.TokenDeltaPayload
import com.agyremote.app.data.dto.ToolCallFinishedPayload
import com.agyremote.app.data.dto.ToolCallStartedPayload
import com.agyremote.app.data.dto.WsEnvelope
import com.agyremote.app.data.dto.WsErrorPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionReducerTest {

    private fun event(
        type: String,
        payload: ServerWsPayload,
        seq: Long? = null,
        runId: String? = "run_1"
    ): ParsedWsEvent = ParsedWsEvent(
        envelope = WsEnvelope(
            seq = seq,
            sessionId = "ses_1",
            runId = runId,
            timestamp = "2026-12-07T15:36:00Z",
            type = type
        ),
        payload = payload
    )

    @Test
    fun `block assembly handles Unicode code-point offsets, duplicate ignore, and gap detection`() {
        var state = SessionTimelineState(sessionId = "ses_1")

        state = SessionStreamReducer.reduce(
            state,
            event("block_started", BlockStartedPayload(blockId = "blk_1", type = BlockType.TEXT), seq = 10)
        )
        // Emoji "🚀" has UTF-16 length 2, but Unicode code-point length 1 (matching Python len("Hi 🚀") == 4).
        state = SessionStreamReducer.reduce(
            state,
            event("token_delta", TokenDeltaPayload(blockId = "blk_1", offset = 0, delta = "Hi 🚀"))
        )
        val afterFirst = state.items.single() as StreamBlockItem
        assertEquals("Hi 🚀", afterFirst.content)
        assertEquals(4, afterFirst.offset)
        assertFalse(state.needsResync)

        // Duplicate delta with offset < currentLen must be ignored idempotently.
        state = SessionStreamReducer.reduce(
            state,
            event("token_delta", TokenDeltaPayload(blockId = "blk_1", offset = 0, delta = "Hi 🚀"))
        )
        assertEquals("Hi 🚀", (state.items.single() as StreamBlockItem).content)
        assertFalse(state.needsResync)

        // Next contiguous delta starts at code-point offset 4.
        state = SessionStreamReducer.reduce(
            state,
            event("token_delta", TokenDeltaPayload(blockId = "blk_1", offset = 4, delta = " done"))
        )
        val afterSecond = state.items.single() as StreamBlockItem
        assertEquals("Hi 🚀 done", afterSecond.content)
        assertEquals(9, afterSecond.offset)

        // Out-of-order gap (offset 20 > 9) sets needsResync = true.
        state = SessionStreamReducer.reduce(
            state,
            event("token_delta", TokenDeltaPayload(blockId = "blk_1", offset = 20, delta = "gap"))
        )
        assertTrue(state.needsResync)
    }

    @Test
    fun `sync_complete replaces active_streams snapshot cleanly on reconnect`() {
        var state = SessionTimelineState(sessionId = "ses_1")
        state = SessionStreamReducer.reduce(
            state,
            event("block_started", BlockStartedPayload(blockId = "blk_2", type = BlockType.TEXT), seq = 18)
        )
        state = SessionStreamReducer.reduce(
            state,
            event("token_delta", TokenDeltaPayload(blockId = "blk_2", offset = 0, delta = "我已定位"))
        )
        // Simulate disconnect + missed tokens + reconnect sync_complete snapshot.
        state = SessionStreamReducer.reduce(
            state,
            event(
                "sync_complete",
                SyncCompletePayload(
                    latestSeq = 18,
                    truncated = false,
                    runState = RunState.RUNNING,
                    activeStreams = listOf(
                        ActiveStreamSnapshot(
                            blockId = "blk_2",
                            type = BlockType.TEXT,
                            content = "我已定位到问题，正在运行测试...",
                            offset = 17
                        )
                    )
                )
            )
        )

        val block = state.items.single() as StreamBlockItem
        assertEquals("我已定位到问题，正在运行测试...", block.content)
        assertEquals(17, block.offset)
        assertTrue(block.isStreaming)
        assertFalse(state.needsResync)

        // Subsequent delta from offset 17 appends seamlessly.
        state = SessionStreamReducer.reduce(
            state,
            event("token_delta", TokenDeltaPayload(blockId = "blk_2", offset = 17, delta = " OK"))
        )
        val afterResume = state.items.single() as StreamBlockItem
        assertEquals("我已定位到问题，正在运行测试... OK", afterResume.content)
        assertEquals(20, afterResume.offset)
    }

    @Test
    fun `full multi-turn thought, tool_call, approval, and text lifecycle`() {
        var state = SessionTimelineState(sessionId = "ses_1")

        state = SessionStreamReducer.reduce(state, event("run_started", RunStartedPayload("pro"), seq = 11))
        assertEquals(RunState.RUNNING, state.runState)

        state = SessionStreamReducer.reduce(
            state,
            event("block_started", BlockStartedPayload("blk_t", BlockType.THOUGHT), seq = 12)
        )
        state = SessionStreamReducer.reduce(
            state,
            event("thought_delta", ThoughtDeltaPayload("blk_t", 0, "Checking tests"))
        )
        state = SessionStreamReducer.reduce(
            state,
            event("block_finished", BlockFinishedPayload("blk_t", BlockType.THOUGHT, "Checking tests", 14), seq = 13)
        )

        state = SessionStreamReducer.reduce(
            state,
            event(
                "tool_call_started",
                ToolCallStartedPayload(callId = "traj:2", tool = "run_command", argsPreview = "pytest"),
                seq = 14
            )
        )
        state = SessionStreamReducer.reduce(
            state,
            event(
                "approval_required",
                ApprovalRequiredPayload(
                    approvalId = "apr_1",
                    callId = "traj:2",
                    tool = "run_command",
                    summary = "Run pytest",
                    risk = "high"
                ),
                seq = 15
            )
        )
        assertEquals(RunState.WAITING_APPROVAL, state.runState)
        assertEquals(1, state.pendingApprovals.size)

        state = SessionStreamReducer.reduce(
            state,
            event(
                "approval_resolved",
                ApprovalResolvedPayload(approvalId = "apr_1", decision = ApprovalDecision.ALLOW, resolvedBy = "dev_1"),
                seq = 16
            )
        )
        assertEquals(RunState.RUNNING, state.runState)
        assertTrue(state.pendingApprovals.isEmpty())

        state = SessionStreamReducer.reduce(
            state,
            event(
                "tool_call_finished",
                ToolCallFinishedPayload(callId = "traj:2", status = "ok", outputPreview = "12 passed"),
                seq = 17
            )
        )
        state = SessionStreamReducer.reduce(
            state,
            event("run_finished", RunFinishedPayload(status = "completed", changedFilesCount = 2), seq = 18)
        )

        assertEquals(RunState.IDLE, state.runState)
        assertEquals(18L, state.lastSeq)
        val thought = state.items[0] as StreamBlockItem
        assertFalse(thought.isStreaming)
        val tool = state.items[1] as ToolCallItem
        assertEquals("ok", tool.status)
        assertEquals("12 passed", tool.outputPreview)
    }

    @Test
    fun `transient ws error sets lastError only and does not append duplicate timeline card`() {
        var state = SessionTimelineState(sessionId = "ses_1")
        state = SessionStreamReducer.reduce(
            state,
            event(
                type = "error",
                payload = WsErrorPayload(
                    code = "SEND_UNAVAILABLE",
                    message = "无法定位桌面端 Antigravity 输入框"
                ),
                seq = null,
                runId = null
            )
        )

        assertTrue(state.items.isEmpty())
        assertEquals("[SEND_UNAVAILABLE] 无法定位桌面端 Antigravity 输入框", state.lastError)
    }

    @Test
    fun `persisted error appends deduplicated timeline card without duplicating top banner`() {
        var state = SessionTimelineState(sessionId = "ses_1")
        val persistedErr = event(
            type = "error",
            payload = WsErrorPayload(
                code = "AGENT_RUNTIME_ERROR",
                message = "Execution timed out"
            ),
            seq = 42L,
            runId = "run_1"
        )
        state = SessionStreamReducer.reduce(state, persistedErr)
        // Replaying the same seq must not duplicate the card.
        state = SessionStreamReducer.reduce(state, persistedErr)

        assertEquals(1, state.items.size)
        val card = state.items.single() as ErrorBannerItem
        assertEquals("AGENT_RUNTIME_ERROR", card.code)
        assertEquals("Execution timed out", card.message)
        assertNull(state.lastError)
    }

    @Test
    fun `sync_complete updates isSyncing and syncVersion accurately for truncated vs non-truncated`() {
        var state = SessionTimelineState(sessionId = "ses_1", isSyncing = true, syncVersion = 0)

        // Truncated sync_complete keeps isSyncing=true until REST catch-up completes.
        state = SessionStreamReducer.reduce(
            state,
            event(
                type = "sync_complete",
                payload = SyncCompletePayload(
                    latestSeq = 300,
                    truncated = true,
                    runState = RunState.IDLE
                )
            )
        )
        assertTrue(state.isSyncing)
        assertEquals(0, state.syncVersion)

        // Non-truncated sync_complete marks sync settled and increments syncVersion.
        state = SessionStreamReducer.reduce(
            state,
            event(
                type = "sync_complete",
                payload = SyncCompletePayload(
                    latestSeq = 300,
                    truncated = false,
                    runState = RunState.IDLE
                )
            )
        )
        assertFalse(state.isSyncing)
        assertEquals(1, state.syncVersion)
    }
}
