package com.agyremote.app.data.repository

import android.os.Build
import com.agyremote.app.core.network.StreamWsClient
import com.agyremote.app.core.network.TlsPinningConfig
import com.agyremote.app.core.storage.PairedHostConfig
import com.agyremote.app.core.storage.SecurePrefs
import com.agyremote.app.data.dto.ErrorResponse
import com.agyremote.app.data.dto.HealthResponse
import com.agyremote.app.data.dto.PairRequest
import com.agyremote.app.data.dto.PairResponse
import com.agyremote.app.data.dto.QrPairingPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class PairingResult(
    val hostConfig: PairedHostConfig,
    val bridgeVersion: String
)

@Singleton
class PairingRepository @Inject constructor(
    private val securePrefs: SecurePrefs,
    private val streamWsClient: StreamWsClient,
    private val json: Json
) {
    val pairedHost: StateFlow<PairedHostConfig?> = securePrefs.pairedHost

    fun isPaired(): Boolean = securePrefs.isPaired()

    fun parseQrJson(rawJson: String): Result<QrPairingPayload> = runCatching {
        val payload = json.decodeFromString(QrPairingPayload.serializer(), rawJson.trim())
        require(payload.endpoints.isNotEmpty()) { "QR payload contains no endpoints" }
        require(payload.pairCode.isNotBlank()) { "QR payload contains empty pair_code" }
        payload.endpoints.forEach { ep ->
            require(ep.trim().startsWith("https://", ignoreCase = true)) {
                "Only HTTPS endpoints are allowed (found: $ep)"
            }
        }
        payload
    }

    /**
     * Probes each HTTPS endpoint in priority order via `GET /api/v1/health` using an ephemeral
     * certificate-pinned client, then exchanges `pair_code` at `POST /api/v1/pair`.
     */
    suspend fun pairWithPayload(
        payload: QrPairingPayload,
        deviceName: String = defaultDeviceName()
    ): Result<PairingResult> = withContext(Dispatchers.IO) {
        runCatching {
            val httpsEndpoints = payload.endpoints
                .map { it.trim().trimEnd('/') }
                .filter { it.startsWith("https://", ignoreCase = true) }

            require(httpsEndpoints.isNotEmpty()) {
                "No valid HTTPS endpoints provided. Cleartext HTTP is disabled."
            }

            var chosenEndpoint: String? = null
            var lastProbeError: Throwable? = null

            for (candidate in httpsEndpoints) {
                val client = buildPinnedProbeClient(candidate, payload.certSha256)
                val probeResult = probeHealth(client, candidate)
                if (probeResult.isSuccess) {
                    chosenEndpoint = candidate
                    break
                } else {
                    lastProbeError = probeResult.exceptionOrNull()
                }
            }

            val endpoint = chosenEndpoint
                ?: throw IOException(
                    "Unable to reach any Bridge endpoint (${lastProbeError?.message ?: "network unreachable"})",
                    lastProbeError
                )

            val client = buildPinnedProbeClient(endpoint, payload.certSha256)
            val pairResponse = executePair(
                client = client,
                endpoint = endpoint,
                request = PairRequest(
                    pairCode = payload.pairCode.trim(),
                    deviceName = deviceName,
                    platform = "android"
                )
            )

            val hostConfig = PairedHostConfig(
                endpoint = endpoint,
                certSha256 = payload.certSha256?.trim()?.lowercase(),
                deviceId = pairResponse.deviceId,
                accessToken = pairResponse.accessToken,
                hostName = pairResponse.hostName.ifBlank { payload.hostName }
            )
            securePrefs.savePairedHost(hostConfig)
            streamWsClient.connect()

            PairingResult(
                hostConfig = hostConfig,
                bridgeVersion = pairResponse.bridgeVersion
            )
        }
    }

    suspend fun pairManually(
        endpoint: String,
        pairCode: String,
        certSha256: String?,
        hostName: String = "PC Bridge"
    ): Result<PairingResult> {
        val normalized = endpoint.trim().trimEnd('/')
        if (!normalized.startsWith("https://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Endpoint must use https:// (cleartext HTTP is disabled)"))
        }
        if (pairCode.isBlank()) {
            return Result.failure(IllegalArgumentException("Pair code is required"))
        }
        val payload = QrPairingPayload(
            v = 1,
            hostName = hostName,
            endpoints = listOf(normalized),
            certSha256 = certSha256?.trim()?.takeIf { it.isNotEmpty() },
            pairCode = pairCode.trim()
        )
        return pairWithPayload(payload)
    }

    fun unpair() {
        streamWsClient.disconnect()
        securePrefs.clear()
    }

    private fun buildPinnedProbeClient(endpoint: String, certSha256: String?): OkHttpClient {
        val host = endpoint.toHttpUrlOrNull()?.host
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)

        TlsPinningConfig.applyPinning(
            builder = builder,
            expectedPinProvider = { certSha256 },
            expectedHostProvider = { host }
        )
        return builder.build()
    }

    private fun probeHealth(client: OkHttpClient, endpoint: String): Result<HealthResponse> = runCatching {
        val request = Request.Builder()
            .url("$endpoint/api/v1/health")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Health check failed (${response.code}): ${extractErrorMessage(bodyStr)}")
            }
            if (bodyStr.isBlank()) {
                HealthResponse()
            } else {
                json.decodeFromString(HealthResponse.serializer(), bodyStr)
            }
        }
    }

    private fun executePair(
        client: OkHttpClient,
        endpoint: String,
        request: PairRequest
    ): PairResponse {
        val bodyJson = json.encodeToString(PairRequest.serializer(), request)
        val httpRequest = Request.Builder()
            .url("$endpoint/api/v1/pair")
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(httpRequest).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(extractErrorMessage(bodyStr, response.code))
            }
            return json.decodeFromString(PairResponse.serializer(), bodyStr)
        }
    }

    private fun extractErrorMessage(body: String, code: Int? = null): String {
        val parsed = runCatching {
            json.decodeFromString(ErrorResponse.serializer(), body)
        }.getOrNull()
        return if (parsed != null) {
            "[${parsed.error.code}] ${parsed.error.message}"
        } else if (code != null) {
            "HTTP $code: ${body.ifBlank { "Pairing failed" }}"
        } else {
            body.ifBlank { "Request failed" }
        }
    }

    private fun defaultDeviceName(): String {
        val model = Build.MODEL.orEmpty().trim()
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        return when {
            model.isBlank() -> "Android Device"
            manufacturer.isNotBlank() && !model.startsWith(manufacturer, ignoreCase = true) ->
                "$manufacturer $model"
            else -> model
        }
    }
}
