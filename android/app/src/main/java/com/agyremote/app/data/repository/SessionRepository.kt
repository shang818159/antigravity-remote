package com.agyremote.app.data.repository

import android.content.Context
import com.agyremote.app.core.network.AgyApiService
import com.agyremote.app.core.network.ParsedWsEvent
import com.agyremote.app.core.network.StreamWsClient
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.core.service.AgentKeepAliveService
import com.agyremote.app.data.dto.ActiveStreamSnapshot
import com.agyremote.app.data.dto.ApprovalRequiredPayload
import com.agyremote.app.data.dto.ApprovalResolvedPayload
import com.agyremote.app.data.dto.ApprovalScope
import com.agyremote.app.data.dto.BlockFinishedPayload
import com.agyremote.app.data.dto.BlockStartedPayload
import com.agyremote.app.data.dto.BlockType
import com.agyremote.app.data.dto.CreateSessionRequest
import com.agyremote.app.data.dto.ResolveApprovalRequest
import com.agyremote.app.data.dto.ResolveApprovalResponse
import com.agyremote.app.data.dto.RunFinishedPayload
import com.agyremote.app.data.dto.RunStartedPayload
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionDto
import com.agyremote.app.data.dto.SessionUpdatedPayload
import com.agyremote.app.data.dto.SyncCompletePayload
import com.agyremote.app.data.dto.ThoughtDeltaPayload
import com.agyremote.app.data.dto.TokenDeltaPayload
import com.agyremote.app.data.dto.ToolCallFinishedPayload
import com.agyremote.app.data.dto.ToolCallStartedPayload
import com.agyremote.app.data.dto.UnknownWsPayload
import com.agyremote.app.data.dto.UserMessagePayload
import com.agyremote.app.data.dto.WsEnvelope
import com.agyremote.app.data.dto.WsErrorPayload
import com.agyremote.app.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.Collections
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ChatTimelineItem {
    val stableId: String
}

data class UserMessageItem(
    override val stableId: String,
    val clientMsgId: String,
    val text: String,
    val seq: Long? = null,
    val timestamp: String = ""
) : ChatTimelineItem

data class StreamBlockItem(
    val blockId: String,
    val type: String, // "thought" | "text"
    val content: String,
    val offset: Int, // Unicode code-point count matching Python len(str)
    val isStreaming: Boolean,
    val seq: Long? = null,
    val timestamp: String = ""
) : ChatTimelineItem {
    override val stableId: String get() = "blk:$blockId"
}

data class ToolCallItem(
    val callId: String,
    val tool: String,
    val argsPreview: String = "",
    val argsTruncated: Boolean = false,
    val argsTotalBytes: Int = 0,
    val status: String = "running", // "running" | "ok" | "error" | "denied"
    val outputPreview: String = "",
    val outputTruncated: Boolean = false,
    val outputTotalBytes: Int = 0,
    val seq: Long? = null,
    val timestamp: String = ""
) : ChatTimelineItem {
    override val stableId: String get() = "tool:$callId"
}

data class ErrorBannerItem(
    override val stableId: String,
    val code: String,
    val message: String,
    val timestamp: String = ""
) : ChatTimelineItem

data class PendingApprovalItem(
    val approvalId: String,
    val sessionId: String,
    val callId: String,
    val tool: String,
    val summary: String,
    val argsPreview: String,
    val risk: String,
    val expiresAt: String
)

data class SessionTimelineState(
    val sessionId: String,
    val runState: String = RunState.IDLE,
    val activeRunId: String? = null,
    val lastSeq: Long = 0L,
    val items: List<ChatTimelineItem> = emptyList(),
    val pendingApprovals: List<PendingApprovalItem> = emptyList(),
    val needsResync: Boolean = false,
    val isSyncing: Boolean = false,
    val syncVersion: Int = 0,
    val lastError: String? = null
)

/**
 * Pure, deterministic state reducer for WS & paginated REST history events.
 * Implements Section 6.3 block lifecycle, Unicode code-point offset checks, and
 * `active_streams` snapshot replacement on reconnect.
 */
object SessionStreamReducer {

    fun codePointLength(text: String): Int = text.codePointCount(0, text.length)

