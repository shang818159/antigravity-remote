package com.agyremote.app.ui.workspaces

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.core.storage.PairedHostConfig
import com.agyremote.app.data.dto.DashboardResponse
import com.agyremote.app.data.dto.ModelOptionDto
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionDto
import com.agyremote.app.data.dto.WorkspaceDto
import com.agyremote.app.data.repository.DashboardRepository
import com.agyremote.app.data.repository.PairingRepository
import com.agyremote.app.data.repository.PendingApprovalItem
import com.agyremote.app.data.repository.SessionRepository
import com.agyremote.app.data.repository.WorkspaceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WorkspacesUiState(
    val hostName: String = "",
    val connectionState: WsConnectionState = WsConnectionState.Disconnected,
    val workspaces: List<WorkspaceDto> = emptyList(),
    val filterWorkspaceId: String? = null, // null = 全部项目
    val defaultWorkspaceId: String? = null,
    val sessions: List<SessionDto> = emptyList(),
    val availableModels: List<ModelOptionDto> = emptyList(),
    val defaultModelId: String = "pro",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val showCreateDialog: Boolean = false,
    val pendingApprovalCount: Int = 0
)

@HiltViewModel
class WorkspacesViewModel @Inject constructor(
    private val pairingRepository: PairingRepository,
    private val workspaceRepository: WorkspaceRepository,
    private val sessionRepository: SessionRepository,
    private val dashboardRepository: DashboardRepository
) : ViewModel() {

    private val localState = MutableStateFlow(LocalWorkspacesState())

    val uiState: StateFlow<WorkspacesUiState> = combine(
        pairingRepository.pairedHost,
        sessionRepository.connectionState,
        workspaceRepository.workspaces,
        sessionRepository.sessions,
        sessionRepository.globalPendingApprovals,
        dashboardRepository.dashboard,
        dashboardRepository.preferredModel,
        localState
    ) { values ->
        val pairedHost = values[0] as? PairedHostConfig
        val wsState = values[1] as WsConnectionState
        @Suppress("UNCHECKED_CAST")
        val workspaces = values[2] as List<WorkspaceDto>
        @Suppress("UNCHECKED_CAST")
        val allSessions = values[3] as List<SessionDto>
        @Suppress("UNCHECKED_CAST")
        val pendingApprovals = values[4] as Map<String, PendingApprovalItem>
        val dashboard = values[5] as? DashboardResponse
        val preferredModel = values[6] as? String
        val local = values[7] as LocalWorkspacesState

        val filtered = if (local.filterWorkspaceId != null) {
            allSessions.filter { it.workspaceId == local.filterWorkspaceId }
        } else {
            allSessions
        }

        // Prioritize pending-approval sessions at the top, then running sessions, then most recently updated.
        val sorted = filtered.sortedWith(
            compareBy<SessionDto>(
                {
                    when {
                        it.pendingApprovals > 0 || it.runState == RunState.WAITING_APPROVAL -> 0
                        it.runState == RunState.RUNNING -> 1
                        else -> 2
                    }
                }
            ).thenByDescending { it.updatedAt }
        )

        val approvalCount = maxOf(
            pendingApprovals.size,
            sorted.sumOf { it.pendingApprovals } +
                sorted.count { it.runState == RunState.WAITING_APPROVAL && it.pendingApprovals == 0 }
        )

        val defaultModel = preferredModel?.takeIf { it.isNotBlank() }
            ?: dashboard?.defaultModel?.takeIf { it.isNotBlank() }
            ?: dashboard?.models?.firstOrNull { it.available }?.id
            ?: "pro"

        WorkspacesUiState(
            hostName = pairedHost?.hostName.orEmpty(),
            connectionState = wsState,
            workspaces = workspaces,
            filterWorkspaceId = local.filterWorkspaceId,
            defaultWorkspaceId = local.filterWorkspaceId ?: workspaces.firstOrNull()?.id,
            sessions = sorted,
            availableModels = dashboard?.models.orEmpty(),
            defaultModelId = defaultModel,
            isLoading = local.isLoading,
            errorMessage = local.errorMessage,
            showCreateDialog = local.showCreateDialog,
            pendingApprovalCount = approvalCount
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = WorkspacesUiState(isLoading = true)
    )

    init {
        sessionRepository.ensureConnected()
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            localState.update { it.copy(isLoading = true, errorMessage = null) }
            val wsResult = workspaceRepository.refreshWorkspaces()
            val filterWs = localState.value.filterWorkspaceId
            val sessResult = sessionRepository.refreshSessions(workspaceId = filterWs)
            val err = wsResult.exceptionOrNull()?.message ?: sessResult.exceptionOrNull()?.message
            localState.update { it.copy(isLoading = false, errorMessage = err) }
        }
    }

    fun selectWorkspaceFilter(workspaceId: String?) {
        localState.update { it.copy(filterWorkspaceId = workspaceId) }
        if (workspaceId != null) {
            workspaceRepository.selectWorkspace(workspaceId)
        }
        viewModelScope.launch {
            localState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = sessionRepository.refreshSessions(workspaceId = workspaceId)
            localState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = result.exceptionOrNull()?.message
                )
            }
        }
    }

    fun openCreateDialog() {
        localState.update { it.copy(showCreateDialog = true, errorMessage = null) }
    }

    fun dismissCreateDialog() {
        localState.update { it.copy(showCreateDialog = false) }
    }

    fun dismissError() {
        localState.update { it.copy(errorMessage = null) }
    }

    fun createSession(title: String, model: String, workspaceId: String?, onCreated: (SessionDto) -> Unit) {
        val targetWsId = workspaceId
            ?: localState.value.filterWorkspaceId
            ?: workspaceRepository.workspaces.value.firstOrNull()?.id
            ?: return

        viewModelScope.launch {
            localState.update { it.copy(isLoading = true, showCreateDialog = false, errorMessage = null) }
            val result = sessionRepository.createSession(
                workspaceId = targetWsId,
                title = title,
                model = model
            )
            result.fold(
                onSuccess = { created ->
                    localState.update { it.copy(isLoading = false) }
                    onCreated(created)
                },
                onFailure = { err ->
                    localState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = err.message ?: "创建会话失败"
                        )
                    }
                }
            )
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            val result = sessionRepository.deleteSession(sessionId)
            if (result.isFailure) {
                localState.update {
                    it.copy(errorMessage = result.exceptionOrNull()?.message ?: "删除会话失败")
                }
            }
        }
    }

    private data class LocalWorkspacesState(
        val filterWorkspaceId: String? = null,
        val isLoading: Boolean = false,
        val errorMessage: String? = null,
        val showCreateDialog: Boolean = false
    )
}
