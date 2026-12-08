package com.agyremote.app.core.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class PairedHostConfig(
    val endpoint: String,
    val certSha256: String?,
    val deviceId: String,
    val accessToken: String,
    val hostName: String
)

enum class ReaderFontScale(
    val key: String,
    val scale: Float,
    val labelZh: String,
    val percentLabel: String
) {
    COMPACT("compact", 0.9f, "紧凑", "90%"),
    STANDARD("standard", 1.0f, "标准", "100%"),
    COMFORTABLE("comfortable", 1.15f, "舒适", "115%");

    fun next(): ReaderFontScale = when (this) {
        COMPACT -> STANDARD
        STANDARD -> COMFORTABLE
        COMFORTABLE -> COMPACT
    }

    companion object {
        fun fromKey(key: String?): ReaderFontScale =
            entries.firstOrNull { it.key == key } ?: STANDARD
    }
}

/**
 * Single-host credential & TLS certificate pin storage backed by EncryptedSharedPreferences.
 * V1 purposefully avoids Room DB for credentials/metadata.
 */
@Singleton
class SecurePrefs @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val _pairedHost = MutableStateFlow(readConfig())
    val pairedHost: StateFlow<PairedHostConfig?> = _pairedHost.asStateFlow()

    private val _preferredModel = MutableStateFlow(prefs.getString(KEY_PREFERRED_MODEL, null)?.takeIf { it.isNotBlank() })
    val preferredModel: StateFlow<String?> = _preferredModel.asStateFlow()

    private val _readerFontScale = MutableStateFlow(
        ReaderFontScale.fromKey(prefs.getString(KEY_READER_FONT_SCALE, null))
    )
    val readerFontScale: StateFlow<ReaderFontScale> = _readerFontScale.asStateFlow()

    fun getPairedHost(): PairedHostConfig? = _pairedHost.value

    fun isPaired(): Boolean = _pairedHost.value != null

    fun getPreferredModel(): String? = _preferredModel.value

    fun getReaderFontScale(): ReaderFontScale = _readerFontScale.value

    fun saveReaderFontScale(scale: ReaderFontScale) {
        prefs.edit().putString(KEY_READER_FONT_SCALE, scale.key).apply()
        _readerFontScale.value = scale
    }

    fun savePreferredModel(modelId: String?) {
        val normalized = modelId?.trim()?.takeIf { it.isNotEmpty() }
        prefs.edit().apply {
            if (normalized != null) {
                putString(KEY_PREFERRED_MODEL, normalized)
            } else {
                remove(KEY_PREFERRED_MODEL)
            }
        }.apply()
        _preferredModel.value = normalized
    }

    fun savePairedHost(config: PairedHostConfig) {
        val normalizedEndpoint = config.endpoint.trim().trimEnd('/')
        require(normalizedEndpoint.startsWith("https://", ignoreCase = true)) {
            "Only HTTPS endpoints are permitted"
        }
        prefs.edit()
            .putString(KEY_ENDPOINT, normalizedEndpoint)
            .putString(KEY_CERT_SHA256, config.certSha256?.trim()?.lowercase())
            .putString(KEY_DEVICE_ID, config.deviceId)
            .putString(KEY_ACCESS_TOKEN, config.accessToken)
            .putString(KEY_HOST_NAME, config.hostName)
            .apply()
        _pairedHost.value = config.copy(
            endpoint = normalizedEndpoint,
            certSha256 = config.certSha256?.trim()?.lowercase()
        )
    }

    fun clear() {
        prefs.edit().clear().apply()
        _pairedHost.value = null
        _preferredModel.value = null
        _readerFontScale.value = ReaderFontScale.STANDARD
    }

    private fun readConfig(): PairedHostConfig? {
        val endpoint = prefs.getString(KEY_ENDPOINT, null)?.takeIf { it.isNotBlank() } ?: return null
        val token = prefs.getString(KEY_ACCESS_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return null
        val deviceId = prefs.getString(KEY_DEVICE_ID, null).orEmpty()
        val hostName = prefs.getString(KEY_HOST_NAME, null).orEmpty()
        val certSha256 = prefs.getString(KEY_CERT_SHA256, null)?.takeIf { it.isNotBlank() }
        return PairedHostConfig(
            endpoint = endpoint,
            certSha256 = certSha256,
            deviceId = deviceId,
            accessToken = token,
            hostName = hostName
        )
    }

    private companion object {
        const val PREFS_FILE = "agy_remote_secure_prefs"
        const val KEY_ENDPOINT = "paired_endpoint"
        const val KEY_CERT_SHA256 = "paired_cert_sha256"
        const val KEY_DEVICE_ID = "paired_device_id"
        const val KEY_ACCESS_TOKEN = "paired_access_token"
        const val KEY_HOST_NAME = "paired_host_name"
        const val KEY_PREFERRED_MODEL = "preferred_default_model"
        const val KEY_READER_FONT_SCALE = "reader_font_scale"
    }
}