    fun reduce(
        state: SessionTimelineState,
        event: ParsedWsEvent
    ): SessionTimelineState {
        val env = event.envelope
        val nextLastSeq = env.seq?.let { maxOf(state.lastSeq, it) } ?: state.lastSeq
        val base = state.copy(lastSeq = nextLastSeq)

        return when (val payload = event.payload) {
            is SyncCompletePayload -> applySyncComplete(base, payload)

            is SessionUpdatedPayload -> base.copy(
                runState = payload.runState,
                lastSeq = maxOf(base.lastSeq, payload.lastSeq)
            )

            is UserMessagePayload -> applyUserMessage(base, env, payload)

            is RunStartedPayload -> base.copy(
                runState = RunState.RUNNING,
                activeRunId = env.runId ?: base.activeRunId,
                lastError = null
            )

            is BlockStartedPayload -> applyBlockStarted(base, env, payload)

            is ThoughtDeltaPayload -> applyDelta(
                state = base,
                blockId = payload.blockId,
                blockType = BlockType.THOUGHT,
                offset = payload.offset,
                delta = payload.delta,
                timestamp = env.timestamp
            )

            is TokenDeltaPayload -> applyDelta(
                state = base,
                blockId = payload.blockId,
                blockType = BlockType.TEXT,
                offset = payload.offset,
                delta = payload.delta,
                timestamp = env.timestamp
            )

            is BlockFinishedPayload -> applyBlockFinished(base, env, payload)

            is ToolCallStartedPayload -> applyToolCallStarted(base, env, payload)

            is ToolCallFinishedPayload -> applyToolCallFinished(base, env, payload)

            is ApprovalRequiredPayload -> {
                val approval = PendingApprovalItem(
                    approvalId = payload.approvalId,
                    sessionId = env.sessionId ?: base.sessionId,
                    callId = payload.callId,
                    tool = payload.tool,
                    summary = payload.summary,
                    argsPreview = payload.argsPreview,
                    risk = payload.risk,
                    expiresAt = payload.expiresAt
                )
                val updatedApprovals = base.pendingApprovals
                    .filterNot { it.approvalId == approval.approvalId } + approval
                base.copy(
                    runState = RunState.WAITING_APPROVAL,
                    pendingApprovals = updatedApprovals
                )
            }

            is ApprovalResolvedPayload -> {
                val remaining = base.pendingApprovals.filterNot { it.approvalId == payload.approvalId }
                val updatedRunState = if (base.runState == RunState.WAITING_APPROVAL && remaining.isEmpty()) {
                    RunState.RUNNING
                } else {
                    base.runState
                }
                base.copy(
                    runState = updatedRunState,
                    pendingApprovals = remaining
                )
            }

            is RunFinishedPayload -> {
                val finalState = when (payload.status) {
                    "completed" -> RunState.IDLE
                    "cancelled" -> RunState.CANCELLED
                    else -> RunState.FAILED
                }
                base.copy(
                    runState = finalState,
                    activeRunId = null,
                    items = base.items.map { item ->
                        if (item is StreamBlockItem && item.isStreaming) {
                            item.copy(isStreaming = false)
                        } else {
                            item
                        }
                    }
                )
            }

            is WsErrorPayload -> {
                val formatted = "[${payload.code}] ${payload.message}"
                if (env.seq != null) {
                    val stableId = "err:seq:${env.seq}:${payload.code}"
                    if (base.items.any { it.stableId == stableId }) {
                        base
                    } else {
                        val banner = ErrorBannerItem(
                            stableId = stableId,
                            code = payload.code,
                            message = payload.message,
                            timestamp = env.timestamp
                        )
                        base.copy(items = base.items + banner)
                    }
                } else {
                    // Transient WS command/action errors (e.g., SEND_UNAVAILABLE, RUN_IN_PROGRESS)
                    // belong only in the dismissible top banner, never duplicated as a timeline card.
                    base.copy(lastError = formatted)
                }
            }

            is UnknownWsPayload -> base
        }
    }

