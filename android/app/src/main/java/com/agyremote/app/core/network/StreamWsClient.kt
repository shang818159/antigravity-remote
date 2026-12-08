package com.agyremote.app.core.network

import com.agyremote.app.core.storage.SecurePrefs
import com.agyremote.app.data.dto.ApprovalScope
import com.agyremote.app.data.dto.ApproveToolMessage
import com.agyremote.app.data.dto.CancelRunMessage
import com.agyremote.app.data.dto.ClientWsMessage
import com.agyremote.app.data.dto.SendPromptMessage
import com.agyremote.app.data.dto.ServerWsPayload
import com.agyremote.app.data.dto.SubscribeSessionMessage
import com.agyremote.app.data.dto.UnsubscribeSessionMessage
import com.agyremote.app.data.dto.WsEnvelope
import com.agyremote.app.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.math.min
import kotlin.random.Random

sealed interface WsConnectionState {
    data object Disconnected : WsConnectionState
    data object Connecting : WsConnectionState
    data object Connected : WsConnectionState
    data class Reconnecting(val attempt: Int, val delayMs: Long, val reason: String? = null) : WsConnectionState
}

data class ParsedWsEvent(
    val envelope: WsEnvelope,
    val payload: ServerWsPayload
)

/**
 * Single host-level WebSocket client for `/ws/v1/stream`.
 *
 * - Authenticates via HTTP Upgrade `Authorization: Bearer <token>` header (never URL query).
 * - Uses OkHttp RFC 6455 control-frame pings (`pingInterval = 25s`, configured on the injected client).
 * - Reconnects with exponential backoff (`1s -> 2s -> 4s -> 8s -> 16s -> max 30s` + jitter) and
 *   automatically re-subscribes the active session using the latest known `last_seq`.
 */
