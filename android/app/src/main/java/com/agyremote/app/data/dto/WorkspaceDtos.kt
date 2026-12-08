package com.agyremote.app.data.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class WorkspaceDto(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("root_path") val rootPath: String = "",
    @SerialName("is_git_repo") val isGitRepo: Boolean = false,
    @SerialName("git_branch") val gitBranch: String? = null,
    @SerialName("changed_files_count") val changedFilesCount: Int = 0
)

@Serializable
data class WorkspacesResponse(
    @SerialName("workspaces") val workspaces: List<WorkspaceDto> = emptyList()
)

@Serializable
data class GitFileStatusDto(
    @SerialName("path") val path: String,
    @SerialName("status") val status: String,
    @SerialName("additions") val additions: Int = 0,
    @SerialName("deletions") val deletions: Int = 0,
    @SerialName("is_binary") val isBinary: Boolean = false
)

@Serializable
data class GitStatusResponse(
    @SerialName("workspace_id") val workspaceId: String,
    @SerialName("branch") val branch: String = "",
    @SerialName("ahead") val ahead: Int = 0,
    @SerialName("behind") val behind: Int = 0,
    @SerialName("files") val files: List<GitFileStatusDto> = emptyList()
)

@Serializable
data class GitDiffResponse(
    @SerialName("workspace_id") val workspaceId: String,
    @SerialName("path") val path: String,
    @SerialName("is_binary") val isBinary: Boolean = false,
    @SerialName("truncated") val truncated: Boolean = false,
    @SerialName("max_bytes") val maxBytes: Int = 131_072,
    @SerialName("total_bytes") val totalBytes: Int = 0,
    @SerialName("diff") val diff: String = ""
)