    fun applyActiveStreams(
        state: SessionTimelineState,
        snapshots: List<ActiveStreamSnapshot>
    ): SessionTimelineState {
        if (snapshots.isEmpty()) return state
        val mutable = state.items.toMutableList()
        for (snap in snapshots) {
            val idx = mutable.indexOfFirst { it is StreamBlockItem && it.blockId == snap.blockId }
            val resolvedOffset = if (snap.offset > 0) snap.offset else codePointLength(snap.content)
            val updatedBlock = StreamBlockItem(
                blockId = snap.blockId,
                type = snap.type,
                content = snap.content,
                offset = resolvedOffset,
                isStreaming = true
            )
            if (idx >= 0) {
                val existing = mutable[idx] as StreamBlockItem
                mutable[idx] = existing.copy(
                    type = snap.type,
                    content = snap.content,
                    offset = resolvedOffset,
                    isStreaming = true
                )
            } else {
                mutable.add(updatedBlock)
            }
        }
        return state.copy(items = mutable, needsResync = false)
    }

    private fun applySyncComplete(
        state: SessionTimelineState,
        payload: SyncCompletePayload
    ): SessionTimelineState {
        val synced = state.copy(
            runState = payload.runState,
            lastSeq = if (payload.truncated) state.lastSeq else maxOf(state.lastSeq, payload.latestSeq),
            needsResync = false,
            isSyncing = payload.truncated,
            syncVersion = if (payload.truncated) state.syncVersion else state.syncVersion + 1
        )
        return applyActiveStreams(synced, payload.activeStreams)
    }

    private fun applyUserMessage(
        state: SessionTimelineState,
        env: WsEnvelope,
        payload: UserMessagePayload
    ): SessionTimelineState {
        val existingIdx = if (payload.clientMsgId.isNotBlank()) {
            state.items.indexOfFirst { it is UserMessageItem && it.clientMsgId == payload.clientMsgId }
        } else {
            -1
        }
        val item = UserMessageItem(
            stableId = if (payload.clientMsgId.isNotBlank()) {
                "usr:${payload.clientMsgId}"
            } else {
                "usr:seq:${env.seq ?: state.items.size}"
            },
            clientMsgId = payload.clientMsgId,
            text = payload.text,
            seq = env.seq,
            timestamp = env.timestamp
        )
        val updated = state.items.toMutableList()
        if (existingIdx >= 0) {
            updated[existingIdx] = item
        } else {
            updated.add(item)
        }
        return state.copy(items = updated)
    }

    private fun applyBlockStarted(
        state: SessionTimelineState,
        env: WsEnvelope,
        payload: BlockStartedPayload
    ): SessionTimelineState {
        val exists = state.items.any { it is StreamBlockItem && it.blockId == payload.blockId }
        if (exists) return state
        val block = StreamBlockItem(
            blockId = payload.blockId,
            type = payload.type,
            content = "",
            offset = 0,
            isStreaming = true,
            seq = env.seq,
            timestamp = env.timestamp
        )
        return state.copy(items = state.items + block)
    }

    private fun applyDelta(
        state: SessionTimelineState,
        blockId: String,
        blockType: String,
        offset: Int,
        delta: String,
        timestamp: String
    ): SessionTimelineState {
        val mutable = state.items.toMutableList()
        val idx = mutable.indexOfFirst { it is StreamBlockItem && it.blockId == blockId }

        if (idx < 0) {
            if (offset == 0) {
                val newLen = codePointLength(delta)
                mutable.add(
                    StreamBlockItem(
                        blockId = blockId,
                        type = blockType,
                        content = delta,
                        offset = newLen,
                        isStreaming = true,
                        timestamp = timestamp
                    )
                )
                return state.copy(items = mutable)
            }
            // Missed block start or earlier deltas; request snapshot alignment.
            return state.copy(needsResync = true)
        }

        val current = mutable[idx] as StreamBlockItem
        val currentLen = codePointLength(current.content)

        return when {
            offset < currentLen -> {
                // Duplicate/already-applied delta: idempotently ignore.
                state
            }
            offset == currentLen -> {
                val merged = current.content + delta
                mutable[idx] = current.copy(
                    content = merged,
                    offset = codePointLength(merged),
                    isStreaming = true
                )
                state.copy(items = mutable)
            }
            else -> {
                // Gap detected (offset > currentLen): trigger subscribe_session snapshot resync.
                state.copy(needsResync = true)
            }
        }
    }

