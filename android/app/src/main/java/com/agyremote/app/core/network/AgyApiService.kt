package com.agyremote.app.core.network

import com.agyremote.app.data.dto.CreateSessionRequest
import com.agyremote.app.data.dto.DashboardResponse
import com.agyremote.app.data.dto.DeleteSessionResponse
import com.agyremote.app.data.dto.GitDiffResponse
import com.agyremote.app.data.dto.GitStatusResponse
import com.agyremote.app.data.dto.HealthResponse
import com.agyremote.app.data.dto.PairRequest
import com.agyremote.app.data.dto.PairResponse
import com.agyremote.app.data.dto.ResolveApprovalRequest
import com.agyremote.app.data.dto.ResolveApprovalResponse
import com.agyremote.app.data.dto.SessionDto
import com.agyremote.app.data.dto.SessionEventsResponse
import com.agyremote.app.data.dto.SessionsResponse
import com.agyremote.app.data.dto.WorkspacesResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * V1 REST API contract matching protocol v1.1 Section 5.2.
 */
interface AgyApiService {

    @GET("api/v1/health")
    suspend fun health(): HealthResponse

    @POST("api/v1/pair")
    suspend fun pair(@Body request: PairRequest): PairResponse

    @GET("api/v1/dashboard")
    suspend fun getDashboard(
        @Query("range") range: String = "all",
        @Query("workspace_id") workspaceId: String? = null,
        @Query("include_archived") includeArchived: Boolean = false
    ): DashboardResponse

    @GET("api/v1/workspaces")
    suspend fun listWorkspaces(): WorkspacesResponse

    @GET("api/v1/workspaces/{ws_id}/git/status")
    suspend fun getGitStatus(
        @Path("ws_id") workspaceId: String
    ): GitStatusResponse

    @GET("api/v1/workspaces/{ws_id}/git/diff")
    suspend fun getGitDiff(
        @Path("ws_id") workspaceId: String,
        @Query("path") relativePath: String
    ): GitDiffResponse

    @GET("api/v1/sessions")
    suspend fun listSessions(
        @Query("workspace_id") workspaceId: String? = null,
        @Query("limit") limit: Int = 50,
        @Query("include_archived") includeArchived: Boolean? = null
    ): SessionsResponse

    @POST("api/v1/sessions")
    suspend fun createSession(
        @Body request: CreateSessionRequest
    ): SessionDto

    @GET("api/v1/sessions/{session_id}")
    suspend fun getSession(
        @Path("session_id") sessionId: String
    ): SessionDto

    @DELETE("api/v1/sessions/{session_id}")
    suspend fun deleteSession(
        @Path("session_id") sessionId: String
    ): Response<DeleteSessionResponse>

    @GET("api/v1/sessions/{session_id}/events")
    suspend fun listSessionEvents(
        @Path("session_id") sessionId: String,
        @Query("after_seq") afterSeq: Long = 0L,
        @Query("limit") limit: Int = 200
    ): SessionEventsResponse

    @POST("api/v1/approvals/{approval_id}/resolve")
    suspend fun resolveApproval(
        @Path("approval_id") approvalId: String,
        @Body request: ResolveApprovalRequest
    ): ResolveApprovalResponse
}
