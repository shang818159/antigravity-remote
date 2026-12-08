package com.agyremote.app.ui.settings

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agyremote.app.BuildConfig
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.core.storage.PairedHostConfig
import com.agyremote.app.core.storage.ReaderFontScale
import com.agyremote.app.core.storage.SecurePrefs
import com.agyremote.app.core.update.OtaState
import com.agyremote.app.core.update.ReleaseInfo
import com.agyremote.app.core.update.UpdateManager
import com.agyremote.app.data.dto.DashboardResponse
import com.agyremote.app.data.dto.ModelOptionDto
import com.agyremote.app.data.repository.DashboardRepository
import com.agyremote.app.data.repository.PairingRepository
import com.agyremote.app.data.repository.SessionRepository
import com.agyremote.app.data.repository.WorkspaceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.io.File
import javax.inject.Inject

data class SettingsUiState(
    val hostName: String = "",
    val endpoint: String = "",
    val deviceId: String = "",
    val certSha256: String? = null,
    val connectionState: WsConnectionState = WsConnectionState.Disconnected,
    val selectedModelId: String = "pro",
    val selectedModelDisplay: String = "Gemini Pro",
    val availableModels: List<ModelOptionDto> = emptyList(),
    val readerFontScale: ReaderFontScale = ReaderFontScale.STANDARD,
    val appVersion: String = BuildConfig.VERSION_NAME,
    val otaState: OtaState = OtaState()
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val pairingRepository: PairingRepository,
    private val sessionRepository: SessionRepository,
    private val workspaceRepository: WorkspaceRepository,
    private val dashboardRepository: DashboardRepository,
    private val securePrefs: SecurePrefs,
    private val updateManager: UpdateManager
) : ViewModel() {

    val uiState: StateFlow<SettingsUiState> = combine(
        pairingRepository.pairedHost,
        sessionRepository.connectionState,
        dashboardRepository.dashboard,
        dashboardRepository.preferredModel,
        securePrefs.readerFontScale,
        updateManager.state
    ) { values ->
        val host = values[0] as? PairedHostConfig
        val conn = values[1] as WsConnectionState
        val dash = values[2] as? DashboardResponse
        val preferred = values[3] as? String
        val fontScale = values[4] as ReaderFontScale
        val ota = values[5] as OtaState

        val models = dash?.models.orEmpty()
        val effectiveModelId = preferred?.takeIf { it.isNotBlank() }
            ?: dash?.defaultModel?.takeIf { it.isNotBlank() }
            ?: models.firstOrNull { it.available }?.id
            ?: "pro"
        val display = models.firstOrNull { it.id == effectiveModelId }?.displayName?.ifBlank { effectiveModelId }
            ?: effectiveModelId

        SettingsUiState(
            hostName = host?.hostName.orEmpty().ifBlank { "未命名主机" },
            endpoint = host?.endpoint.orEmpty(),
            deviceId = host?.deviceId.orEmpty(),
            certSha256 = host?.certSha256,
            connectionState = conn,
            selectedModelId = effectiveModelId,
            selectedModelDisplay = display,
            availableModels = models,
            readerFontScale = fontScale,
            appVersion = BuildConfig.VERSION_NAME,
            otaState = ota
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            readerFontScale = securePrefs.getReaderFontScale(),
            otaState = updateManager.state.value
        )
    )

    fun selectDefaultModel(modelId: String) {
        dashboardRepository.selectPreferredModel(modelId)
    }

    fun selectReaderFontScale(scale: ReaderFontScale) {
        securePrefs.saveReaderFontScale(scale)
    }

    fun reconnect() {
        sessionRepository.ensureConnected()
    }

    fun checkForUpdate() {
        updateManager.checkForUpdateInteractive()
    }

    fun startUpdateDownload(release: ReleaseInfo) {
        updateManager.startDownload(release)
    }

    fun refreshInstallPermission() {
        updateManager.refreshInstallPermission()
    }

    fun buildInstallIntent(apkFile: File): Intent =
        updateManager.buildInstallIntent(apkFile)

    fun buildUnknownSourcesSettingsIntent(): Intent =
        updateManager.buildUnknownSourcesSettingsIntent()

    fun unpair(onUnpaired: () -> Unit) {
        sessionRepository.clearAll()
        workspaceRepository.clearCache()
        dashboardRepository.clearCache()
        pairingRepository.unpair()
        onUnpaired()
    }
}