    private fun applyBlockFinished(
        state: SessionTimelineState,
        env: WsEnvelope,
        payload: BlockFinishedPayload
    ): SessionTimelineState {
        val mutable = state.items.toMutableList()
        val idx = mutable.indexOfFirst { it is StreamBlockItem && it.blockId == payload.blockId }
        val finalOffset = if (payload.offset > 0) payload.offset else codePointLength(payload.content)
        val finished = StreamBlockItem(
            blockId = payload.blockId,
            type = payload.type,
            content = payload.content,
            offset = finalOffset,
            isStreaming = false,
            seq = env.seq,
            timestamp = env.timestamp
        )
        if (idx >= 0) {
            mutable[idx] = finished
        } else {
            mutable.add(finished)
        }
        return state.copy(items = mutable)
    }

    private fun applyToolCallStarted(
        state: SessionTimelineState,
        env: WsEnvelope,
        payload: ToolCallStartedPayload
    ): SessionTimelineState {
        val mutable = state.items.toMutableList()
        val idx = mutable.indexOfFirst { it is ToolCallItem && it.callId == payload.callId }
        val item = ToolCallItem(
            callId = payload.callId,
            tool = payload.tool,
            argsPreview = payload.argsPreview,
            argsTruncated = payload.truncated,
            argsTotalBytes = payload.totalBytes,
            status = "running",
            seq = env.seq,
            timestamp = env.timestamp
        )
        if (idx >= 0) {
            mutable[idx] = item
        } else {
            mutable.add(item)
        }
        return state.copy(items = mutable)
    }

    private fun applyToolCallFinished(
        state: SessionTimelineState,
        env: WsEnvelope,
        payload: ToolCallFinishedPayload
    ): SessionTimelineState {
        val mutable = state.items.toMutableList()
        val idx = mutable.indexOfFirst { it is ToolCallItem && it.callId == payload.callId }
        if (idx >= 0) {
            val existing = mutable[idx] as ToolCallItem
            mutable[idx] = existing.copy(
                status = payload.status,
                outputPreview = payload.outputPreview,
                outputTruncated = payload.truncated,
                outputTotalBytes = payload.totalBytes
            )
        } else {
            mutable.add(
                ToolCallItem(
                    callId = payload.callId,
                    tool = "tool",
                    status = payload.status,
                    outputPreview = payload.outputPreview,
                    outputTruncated = payload.truncated,
                    outputTotalBytes = payload.totalBytes,
                    seq = env.seq,
                    timestamp = env.timestamp
                )
            )
        }
        return state.copy(items = mutable)
    }
}

/**
 * In-memory StateFlow repository managing sessions, active chat timelines, global approvals,
 * WS event reduction, truncated replay REST fallback, and on-demand Android 15 FGS lifecycle.
 */
