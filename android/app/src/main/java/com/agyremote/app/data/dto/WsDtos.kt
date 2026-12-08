package com.agyremote.app.data.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Upstream WebSocket messages (Android -> PC Bridge) on /ws/v1/stream.
 * Serialized with classDiscriminator = "type".
 */
@Serializable
sealed interface ClientWsMessage

@Serializable
@SerialName("subscribe_session")
data class SubscribeSessionMessage(
    @SerialName("session_id") val sessionId: String,
    @SerialName("last_seq") val lastSeq: Long = 0L
) : ClientWsMessage

@Serializable
@SerialName("unsubscribe_session")
data class UnsubscribeSessionMessage(
    @SerialName("session_id") val sessionId: String
) : ClientWsMessage

@Serializable
@SerialName("send_prompt")
data class SendPromptMessage(
    @SerialName("session_id") val sessionId: String,
    @SerialName("client_msg_id") val clientMsgId: String,
    @SerialName("text") val text: String
) : ClientWsMessage

@Serializable
@SerialName("cancel_run")
data class CancelRunMessage(
    @SerialName("session_id") val sessionId: String,
    @SerialName("run_id") val runId: String? = null
) : ClientWsMessage

@Serializable
@SerialName("approve_tool")
data class ApproveToolMessage(
    @SerialName("approval_id") val approvalId: String,
    @SerialName("decision") val decision: String,
    @SerialName("scope") val scope: String = ApprovalScope.ONCE
) : ClientWsMessage

/**
 * Downstream WebSocket envelope (PC Bridge -> Android).
 * Non-persisted control/delta events carry seq = null.
 */
@Serializable
data class WsEnvelope(
    @SerialName("seq") val seq: Long? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("run_id") val runId: String? = null,
    @SerialName("timestamp") val timestamp: String = "",
    @SerialName("type") val type: String,
    @SerialName("payload") val payload: JsonObject = buildJsonObject {}
) {
    fun decodePayload(json: Json): ServerWsPayload = when (type) {
        WsEventType.SYNC_COMPLETE -> json.decodeFromJsonElement<SyncCompletePayload>(payload)
        WsEventType.SESSION_UPDATED -> json.decodeFromJsonElement<SessionUpdatedPayload>(payload)
        WsEventType.USER_MESSAGE -> json.decodeFromJsonElement<UserMessagePayload>(payload)
        WsEventType.RUN_STARTED -> json.decodeFromJsonElement<RunStartedPayload>(payload)
        WsEventType.BLOCK_STARTED -> json.decodeFromJsonElement<BlockStartedPayload>(payload)
        WsEventType.THOUGHT_DELTA -> json.decodeFromJsonElement<ThoughtDeltaPayload>(payload)
        WsEventType.TOKEN_DELTA -> json.decodeFromJsonElement<TokenDeltaPayload>(payload)
        WsEventType.BLOCK_FINISHED -> json.decodeFromJsonElement<BlockFinishedPayload>(payload)
        WsEventType.TOOL_CALL_STARTED -> json.decodeFromJsonElement<ToolCallStartedPayload>(payload)
        WsEventType.APPROVAL_REQUIRED -> json.decodeFromJsonElement<ApprovalRequiredPayload>(payload)
        WsEventType.APPROVAL_RESOLVED -> json.decodeFromJsonElement<ApprovalResolvedPayload>(payload)
        WsEventType.TOOL_CALL_FINISHED -> json.decodeFromJsonElement<ToolCallFinishedPayload>(payload)
        WsEventType.RUN_FINISHED -> json.decodeFromJsonElement<RunFinishedPayload>(payload)
        WsEventType.ERROR -> json.decodeFromJsonElement<WsErrorPayload>(payload)
        else -> UnknownWsPayload(rawType = type, raw = payload)
    }
}

object WsEventType {
    const val SYNC_COMPLETE = "sync_complete"
    const val SESSION_UPDATED = "session_updated"
    const val USER_MESSAGE = "user_message"
    const val RUN_STARTED = "run_started"
    const val BLOCK_STARTED = "block_started"
    const val THOUGHT_DELTA = "thought_delta"
    const val TOKEN_DELTA = "token_delta"
    const val BLOCK_FINISHED = "block_finished"
    const val TOOL_CALL_STARTED = "tool_call_started"
    const val APPROVAL_REQUIRED = "approval_required"
    const val APPROVAL_RESOLVED = "approval_resolved"
    const val TOOL_CALL_FINISHED = "tool_call_finished"
    const val RUN_FINISHED = "run_finished"
    const val ERROR = "error"
}

