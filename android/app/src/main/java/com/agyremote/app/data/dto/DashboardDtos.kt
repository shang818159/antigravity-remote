package com.agyremote.app.data.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Shared contract for `GET /api/v1/dashboard` aligned with PC Bridge v2.
 */
@Serializable
data class DashboardResponse(
    @SerialName("host_name") val hostName: String = "",
    @SerialName("adapter") val adapter: String = "",
    @SerialName("online") val online: Boolean = true,
    @SerialName("network_mode") val networkMode: String = "局域网直连 · TLS 加密",
    @SerialName("active_runs") val activeRuns: Int = 0,
    @SerialName("pending_approvals") val pendingApprovals: Int = 0,
    @SerialName("default_model") val defaultModel: String = "",
    @SerialName("quota_pools") val quotaPools: List<QuotaPoolDto> = emptyList(),
    @SerialName("quota_details") val quotaDetails: List<QuotaDetailDto> = emptyList(),
    @SerialName("models") val models: List<ModelOptionDto> = emptyList(),
    @SerialName("heatmap_26w") val heatmap26w: List<List<Int>> = emptyList(),
    @SerialName("stats") val stats: DashboardStatsDto = DashboardStatsDto()
)

@Serializable
data class QuotaPoolDto(
    @SerialName("id") val id: String = "",
    @SerialName("name") val name: String = "",
    @SerialName("status_label") val statusLabel: String = "充裕",
    @SerialName("five_hour_pct") val fiveHourPct: Int = 0,
    @SerialName("weekly_pct") val weeklyPct: Int = 0,
    @SerialName("reset_hint") val resetHint: String = ""
)

@Serializable
data class QuotaDetailDto(
    @SerialName("model_id") val modelId: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("pool") val pool: String = "",
    @SerialName("remaining_pct") val remainingPct: Int = 0,
    @SerialName("reset_at") val resetAt: String = ""
)

@Serializable
data class ModelOptionDto(
    @SerialName("id") val id: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("tier") val tier: String = "",
    @SerialName("pool") val pool: String = "",
    @SerialName("available") val available: Boolean = true
)

@Serializable
data class DashboardStatsDto(
    @SerialName("session_count") val sessionCount: Int = 0,
    @SerialName("model_calls") val modelCalls: Int = 0,
    @SerialName("total_tokens") val totalTokens: Long = 0L,
    @SerialName("active_days") val activeDays: Int = 0,
    @SerialName("cache_hit_pct") val cacheHitPct: Int = 0,
    @SerialName("hp_books") val hpBooks: Int = 0
)