@Singleton
class SessionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiService: AgyApiService,
    private val wsClient: StreamWsClient,
    private val json: Json,
    @ApplicationScope private val appScope: CoroutineScope
) {
    val connectionState: StateFlow<WsConnectionState> = wsClient.connectionState

    private val _sessions = MutableStateFlow<List<SessionDto>>(emptyList())
    val sessions: StateFlow<List<SessionDto>> = _sessions.asStateFlow()

    private val _timelines = MutableStateFlow<Map<String, SessionTimelineState>>(emptyMap())
    val timelines: StateFlow<Map<String, SessionTimelineState>> = _timelines.asStateFlow()

    private val _globalPendingApprovals = MutableStateFlow<Map<String, PendingApprovalItem>>(emptyMap())
    val globalPendingApprovals: StateFlow<Map<String, PendingApprovalItem>> =
        _globalPendingApprovals.asStateFlow()

    // Tracks sessions currently receiving historical WS replay (until sync_complete arrives)
    // so replay events do not trigger duplicate notifications or rapid FGS start/stop churn.
    private val syncingSessions = Collections.synchronizedSet(mutableSetOf<String>())

    init {
        wsClient.setLastSeqProvider { sessionId ->
            _timelines.value[sessionId]?.lastSeq ?: 0L
        }
        appScope.launch {
            wsClient.events.collect { event ->
                handleIncomingEvent(event)
            }
        }
    }

    fun ensureConnected() {
        wsClient.connect()
    }

    suspend fun refreshSessions(
        workspaceId: String? = null,
        limit: Int = 50,
        includeArchived: Boolean? = null
    ): Result<List<SessionDto>> =
        runCatching {
            val list = apiService.listSessions(
                workspaceId = workspaceId,
                limit = limit,
                includeArchived = includeArchived
            ).sessions
            _sessions.value = list
            syncKeepAliveService()
            list
        }

    suspend fun createSession(
        workspaceId: String,
        title: String? = null,
        model: String? = null
    ): Result<SessionDto> = runCatching {
        val created = apiService.createSession(
            CreateSessionRequest(
                workspaceId = workspaceId,
                title = title?.takeIf { it.isNotBlank() },
                model = model?.takeIf { it.isNotBlank() }
            )
        )
        _sessions.update { listOf(created) + it.filterNot { s -> s.sessionId == created.sessionId } }
        created
    }

    suspend fun getSession(sessionId: String): Result<SessionDto> = runCatching {
        val dto = apiService.getSession(sessionId)
        _sessions.update { list ->
            val exists = list.any { it.sessionId == dto.sessionId }
            if (exists) list.map { if (it.sessionId == dto.sessionId) dto else it } else listOf(dto) + list
        }
        dto
    }

    suspend fun deleteSession(sessionId: String): Result<Unit> = runCatching {
        val response = apiService.deleteSession(sessionId)
        if (!response.isSuccessful) {
            error("Failed to delete session (HTTP ${response.code()})")
        }
        _sessions.update { it.filterNot { s -> s.sessionId == sessionId } }
        _timelines.update { it - sessionId }
        _globalPendingApprovals.update { map -> map.filterValues { it.sessionId != sessionId } }
        syncKeepAliveService()
    }

    fun subscribeSession(sessionId: String) {
        _timelines.update { map ->
            val current = map[sessionId] ?: SessionTimelineState(sessionId = sessionId)
            map + (sessionId to current.copy(isSyncing = true))
        }
        val lastSeq = _timelines.value[sessionId]?.lastSeq ?: 0L
        syncingSessions.add(sessionId)
        wsClient.subscribeSession(sessionId = sessionId, lastSeq = lastSeq)
    }

    fun unsubscribeSession(sessionId: String) {
        syncingSessions.remove(sessionId)
        _timelines.update { map ->
            val current = map[sessionId] ?: return@update map
            if (!current.isSyncing) return@update map
            map + (sessionId to current.copy(isSyncing = false))
        }
        wsClient.unsubscribeSession(sessionId)
    }

    fun clearSessionError(sessionId: String) {
        _timelines.update { map ->
            val current = map[sessionId] ?: return@update map
            if (current.lastError == null) return@update map
            map + (sessionId to current.copy(lastError = null))
        }
    }

    fun sendPrompt(sessionId: String, text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        syncingSessions.remove(sessionId)
        val clientMsgId = UUID.randomUUID().toString()
        return wsClient.sendPrompt(
            sessionId = sessionId,
            clientMsgId = clientMsgId,
            text = trimmed
        )
    }

    fun cancelRun(sessionId: String): Boolean {
        val runId = _timelines.value[sessionId]?.activeRunId
        return wsClient.cancelRun(sessionId = sessionId, runId = runId)
    }

    /**
     * Resolves an approval via WebSocket (in-app chat bar), always enforcing V1 scope = "once".
     */
    fun resolveApprovalViaWs(approvalId: String, decision: String): Boolean {
        return wsClient.approveTool(approvalId = approvalId, decision = decision)
    }

    /**
     * Resolves an approval via REST (`POST /api/v1/approvals/{id}/resolve`), used by inline
     * notification actions and as a reliable fallback if WS is reconnecting.
     */
    suspend fun resolveApprovalViaRest(
        approvalId: String,
        decision: String
    ): Result<ResolveApprovalResponse> = runCatching {
        val result = apiService.resolveApproval(
            approvalId = approvalId,
            request = ResolveApprovalRequest(
                decision = decision,
                scope = ApprovalScope.ONCE
            )
        )
        removePendingApprovalLocally(approvalId)
        result
    }

    fun clearAll() {
        syncingSessions.clear()
        _sessions.value = emptyList()
        _timelines.value = emptyMap()
        _globalPendingApprovals.value = emptyMap()
        syncKeepAliveService()
    }

    private fun handleIncomingEvent(event: ParsedWsEvent) {
        val sessionId = event.envelope.sessionId
        val payload = event.payload
        val isReplaying = sessionId != null && syncingSessions.contains(sessionId)

        // 1. Update per-session timeline state if session_id is present.
        if (sessionId != null) {
            var needsResync = false
            _timelines.update { map ->
                val current = map[sessionId] ?: SessionTimelineState(sessionId = sessionId)
                val next = SessionStreamReducer.reduce(current, event)
                needsResync = next.needsResync
                map + (sessionId to next)
            }

            if (needsResync) {
                val lastSeq = _timelines.value[sessionId]?.lastSeq ?: 0L
                syncingSessions.add(sessionId)
                wsClient.subscribeSession(sessionId = sessionId, lastSeq = lastSeq)
            }

            // 2. Handle sync_complete: exit replay mode, reconcile session state once, and catch up if truncated.
            if (payload is SyncCompletePayload) {
                syncingSessions.remove(sessionId)
                val settledTimeline = _timelines.value[sessionId]
                val settledPending = settledTimeline?.pendingApprovals.orEmpty()
                _globalPendingApprovals.update { existing ->
                    existing.filterValues { it.sessionId != sessionId } +
                        settledPending.associateBy { it.approvalId }
                }
                _sessions.update { list ->
                    list.map { session ->
                        if (session.sessionId == sessionId) {
                            session.copy(
                                runState = payload.runState,
                                lastSeq = maxOf(session.lastSeq, payload.latestSeq),
                                pendingApprovals = settledPending.size
                            )
                        } else {
                            session
                        }
                    }
                }
                syncKeepAliveService()
                if (payload.truncated) {
                    appScope.launch {
                        catchUpTruncatedHistory(sessionId, payload.activeStreams)
                    }
                }
                return
            }
        }

        // Skip live notifications and per-event FGS churn while replaying historical WS events.
        if (isReplaying) {
            return
        }

        // 3. Process global events (always pushed across all sessions).
        when (payload) {
            is SessionUpdatedPayload -> {
                if (sessionId != null) {
                    _sessions.update { list ->
                        list.map { session ->
                            if (session.sessionId == sessionId) {
                                session.copy(
                                    runState = payload.runState,
                                    lastSeq = maxOf(session.lastSeq, payload.lastSeq),
                                    pendingApprovals = payload.pendingApprovals,
                                    updatedAt = payload.updatedAt.ifBlank { session.updatedAt }
                                )
                            } else {
                                session
                            }
                        }
                    }
                    syncKeepAliveService()
                }
            }

            is ApprovalRequiredPayload -> {
                val approval = PendingApprovalItem(
                    approvalId = payload.approvalId,
                    sessionId = sessionId.orEmpty(),
                    callId = payload.callId,
                    tool = payload.tool,
                    summary = payload.summary,
                    argsPreview = payload.argsPreview,
                    risk = payload.risk,
                    expiresAt = payload.expiresAt
                )
                _globalPendingApprovals.update { it + (approval.approvalId to approval) }
                if (sessionId != null) {
                    _sessions.update { list ->
                        list.map { session ->
                            if (session.sessionId == sessionId) {
                                session.copy(
                                    runState = RunState.WAITING_APPROVAL,
                                    pendingApprovals = session.pendingApprovals + 1
                                )
                            } else {
                                session
                            }
                        }
                    }
                }
                AgentKeepAliveService.showApprovalNotification(context, approval)
                syncKeepAliveService()
            }

            is ApprovalResolvedPayload -> {
                removePendingApprovalLocally(payload.approvalId)
                AgentKeepAliveService.cancelApprovalNotification(context, payload.approvalId)
                syncKeepAliveService()
            }

            is RunFinishedPayload -> {
                if (sessionId != null) {
                    val newState = when (payload.status) {
                        "completed" -> RunState.IDLE
                        "cancelled" -> RunState.CANCELLED
                        else -> RunState.FAILED
                    }
                    _sessions.update { list ->
                        list.map { session ->
                            if (session.sessionId == sessionId) {
                                session.copy(runState = newState)
                            } else {
                                session
                            }
                        }
                    }
                    val title = _sessions.value.firstOrNull { it.sessionId == sessionId }?.title
                        ?.ifBlank { "Agent Run" } ?: "Agent Run"
                    AgentKeepAliveService.showCompletionNotification(
                        context = context,
                        sessionId = sessionId,
                        sessionTitle = title,
                        status = payload.status,
                        changedFilesCount = payload.changedFilesCount
                    )
                }
                syncKeepAliveService()
            }

            is RunStartedPayload -> {
                if (sessionId != null) {
                    _sessions.update { list ->
                        list.map { session ->
                            if (session.sessionId == sessionId) {
                                session.copy(runState = RunState.RUNNING)
                            } else {
                                session
                            }
                        }
                    }
                }
                syncKeepAliveService()
            }

            else -> Unit
        }
    }

    private suspend fun catchUpTruncatedHistory(
        sessionId: String,
        activeStreams: List<ActiveStreamSnapshot>
    ) {
        try {
            var cursor = _timelines.value[sessionId]?.lastSeq ?: 0L
            var pagesFetched = 0
            val maxPages = 20

            while (pagesFetched < maxPages) {
                val page = runCatching {
                    apiService.listSessionEvents(
                        sessionId = sessionId,
                        afterSeq = cursor,
                        limit = 200
                    )
                }.getOrNull() ?: break

                if (page.events.isEmpty()) break

                _timelines.update { map ->
                    var state = map[sessionId] ?: SessionTimelineState(sessionId = sessionId)
                    for (envelope in page.events) {
                        val decoded = runCatching { envelope.decodePayload(json) }.getOrNull() ?: continue
                        state = SessionStreamReducer.reduce(state, ParsedWsEvent(envelope, decoded))
                    }
                    map + (sessionId to state)
                }

                val nextCursor = page.events.mapNotNull { it.seq }.maxOrNull() ?: break

                if (nextCursor <= cursor) break
                cursor = nextCursor
                pagesFetched++
                if (!page.hasMore && page.events.size < 200) break
            }
        } finally {
            // Re-apply active_streams snapshots after historical replay to guarantee live accuracy
            // and mark initial sync finished.
            _timelines.update { map ->
                val state = map[sessionId] ?: SessionTimelineState(sessionId = sessionId)
                val withStreams = if (activeStreams.isNotEmpty()) {
                    SessionStreamReducer.applyActiveStreams(state, activeStreams)
                } else {
                    state
                }
                map + (sessionId to withStreams.copy(
                    isSyncing = false,
                    syncVersion = withStreams.syncVersion + 1
                ))
            }
        }
    }

    private fun removePendingApprovalLocally(approvalId: String) {
        val removed = _globalPendingApprovals.value[approvalId]
        _globalPendingApprovals.update { it - approvalId }
        if (removed != null) {
            _timelines.update { map ->
                val state = map[removed.sessionId] ?: return@update map
                map + (removed.sessionId to state.copy(
                    pendingApprovals = state.pendingApprovals.filterNot { it.approvalId == approvalId }
                ))
            }
            _sessions.update { list ->
                list.map { s ->
                    if (s.sessionId == removed.sessionId) {
                        s.copy(pendingApprovals = (s.pendingApprovals - 1).coerceAtLeast(0))
                    } else {
                        s
                    }
                }
            }
        }
    }

    private fun syncKeepAliveService() {
        val activeRuns = _sessions.value.count {
            it.runState == RunState.RUNNING || it.runState == RunState.WAITING_APPROVAL
        }
        val timelineActiveRuns = _timelines.value.values.count {
            it.runState == RunState.RUNNING || it.runState == RunState.WAITING_APPROVAL
        }
        val totalActiveRuns = maxOf(activeRuns, timelineActiveRuns)
        val pendingApprovalsCount = maxOf(
            _globalPendingApprovals.value.size,
            _sessions.value.sumOf { it.pendingApprovals }
        )

        AgentKeepAliveService.syncServiceState(
            context = context,
            activeRunsCount = totalActiveRuns,
            pendingApprovalsCount = pendingApprovalsCount
        )
    }
}
