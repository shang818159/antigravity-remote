package com.agyremote.app.data.repository

import com.agyremote.app.core.network.AgyApiService
import com.agyremote.app.core.storage.SecurePrefs
import com.agyremote.app.data.dto.DashboardResponse
import com.agyremote.app.data.dto.DashboardStatsDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repository backing the Antigravity Dashboard (`GET /api/v1/dashboard`) and user default model selection.
 * Gracefully degrades to a safe empty dashboard state when talking to older V1 Bridges that do not yet
 * implement `/api/v1/dashboard`.
 */
@Singleton
class DashboardRepository @Inject constructor(
    private val apiService: AgyApiService,
    private val securePrefs: SecurePrefs
) {
    private val _dashboard = MutableStateFlow<DashboardResponse?>(null)
    val dashboard: StateFlow<DashboardResponse?> = _dashboard.asStateFlow()

    val preferredModel: StateFlow<String?> = securePrefs.preferredModel

    suspend fun refreshDashboard(
        range: String = "all",
        workspaceId: String? = null,
        includeArchived: Boolean = false
    ): Result<DashboardResponse> = runCatching {
        try {
            val response = apiService.getDashboard(
                range = range,
                workspaceId = workspaceId,
                includeArchived = includeArchived
            )
            _dashboard.value = response
            response
        } catch (http: HttpException) {
            if (http.code() == 404 || http.code() == 501) {
                // Backward-compatible graceful fallback for Bridges without /api/v1/dashboard.
                val fallback = buildFallbackDashboard()
                _dashboard.value = fallback
                fallback
            } else {
                throw http
            }
        }
    }

    fun selectPreferredModel(modelId: String) {
        securePrefs.savePreferredModel(modelId)
    }

    fun resolveEffectiveModelId(): String {
        val saved = securePrefs.getPreferredModel()
        if (!saved.isNullOrBlank()) return saved
        val dash = _dashboard.value
        if (dash != null) {
            if (dash.defaultModel.isNotBlank()) return dash.defaultModel
            dash.models.firstOrNull { it.available }?.id?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return "pro"
    }

    fun clearCache() {
        _dashboard.value = null
    }

    private fun buildFallbackDashboard(): DashboardResponse {
        val host = securePrefs.getPairedHost()?.hostName.orEmpty().ifBlank { "Antigravity 主机" }
        return DashboardResponse(
            hostName = host,
            online = true,
            networkMode = "局域网直连 · TLS 加密",
            heatmap26w = List(26) { List(7) { 0 } },
            stats = DashboardStatsDto()
        )
    }
}
