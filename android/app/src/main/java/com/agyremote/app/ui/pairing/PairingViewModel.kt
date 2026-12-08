package com.agyremote.app.ui.pairing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agyremote.app.data.repository.PairingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class PairingMode {
    QR_AND_JSON,
    MANUAL_FIELDS
}

data class PairingUiState(
    val mode: PairingMode = PairingMode.QR_AND_JSON,
    val pastedJson: String = "",
    val manualEndpoint: String = "https://",
    val manualPairCode: String = "",
    val manualCertSha256: String = "",
    val isLoading: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isPairedSuccess: Boolean = false
)

@HiltViewModel
class PairingViewModel @Inject constructor(
    private val pairingRepository: PairingRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(PairingUiState())
    val uiState: StateFlow<PairingUiState> = _uiState.asStateFlow()

    fun setMode(mode: PairingMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null) }
    }

    fun onPastedJsonChange(value: String) {
        _uiState.update { it.copy(pastedJson = value, errorMessage = null) }
    }

    fun onManualEndpointChange(value: String) {
        _uiState.update { it.copy(manualEndpoint = value, errorMessage = null) }
    }

    fun onManualPairCodeChange(value: String) {
        _uiState.update { it.copy(manualPairCode = value, errorMessage = null) }
    }

    fun onManualCertSha256Change(value: String) {
        _uiState.update { it.copy(manualCertSha256 = value, errorMessage = null) }
    }

    fun onScanError(message: String) {
        _uiState.update { it.copy(errorMessage = message, statusMessage = null) }
    }

    fun pairFromQrJson(rawJson: String) {
        val parsed = pairingRepository.parseQrJson(rawJson)
        if (parsed.isFailure) {
            _uiState.update {
                it.copy(
                    errorMessage = parsed.exceptionOrNull()?.message ?: "配对 JSON 格式无效",
                    statusMessage = null
                )
            }
            return
        }

        val payload = parsed.getOrThrow()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    pastedJson = rawJson,
                    isLoading = true,
                    errorMessage = null,
                    statusMessage = "正在探测 ${payload.endpoints.size} 个 HTTPS 地址..."
                )
            }
            val result = pairingRepository.pairWithPayload(payload)
            result.fold(
                onSuccess = { paired ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            statusMessage = "已成功配对：${paired.hostConfig.hostName}",
                            errorMessage = null,
                            isPairedSuccess = true
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            statusMessage = null,
                            errorMessage = err.message ?: "配对失败，请检查网络或配对码"
                        )
                    }
                }
            )
        }
    }

    fun pairManually() {
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    errorMessage = null,
                    statusMessage = "正在通过 HTTPS 检查 Bridge 健康状态..."
                )
            }
            val result = pairingRepository.pairManually(
                endpoint = state.manualEndpoint,
                pairCode = state.manualPairCode,
                certSha256 = state.manualCertSha256
            )
            result.fold(
                onSuccess = { paired ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            statusMessage = "已成功配对：${paired.hostConfig.hostName}",
                            errorMessage = null,
                            isPairedSuccess = true
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            statusMessage = null,
                            errorMessage = err.message ?: "手动配对失败"
                        )
                    }
                }
            )
        }
    }
}
