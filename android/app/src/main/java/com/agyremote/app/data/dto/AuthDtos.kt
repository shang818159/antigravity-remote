package com.agyremote.app.data.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class QrPairingPayload(
    @SerialName("v") val v: Int = 1,
    @SerialName("host_name") val hostName: String,
    @SerialName("endpoints") val endpoints: List<String>,
    @SerialName("cert_sha256") val certSha256: String? = null,
    @SerialName("pair_code") val pairCode: String,
    @SerialName("expires_at") val expiresAt: String = ""
)

@Serializable
data class HealthResponse(
    @SerialName("status") val status: String = "ok",
    @SerialName("bridge_version") val bridgeVersion: String = "",
    @SerialName("host_name") val hostName: String = "",
    @SerialName("sdk_status") val sdkStatus: String = "ready",
    @SerialName("cert_sha256") val certSha256: String? = null
)

@Serializable
data class PairRequest(
    @SerialName("pair_code") val pairCode: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("platform") val platform: String = "android"
)

@Serializable
data class PairResponse(
    @SerialName("device_id") val deviceId: String,
    @SerialName("access_token") val accessToken: String,
    @SerialName("host_name") val hostName: String,
    @SerialName("bridge_version") val bridgeVersion: String = ""
)

@Serializable
data class ErrorResponse(
    @SerialName("error") val error: ErrorDetail
)

@Serializable
data class ErrorDetail(
    @SerialName("code") val code: String,
    @SerialName("message") val message: String,
    @SerialName("details") val details: JsonObject? = null
)

object ApiErrorCode {
    const val UNAUTHORIZED = "UNAUTHORIZED"
    const val PAIR_CODE_INVALID = "PAIR_CODE_INVALID"
    const val PATH_FORBIDDEN = "PATH_FORBIDDEN"
    const val WORKSPACE_NOT_FOUND = "WORKSPACE_NOT_FOUND"
    const val SESSION_NOT_FOUND = "SESSION_NOT_FOUND"
    const val APPROVAL_NOT_FOUND = "APPROVAL_NOT_FOUND"
    const val APPROVAL_ALREADY_RESOLVED = "APPROVAL_ALREADY_RESOLVED"
    const val RUN_IN_PROGRESS = "RUN_IN_PROGRESS"
    const val PAIR_CODE_EXPIRED = "PAIR_CODE_EXPIRED"
    const val PAIR_RATE_LIMITED = "PAIR_RATE_LIMITED"
    const val AGENT_RUNTIME_ERROR = "AGENT_RUNTIME_ERROR"
    const val BAD_REQUEST = "BAD_REQUEST"
}
