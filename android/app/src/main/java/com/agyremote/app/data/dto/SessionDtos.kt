package com.agyremote.app.data.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object RunState {
    const val IDLE = "idle"
    const val RUNNING = "running"
    const val WAITING_APPROVAL = "waiting_approval"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

object ApprovalDecision {
    const val ALLOW = "allow"
    const val DENY = "deny"
    const val EXPIRED = "expired"
    const val CANCELLED = "cancelled"
}

object ApprovalScope {
    // V1 strictly allows only "once" (no "session" privilege escalation).
    const val ONCE = "once"
}

object SessionSource {
    const val BRIDGE = "bridge"
    const val AGY = "agy"
    const val DESKTOP = "desktop"
}

@Serializable
data class SessionDto(
    @SerialName("session_id") val sessionId: String,
    @SerialName("workspace_id") val workspaceId: String,
    @SerialName("title") val title: String = "",
    @SerialName("model") val model: String = "pro",
    @SerialName("run_state") val runState: String = RunState.IDLE,
    @SerialName("last_seq") val lastSeq: Long = 0L,
    @SerialName("pending_approvals") val pendingApprovals: Int = 0,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("source") val source: String = SessionSource.AGY,
    @SerialName("read_only") val readOnly: Boolean = false
)

@Serializable
data class SessionsResponse(
    @SerialName("sessions") val sessions: List<SessionDto> = emptyList()
)

@Serializable
data class CreateSessionRequest(
    @SerialName("workspace_id") val workspaceId: String,
    @SerialName("title") val title: String? = null,
    @SerialName("model") val model: String? = null
)

@Serializable
data class DeleteSessionResponse(
    @SerialName("session_id") val sessionId: String,
    @SerialName("deleted") val deleted: Boolean = true
)

@Serializable
data class SessionEventsResponse(
    @SerialName("session_id") val sessionId: String = "",
    @SerialName("events") val events: List<WsEnvelope> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
    @SerialName("latest_seq") val latestSeq: Long = 0L
)

@Serializable
data class ResolveApprovalRequest(
    @SerialName("decision") val decision: String,
    @SerialName("scope") val scope: String = ApprovalScope.ONCE
)

@Serializable
data class ResolveApprovalResponse(
    @SerialName("approval_id") val approvalId: String,
    @SerialName("status") val status: String,
    @SerialName("decision") val decision: String,
    @SerialName("resolved_by") val resolvedBy: String = "",
    @SerialName("resolved_at") val resolvedAt: String = ""
)