@Singleton
class StreamWsClient @Inject constructor(
    @Named("wsOkHttpClient") private val okHttpClient: OkHttpClient,
    private val securePrefs: SecurePrefs,
    private val json: Json,
    @ApplicationScope private val appScope: CoroutineScope
) {
    private val _connectionState = MutableStateFlow<WsConnectionState>(WsConnectionState.Disconnected)
    val connectionState: StateFlow<WsConnectionState> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<ParsedWsEvent>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.SUSPEND
    )
    val events: SharedFlow<ParsedWsEvent> = _events.asSharedFlow()

    private val activeSocket = AtomicReference<WebSocket?>(null)
    private val shouldStayConnected = AtomicBoolean(false)
    private val reconnectAttempt = AtomicInteger(0)
    private val subscribedSessionId = AtomicReference<String?>(null)
    private val lastSeqProvider = AtomicReference<(String) -> Long>({ 0L })

    @Volatile
    private var reconnectJob: Job? = null

    fun setLastSeqProvider(provider: (String) -> Long) {
        lastSeqProvider.set(provider)
    }

    fun connect() {
        val paired = securePrefs.getPairedHost() ?: return
        shouldStayConnected.set(true)
        if (_connectionState.value is WsConnectionState.Connected ||
            _connectionState.value is WsConnectionState.Connecting
        ) {
            return
        }
        reconnectJob?.cancel()
        openSocket(paired.endpoint, paired.accessToken)
    }

    fun disconnect() {
        shouldStayConnected.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectAttempt.set(0)
        activeSocket.getAndSet(null)?.close(NORMAL_CLOSURE_CODE, "Client disconnect")
        _connectionState.value = WsConnectionState.Disconnected
    }

    fun subscribeSession(sessionId: String, lastSeq: Long) {
        subscribedSessionId.set(sessionId)
        if (_connectionState.value is WsConnectionState.Connected) {
            sendMessage(SubscribeSessionMessage(sessionId = sessionId, lastSeq = lastSeq))
        } else {
            connect()
        }
    }

    fun unsubscribeSession(sessionId: String) {
        if (subscribedSessionId.compareAndSet(sessionId, null)) {
            sendMessage(UnsubscribeSessionMessage(sessionId = sessionId))
        }
    }

    fun sendPrompt(sessionId: String, clientMsgId: String, text: String): Boolean {
        return sendMessage(
            SendPromptMessage(
                sessionId = sessionId,
                clientMsgId = clientMsgId,
                text = text
            )
        )
    }

    fun cancelRun(sessionId: String, runId: String? = null): Boolean {
        return sendMessage(CancelRunMessage(sessionId = sessionId, runId = runId))
    }

    fun approveTool(approvalId: String, decision: String): Boolean {
        return sendMessage(
            ApproveToolMessage(
                approvalId = approvalId,
                decision = decision,
                scope = ApprovalScope.ONCE
            )
        )
    }

    fun sendMessage(message: ClientWsMessage): Boolean {
        val ws = activeSocket.get() ?: return false
        val encoded = json.encodeToString(ClientWsMessage.serializer(), message)
        return ws.send(encoded)
    }

    private fun openSocket(httpsEndpoint: String, accessToken: String) {
        val wsUrl = buildWssUrl(httpsEndpoint) ?: run {
            _connectionState.value = WsConnectionState.Disconnected
            return
        }
        _connectionState.value = WsConnectionState.Connecting

        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $accessToken")
            .build()

        val ws = okHttpClient.newWebSocket(request, SocketListener())
        activeSocket.getAndSet(ws)?.cancel()
    }

    private fun scheduleReconnect(reason: String?) {
        if (!shouldStayConnected.get()) {
            _connectionState.value = WsConnectionState.Disconnected
            return
        }
        val paired = securePrefs.getPairedHost() ?: run {
            _connectionState.value = WsConnectionState.Disconnected
            return
        }

        val attempt = reconnectAttempt.incrementAndGet()
        val delayMs = computeBackoffDelayMs(attempt)
        _connectionState.value = WsConnectionState.Reconnecting(
            attempt = attempt,
            delayMs = delayMs,
            reason = reason
        )

        reconnectJob?.cancel()
        reconnectJob = appScope.launch {
            delay(delayMs)
            if (shouldStayConnected.get()) {
                openSocket(paired.endpoint, paired.accessToken)
            }
        }
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (activeSocket.get() !== webSocket) return
            reconnectAttempt.set(0)
            _connectionState.value = WsConnectionState.Connected

            // Re-subscribe active session on every (re)connect using latest seq.
            val currentSession = subscribedSessionId.get()
            if (currentSession != null) {
                val seq = lastSeqProvider.get().invoke(currentSession)
                sendMessage(SubscribeSessionMessage(sessionId = currentSession, lastSeq = seq))
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (activeSocket.get() !== webSocket) return
            val parsed = runCatching {
                val envelope = json.decodeFromString(WsEnvelope.serializer(), text)
                val payload = envelope.decodePayload(json)
                ParsedWsEvent(envelope = envelope, payload = payload)
            }.getOrNull() ?: return

            appScope.launch {
                _events.emit(parsed)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE_CODE, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (activeSocket.compareAndSet(webSocket, null)) {
                if (code == UNAUTHORIZED_CLOSE_CODE) {
                    shouldStayConnected.set(false)
                    _connectionState.value = WsConnectionState.Disconnected
                    return
                }
                scheduleReconnect(reason.ifBlank { "Closed ($code)" })
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (activeSocket.compareAndSet(webSocket, null)) {
                // Stop retrying immediately if token was rejected/revoked (401/403 pre-accept reject).
                if (response?.code == 401 || response?.code == 403) {
                    shouldStayConnected.set(false)
                    _connectionState.value = WsConnectionState.Disconnected
                    return
                }
                scheduleReconnect(t.message ?: "Connection failed")
            }
        }
    }

    companion object {
        private const val NORMAL_CLOSURE_CODE = 1000
        private const val UNAUTHORIZED_CLOSE_CODE = 4401
        private const val BASE_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L

        fun buildWssUrl(httpsEndpoint: String): String? {
            val httpUrl = httpsEndpoint.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
            if (!httpUrl.isHttps) return null
            val basePath = httpUrl.encodedPath.trimEnd('/')
            val portPart = if (httpUrl.port == 443) "" else ":${httpUrl.port}"
            return "wss://${httpUrl.host}$portPart$basePath/ws/v1/stream"
        }

        fun computeBackoffDelayMs(attempt: Int, jitterFraction: Double = Random.nextDouble(-0.2, 0.2)): Long {
            val shift = (attempt - 1).coerceIn(0, 5)
            val exp = min(BASE_BACKOFF_MS shl shift, MAX_BACKOFF_MS)
            val jittered = (exp * (1.0 + jitterFraction)).toLong()
            return jittered.coerceIn(500L, MAX_BACKOFF_MS)
        }
    }
}