object BlockType {
    const val THOUGHT = "thought"
    const val TEXT = "text"
}

@Serializable
data class ActiveStreamSnapshot(
    @SerialName("block_id") val blockId: String,
    @SerialName("type") val type: String,
    @SerialName("content") val content: String = "",
    @SerialName("offset") val offset: Int = 0
)

sealed interface ServerWsPayload

@Serializable
data class SyncCompletePayload(
    @SerialName("latest_seq") val latestSeq: Long = 0L,
    @SerialName("truncated") val truncated: Boolean = false,
    @SerialName("run_state") val runState: String = RunState.IDLE,
    @SerialName("active_streams") val activeStreams: List<ActiveStreamSnapshot> = emptyList()
) : ServerWsPayload

@Serializable
data class SessionUpdatedPayload(
    @SerialName("run_state") val runState: String,
    @SerialName("last_seq") val lastSeq: Long = 0L,
    @SerialName("pending_approvals") val pendingApprovals: Int = 0,
    @SerialName("updated_at") val updatedAt: String = ""
) : ServerWsPayload

@Serializable
data class UserMessagePayload(
    @SerialName("client_msg_id") val clientMsgId: String = "",
    @SerialName("text") val text: String
) : ServerWsPayload

@Serializable
data class RunStartedPayload(
    @SerialName("model") val model: String = ""
) : ServerWsPayload

@Serializable
data class BlockStartedPayload(
    @SerialName("block_id") val blockId: String,
    @SerialName("type") val type: String
) : ServerWsPayload

@Serializable
data class ThoughtDeltaPayload(
    @SerialName("block_id") val blockId: String,
    @SerialName("offset") val offset: Int,
    @SerialName("delta") val delta: String
) : ServerWsPayload

@Serializable
data class TokenDeltaPayload(
    @SerialName("block_id") val blockId: String,
    @SerialName("offset") val offset: Int,
    @SerialName("delta") val delta: String
) : ServerWsPayload

@Serializable
data class BlockFinishedPayload(
    @SerialName("block_id") val blockId: String,
    @SerialName("type") val type: String,
    @SerialName("content") val content: String = "",
    @SerialName("offset") val offset: Int = 0
) : ServerWsPayload

@Serializable
data class ToolCallStartedPayload(
    @SerialName("call_id") val callId: String,
    @SerialName("tool") val tool: String,
    @SerialName("args_preview") val argsPreview: String = "",
    @SerialName("truncated") val truncated: Boolean = false,
    @SerialName("total_bytes") val totalBytes: Int = 0
) : ServerWsPayload

@Serializable
data class ApprovalRequiredPayload(
    @SerialName("approval_id") val approvalId: String,
    @SerialName("call_id") val callId: String,
    @SerialName("tool") val tool: String,
    @SerialName("summary") val summary: String = "",
    @SerialName("args_preview") val argsPreview: String = "",
    @SerialName("risk") val risk: String = "high",
    @SerialName("expires_at") val expiresAt: String = ""
) : ServerWsPayload

@Serializable
data class ApprovalResolvedPayload(
    @SerialName("approval_id") val approvalId: String,
    @SerialName("decision") val decision: String,
    @SerialName("resolved_by") val resolvedBy: String = ""
) : ServerWsPayload

@Serializable
data class ToolCallFinishedPayload(
    @SerialName("call_id") val callId: String,
    @SerialName("status") val status: String = "ok",
    @SerialName("output_preview") val outputPreview: String = "",
    @SerialName("truncated") val truncated: Boolean = false,
    @SerialName("total_bytes") val totalBytes: Int = 0
) : ServerWsPayload

@Serializable
data class RunFinishedPayload(
    @SerialName("status") val status: String,
    @SerialName("changed_files_count") val changedFilesCount: Int = 0
) : ServerWsPayload

@Serializable
data class WsErrorPayload(
    @SerialName("code") val code: String,
    @SerialName("message") val message: String,
    @SerialName("details") val details: JsonObject? = null
) : ServerWsPayload

data class UnknownWsPayload(
    val rawType: String,
    val raw: JsonObject
) : ServerWsPayload
