package com.agyremote.app.data.repository

import com.agyremote.app.core.network.AgyApiService
import com.agyremote.app.data.dto.GitDiffResponse
import com.agyremote.app.data.dto.GitStatusResponse
import com.agyremote.app.data.dto.WorkspaceDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory StateFlow repository for whitelisted PC workspaces and read-only Git status/diff.
 */
@Singleton
class WorkspaceRepository @Inject constructor(
    private val apiService: AgyApiService
) {
    private val _workspaces = MutableStateFlow<List<WorkspaceDto>>(emptyList())
    val workspaces: StateFlow<List<WorkspaceDto>> = _workspaces.asStateFlow()

    private val _selectedWorkspaceId = MutableStateFlow<String?>(null)
    val selectedWorkspaceId: StateFlow<String?> = _selectedWorkspaceId.asStateFlow()

    private val _gitStatusByWorkspace = MutableStateFlow<Map<String, GitStatusResponse>>(emptyMap())
    val gitStatusByWorkspace: StateFlow<Map<String, GitStatusResponse>> = _gitStatusByWorkspace.asStateFlow()

    suspend fun refreshWorkspaces(): Result<List<WorkspaceDto>> = runCatching {
        val list = apiService.listWorkspaces().workspaces
        _workspaces.value = list
        if (_selectedWorkspaceId.value == null || list.none { it.id == _selectedWorkspaceId.value }) {
            _selectedWorkspaceId.value = list.firstOrNull()?.id
        }
        list
    }

    fun selectWorkspace(workspaceId: String) {
        _selectedWorkspaceId.value = workspaceId
    }

    suspend fun fetchGitStatus(workspaceId: String): Result<GitStatusResponse> = runCatching {
        val status = apiService.getGitStatus(workspaceId)
        _gitStatusByWorkspace.value = _gitStatusByWorkspace.value + (workspaceId to status)
        status
    }

    suspend fun fetchGitDiff(workspaceId: String, relativePath: String): Result<GitDiffResponse> =
        runCatching {
            apiService.getGitDiff(workspaceId = workspaceId, relativePath = relativePath)
        }

    fun clearCache() {
        _workspaces.value = emptyList()
        _selectedWorkspaceId.value = null
        _gitStatusByWorkspace.value = emptyMap()
    }
}
