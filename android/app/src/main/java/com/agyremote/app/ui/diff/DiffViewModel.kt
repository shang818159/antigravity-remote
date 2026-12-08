package com.agyremote.app.ui.diff

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agyremote.app.data.dto.GitDiffResponse
import com.agyremote.app.data.dto.GitStatusResponse
import com.agyremote.app.data.repository.WorkspaceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DiffUiState(
    val workspaceId: String = "",
    val isLoadingStatus: Boolean = false,
    val status: GitStatusResponse? = null,
    val selectedPath: String? = null,
    val isLoadingDiff: Boolean = false,
    val currentDiff: GitDiffResponse? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class DiffViewModel @Inject constructor(
    private val workspaceRepository: WorkspaceRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(DiffUiState())
    val uiState: StateFlow<DiffUiState> = _uiState.asStateFlow()

    fun loadStatus(workspaceId: String) {
        if (workspaceId.isBlank()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    workspaceId = workspaceId,
                    isLoadingStatus = true,
                    errorMessage = null
                )
            }
            val result = workspaceRepository.fetchGitStatus(workspaceId)
            result.fold(
                onSuccess = { gitStatus ->
                    _uiState.update {
                        it.copy(
                            isLoadingStatus = false,
                            status = gitStatus,
                            errorMessage = null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingStatus = false,
                            errorMessage = err.message ?: "加载 Git 状态失败"
                        )
                    }
                }
            )
        }
    }

    fun selectFile(relativePath: String) {
        val wsId = _uiState.value.workspaceId
        if (wsId.isBlank()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedPath = relativePath,
                    isLoadingDiff = true,
                    currentDiff = null,
                    errorMessage = null
                )
            }
            val result = workspaceRepository.fetchGitDiff(wsId, relativePath)
            result.fold(
                onSuccess = { diff ->
                    _uiState.update {
                        it.copy(
                            isLoadingDiff = false,
                            currentDiff = diff
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingDiff = false,
                            errorMessage = err.message ?: "加载 $relativePath 的差异失败"
                        )
                    }
                }
            )
        }
    }

    fun clearSelectedFile() {
        _uiState.update {
            it.copy(selectedPath = null, currentDiff = null, errorMessage = null)
        }
    }
}
