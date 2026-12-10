package com.agyremote.app.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.core.storage.ReaderFontScale
import com.agyremote.app.core.storage.SecurePrefs
import com.agyremote.app.data.dto.ApprovalDecision
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionDto
import com.agyremote.app.data.dto.SessionSource
import com.agyremote.app.data.repository.ChatTimelineItem
import com.agyremote.app.data.repository.DashboardRepository
import com.agyremote.app.data.repository.PendingApprovalItem
import com.agyremote.app.data.repository.SessionRepository
import com.agyremote.app.data.repository.SessionTimelineState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChatUiState(
    val sessionId: String = "",
    val workspaceId: String = "",
    val title: String = "智能体会话",
    val source: String = SessionSource.AGY,
    val model: String = "",
    val isReadOnly: Boolean = false,
    val runState: String = RunState.IDLE,
    val connectionState: WsConnectionState = WsConnectionState.Disconnected,
    val items: List<ChatTimelineItem> = emptyList(),
    val pendingApprovals: List<PendingApprovalItem> = emptyList(),
    val promptInput: String = "",
    val isCreatingWritable: Boolean = false,
    val readerFontScale: ReaderFontScale = ReaderFontScale.STANDARD,
    val userSentTrigger: Int = 0,
    val isSyncing: Boolean = false,
    val syncVersion: Int = 0,
    val errorMessage: String? = null
) {
    val isBusy: Boolean
        get() = runState == RunState.RUNNING || runState == RunState.WAITING_APPROVAL
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val sessionRepository: SessionRepository,
    private val dashboardRepository: DashboardRepository,
    private val securePrefs: SecurePrefs
) : ViewModel() {

    private val activeSessionId = MutableStateFlow("")
    private val localWorkspaceId = MutableStateFlow("")
    private val promptInput = MutableStateFlow("")
    private val transientError = MutableStateFlow<String?>(null)
    private val creatingWritable = MutableStateFlow(false)
    private val userSentTrigger = MutableStateFlow(0)

    val uiState: StateFlow<ChatUiState> = combine(
        activeSessionId,
        localWorkspaceId,
        sessionRepository.sessions,
        sessionRepository.timelines,
        sessionRepository.connectionState,
        promptInput,
        transientError,
        creatingWritable,
        securePrefs.readerFontScale,
        userSentTrigger
    ) { values ->
        val sid = values[0] as String
        val fallbackWsId = values[1] as String
        @Suppress("UNCHECKED_CAST")
        val sessions = values[2] as List<SessionDto>
        @Suppress("UNCHECKED_CAST")
        val timelines = values[3] as Map<String, SessionTimelineState>
        val conn = values[4] as WsConnectionState
        val input = values[5] as String
        val err = values[6] as String?
        val isCreating = values[7] as Boolean
        val fontScale = values[8] as ReaderFontScale
        val sentTrigger = values[9] as Int

        val sessionMeta = sessions.firstOrNull { it.sessionId == sid }
        val timeline = timelines[sid]

        ChatUiState(
            sessionId = sid,
            workspaceId = sessionMeta?.workspaceId?.ifBlank { fallbackWsId } ?: fallbackWsId,
            title = sessionMeta?.title?.ifBlank { "智能体会话" } ?: "智能体会话",
            source = sessionMeta?.source ?: SessionSource.AGY,
            model = sessionMeta?.model.orEmpty(),
            isReadOnly = sessionMeta?.readOnly ?: false,
            runState = timeline?.runState ?: sessionMeta?.runState ?: RunState.IDLE,
            connectionState = conn,
            items = timeline?.items.orEmpty(),
            pendingApprovals = timeline?.pendingApprovals.orEmpty(),
            promptInput = input,
            isCreatingWritable = isCreating,
            readerFontScale = fontScale,
            userSentTrigger = sentTrigger,
            isSyncing = timeline?.isSyncing ?: false,
            syncVersion = timeline?.syncVersion ?: 0,
            errorMessage = err ?: timeline?.lastError
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState(readerFontScale = securePrefs.getReaderFontScale())
    )

    fun bindSession(sessionId: String, workspaceId: String) {
        if (sessionId.isBlank() || activeSessionId.value == sessionId) return
        val previous = activeSessionId.value
        if (previous.isNotBlank()) {
            sessionRepository.unsubscribeSession(previous)
        }
        activeSessionId.value = sessionId
        transientError.value = null
        sessionRepository.clearSessionError(sessionId)
        if (workspaceId.isNotBlank()) {
            localWorkspaceId.value = workspaceId
        }
        sessionRepository.ensureConnected()
        sessionRepository.subscribeSession(sessionId)
        viewModelScope.launch {
            sessionRepository.getSession(sessionId)
        }
    }

    fun setReaderFontScale(scale: ReaderFontScale) {
        securePrefs.saveReaderFontScale(scale)
    }

    fun onPromptChange(value: String) {
        promptInput.value = value
        transientError.value = null
    }

    fun sendPrompt() {
        val current = uiState.value
        if (current.isReadOnly) {
            transientError.value = "该会话为桌面端同步记录（只读），请新建对话后发送指令"
            return
        }
        val sid = activeSessionId.value
        val text = promptInput.value.trim()
        if (sid.isBlank() || text.isEmpty()) return

        val sent = sessionRepository.sendPrompt(sid, text)
        if (sent) {
            promptInput.value = ""
            transientError.value = null
            sessionRepository.clearSessionError(sid)
            userSentTrigger.update { it + 1 }
        } else {
            transientError.value = "暂未连接到桌面端 Bridge，正在自动重连..."
            sessionRepository.ensureConnected()
        }
    }

    fun startNewSessionInWorkspace(onCreated: (sessionId: String, workspaceId: String) -> Unit) {
        val wsId = uiState.value.workspaceId
        if (wsId.isBlank() || creatingWritable.value) return
        viewModelScope.launch {
            creatingWritable.value = true
            transientError.value = null
            val model = dashboardRepository.resolveEffectiveModelId()
            val res = sessionRepository.createSession(
                workspaceId = wsId,
                title = "延续：${uiState.value.title}".take(36),
                model = model
            )
            creatingWritable.value = false
            res.fold(
                onSuccess = { created -> onCreated(created.sessionId, created.workspaceId) },
                onFailure = { err ->
                    transientError.value = err.message ?: "新建可对话会话失败"
                }
            )
        }
    }

    fun cancelRun() {
        val sid = activeSessionId.value
        if (sid.isBlank()) return
        val sent = sessionRepository.cancelRun(sid)
        if (!sent) {
            transientError.value = "当前处于断开状态，无法发送取消请求"
        }
    }

    fun allowApprovalOnce(approvalId: String) {
        resolveApproval(approvalId, ApprovalDecision.ALLOW)
    }

    fun denyApproval(approvalId: String) {
        resolveApproval(approvalId, ApprovalDecision.DENY)
    }

    private fun resolveApproval(approvalId: String, decision: String) {
        val sentOverWs = sessionRepository.resolveApprovalViaWs(approvalId, decision)
        if (!sentOverWs) {
            viewModelScope.launch {
                val res = sessionRepository.resolveApprovalViaRest(approvalId, decision)
                if (res.isFailure) {
                    transientError.value = res.exceptionOrNull()?.message ?: "提交审批决定失败"
                }
            }
        }
    }

    fun dismissError() {
        transientError.update { null }
        val sid = activeSessionId.value
        if (sid.isNotBlank()) {
            sessionRepository.clearSessionError(sid)
        }
    }

    override fun onCleared() {
        val sid = activeSessionId.value
        if (sid.isNotBlank()) {
            sessionRepository.unsubscribeSession(sid)
        }
        super.onCleared()
    }
}
