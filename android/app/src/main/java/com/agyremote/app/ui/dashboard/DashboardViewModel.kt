package com.agyremote.app.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.core.storage.PairedHostConfig
import com.agyremote.app.data.dto.DashboardResponse
import com.agyremote.app.data.dto.DashboardStatsDto
import com.agyremote.app.data.dto.ModelOptionDto
import com.agyremote.app.data.dto.QuotaDetailDto
import com.agyremote.app.data.dto.QuotaPoolDto
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionDto
import com.agyremote.app.data.dto.WorkspaceDto
import com.agyremote.app.data.repository.DashboardRepository
import com.agyremote.app.data.repository.PairingRepository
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

enum class DashboardSubTab {
    OVERVIEW,
    MODELS,
    QUOTA
}

enum class DashboardTimeRange(val apiValue: String, val label: String) {
    ALL("all", "全部"),
    DAYS_30("30d", "30 天"),
    DAYS_7("7d", "7 天")
}

data class QuickCommandTemplate(
    val title: String,
    val description: String,
    val prompt: String
)

data class DashboardUiState(
    val hostName: String = "Antigravity 主机",
    val isOnline: Boolean = true,
    val connectionState: WsConnectionState = WsConnectionState.Disconnected,
    val networkMode: String = "局域网直连 · TLS 加密",
    val activeRuns: Int = 0,
    val pendingApprovals: Int = 0,
    val subTab: DashboardSubTab = DashboardSubTab.OVERVIEW,
    val timeRange: DashboardTimeRange = DashboardTimeRange.ALL,
    val workspaces: List<WorkspaceDto> = emptyList(),
    val selectedWorkspaceId: String? = null, // null = 全部项目
    val includeArchived: Boolean = false,
    val quotaPools: List<QuotaPoolDto> = emptyList(),
    val quotaDetails: List<QuotaDetailDto> = emptyList(),
    val models: List<ModelOptionDto> = emptyList(),
    val selectedModelId: String = "pro",
    val selectedModelDisplay: String = "Gemini",
    val selectedModelTier: String = "",
    val heatmap26w: List<List<Int>> = List(26) { List(7) { 0 } },
    val stats: DashboardStatsDto = DashboardStatsDto(),
    val promptInput: String = "",
    val isLoading: Boolean = false,
    val isLaunchingChat: Boolean = false,
    val errorMessage: String? = null
)

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val pairingRepository: PairingRepository,
    private val workspaceRepository: WorkspaceRepository,
    private val sessionRepository: SessionRepository,
    private val dashboardRepository: DashboardRepository
) : ViewModel() {

    private val localState = MutableStateFlow(LocalDashboardState())

    val quickCommands: List<QuickCommandTemplate> = listOf(
        QuickCommandTemplate(
            title = "项目架构速览",
            description = "梳理核心目录、模块职责与入口文件",
            prompt = "请快速分析当前项目的目录结构、核心模块与运行入口，并用简明中文总结。"
        ),
        QuickCommandTemplate(
            title = "审查近期变更",
            description = "检查当前 Git diff 中的潜在问题与改进建议",
            prompt = "请检查当前工作区的 Git 未提交变更，重点排查逻辑缺陷、边界情况与安全隐患。"
        ),
        QuickCommandTemplate(
            title = "运行测试并排错",
            description = "执行自动化测试套件并定位失败原因",
            prompt = "请运行当前项目的测试套件；如果有失败用例，分析根因并给出修复方案。"
        ),
        QuickCommandTemplate(
            title = "排查待办与风险",
            description = "扫描 TODO/FIXME 及高风险代码路径",
            prompt = "请帮我梳理当前仓库中关键的 TODO、潜在技术债和优先值得优化的地方。"
        )
    )

    val uiState: StateFlow<DashboardUiState> = combine(
        pairingRepository.pairedHost,
        sessionRepository.connectionState,
        workspaceRepository.workspaces,
        sessionRepository.sessions,
        dashboardRepository.dashboard,
        dashboardRepository.preferredModel,
        localState
    ) { values ->
        val pairedHost = values[0] as? PairedHostConfig
        val wsState = values[1] as WsConnectionState
        @Suppress("UNCHECKED_CAST")
        val workspaces = values[2] as List<WorkspaceDto>
        @Suppress("UNCHECKED_CAST")
        val sessions = values[3] as List<SessionDto>
        val dash = values[4] as? DashboardResponse
        val preferredModel = values[5] as? String
        val local = values[6] as LocalDashboardState

        val liveActiveRuns = sessions.count { it.runState == RunState.RUNNING }
        val livePendingApprovals = sessions.sumOf { it.pendingApprovals } +
            sessions.count { it.runState == RunState.WAITING_APPROVAL && it.pendingApprovals == 0 }

        val effectiveActiveRuns = maxOf(dash?.activeRuns ?: 0, liveActiveRuns)
        val effectivePendingApprovals = maxOf(dash?.pendingApprovals ?: 0, livePendingApprovals)

        val models = dash?.models.orEmpty()
        val chosenModelId = preferredModel?.takeIf { it.isNotBlank() }
            ?: dash?.defaultModel?.takeIf { it.isNotBlank() }
            ?: models.firstOrNull { it.available }?.id
            ?: "pro"

        val matchedModel = models.firstOrNull { it.id == chosenModelId }
        val modelDisplay = matchedModel?.displayName?.ifBlank { chosenModelId }
            ?: formatFallbackModelName(chosenModelId)
        val modelTier = matchedModel?.tier.orEmpty()

        val resolvedOnline = when {
            wsState == WsConnectionState.Connected -> true
            dash != null -> dash.online
            else -> false
        }

        val resolvedHost = dash?.hostName?.takeIf { it.isNotBlank() }
            ?: pairedHost?.hostName?.takeIf { it.isNotBlank() }
            ?: "Antigravity 主机"

        DashboardUiState(
            hostName = resolvedHost,
            isOnline = resolvedOnline,
            connectionState = wsState,
            networkMode = dash?.networkMode?.takeIf { it.isNotBlank() } ?: "局域网直连 · TLS 加密",
            activeRuns = effectiveActiveRuns,
            pendingApprovals = effectivePendingApprovals,
            subTab = local.subTab,
            timeRange = local.timeRange,
            workspaces = workspaces,
            selectedWorkspaceId = local.selectedWorkspaceId,
            includeArchived = local.includeArchived,
            quotaPools = dash?.quotaPools.orEmpty(),
            quotaDetails = dash?.quotaDetails.orEmpty(),
            models = models,
            selectedModelId = chosenModelId,
            selectedModelDisplay = modelDisplay,
            selectedModelTier = modelTier,
            heatmap26w = normalizeHeatmap(dash?.heatmap26w),
            stats = dash?.stats ?: DashboardStatsDto(sessionCount = sessions.size),
            promptInput = local.promptInput,
            isLoading = local.isLoading,
            isLaunchingChat = local.isLaunchingChat,
            errorMessage = local.errorMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(isLoading = true)
    )

    init {
        sessionRepository.ensureConnected()
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            localState.update { it.copy(isLoading = true, errorMessage = null) }
            val current = localState.value
            val wsResult = workspaceRepository.refreshWorkspaces()
            val dashResult = dashboardRepository.refreshDashboard(
                range = current.timeRange.apiValue,
                workspaceId = current.selectedWorkspaceId,
                includeArchived = current.includeArchived
            )
            sessionRepository.refreshSessions(
                workspaceId = current.selectedWorkspaceId,
                includeArchived = current.includeArchived
            )
            val err = dashResult.exceptionOrNull()?.message ?: wsResult.exceptionOrNull()?.message
            localState.update { it.copy(isLoading = false, errorMessage = err) }
        }
    }

    fun selectSubTab(tab: DashboardSubTab) {
        localState.update { it.copy(subTab = tab) }
    }

    fun selectTimeRange(range: DashboardTimeRange) {
        if (localState.value.timeRange == range) return
        localState.update { it.copy(timeRange = range) }
        refreshDashboardOnly()
    }

    fun selectWorkspaceFilter(workspaceId: String?) {
        if (localState.value.selectedWorkspaceId == workspaceId) return
        localState.update { it.copy(selectedWorkspaceId = workspaceId) }
        refreshDashboardOnly()
    }

    fun toggleIncludeArchived() {
        localState.update { it.copy(includeArchived = !it.includeArchived) }
        refreshDashboardOnly()
    }

    fun selectModel(modelId: String) {
        dashboardRepository.selectPreferredModel(modelId)
    }

    fun onPromptInputChange(value: String) {
        localState.update { it.copy(promptInput = value, errorMessage = null) }
    }

    fun applyQuickCommand(prompt: String) {
        localState.update { it.copy(promptInput = prompt, errorMessage = null) }
    }

    fun dismissError() {
        localState.update { it.copy(errorMessage = null) }
    }

    fun launchNewChat(onNavigateToChat: (sessionId: String, workspaceId: String) -> Unit) {
        val state = uiState.value
        val prompt = state.promptInput.trim()
        if (prompt.isEmpty() || state.isLaunchingChat) return

        val targetWorkspaceId = state.selectedWorkspaceId
            ?: state.workspaces.firstOrNull()?.id
            ?: workspaceRepository.selectedWorkspaceId.value

        if (targetWorkspaceId.isNullOrBlank()) {
            localState.update { it.copy(errorMessage = "桌面端尚未配置可用工作区，请先刷新或检查 Bridge 配置") }
            return
        }

        val modelId = state.selectedModelId.ifBlank { dashboardRepository.resolveEffectiveModelId() }
        val autoTitle = prompt.lineSequence().firstOrNull().orEmpty().trim().take(36)

        viewModelScope.launch {
            localState.update { it.copy(isLaunchingChat = true, errorMessage = null) }
            val createdResult = sessionRepository.createSession(
                workspaceId = targetWorkspaceId,
                title = autoTitle,
                model = modelId
            )
            createdResult.fold(
                onSuccess = { created ->
                    sessionRepository.ensureConnected()
                    sessionRepository.subscribeSession(created.sessionId)
                    sessionRepository.sendPrompt(created.sessionId, prompt)
                    localState.update { it.copy(isLaunchingChat = false, promptInput = "") }
                    onNavigateToChat(created.sessionId, created.workspaceId)
                },
                onFailure = { err ->
                    localState.update {
                        it.copy(
                            isLaunchingChat = false,
                            errorMessage = err.message ?: "创建新对话失败，请检查桌面端连接"
                        )
                    }
                }
            )
        }
    }

    private fun refreshDashboardOnly() {
        viewModelScope.launch {
            localState.update { it.copy(isLoading = true, errorMessage = null) }
            val current = localState.value
            val result = dashboardRepository.refreshDashboard(
                range = current.timeRange.apiValue,
                workspaceId = current.selectedWorkspaceId,
                includeArchived = current.includeArchived
            )
            localState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = result.exceptionOrNull()?.message
                )
            }
        }
    }

    private fun normalizeHeatmap(raw: List<List<Int>>?): List<List<Int>> {
        if (raw.isNullOrEmpty()) return List(26) { List(7) { 0 } }
        val weeks = raw.takeLast(26).map { week ->
            val clipped = week.take(7).map { it.coerceAtLeast(0) }
            if (clipped.size < 7) clipped + List(7 - clipped.size) { 0 } else clipped
        }
        return if (weeks.size < 26) {
            List(26 - weeks.size) { List(7) { 0 } } + weeks
        } else {
            weeks
        }
    }

    private fun formatFallbackModelName(modelId: String): String = when (modelId.lowercase()) {
        "pro" -> "Gemini Pro"
        "flash" -> "Gemini Flash"
        else -> modelId
    }

    private data class LocalDashboardState(
        val subTab: DashboardSubTab = DashboardSubTab.OVERVIEW,
        val timeRange: DashboardTimeRange = DashboardTimeRange.ALL,
        val selectedWorkspaceId: String? = null,
        val includeArchived: Boolean = false,
        val promptInput: String = "",
        val isLoading: Boolean = false,
        val isLaunchingChat: Boolean = false,
        val errorMessage: String? = null
    )
}
