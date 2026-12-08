package com.agyremote.app.di

import com.agyremote.app.BuildConfig
import com.agyremote.app.core.network.AgyApiService
import com.agyremote.app.core.network.AuthInterceptor
import com.agyremote.app.core.network.TlsPinningConfig
import com.agyremote.app.core.storage.SecurePrefs
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    private const val PLACEHOLDER_BASE_URL = "https://localhost.invalid/"
    private const val WS_PING_INTERVAL_SECONDS = 25L

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @OptIn(ExperimentalSerializationApi::class)
    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        classDiscriminator = "type"
        isLenient = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        securePrefs: SecurePrefs,
        authInterceptor: AuthInterceptor
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(authInterceptor)

        if (BuildConfig.DEBUG) {
            builder.addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.BASIC
                    redactHeader("Authorization")
                }
            )
        }

        TlsPinningConfig.applyPinning(
            builder = builder,
            expectedPinProvider = { securePrefs.getPairedHost()?.certSha256 },
            expectedHostProvider = { securePrefs.getPairedHost()?.endpoint?.toHttpUrlOrNull()?.host }
        )

        return builder.build()
    }

    /**
     * Dedicated OkHttpClient for `/ws/v1/stream`:
     * - RFC 6455 transport-layer Ping every 25s (aligned with Bridge Uvicorn ws_ping_interval=25)
     * - No readTimeout (long-lived stream; liveness enforced via Ping/Pong frames)
     * - Same strict leaf-certificate SHA-256 pinning
     */
    @Provides
    @Singleton
    @Named("wsOkHttpClient")
    fun provideWsOkHttpClient(
        securePrefs: SecurePrefs
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(WS_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)

        TlsPinningConfig.applyPinning(
            builder = builder,
            expectedPinProvider = { securePrefs.getPairedHost()?.certSha256 },
            expectedHostProvider = { securePrefs.getPairedHost()?.endpoint?.toHttpUrlOrNull()?.host }
        )

        return builder.build()
    }

    /**
     * Dedicated OkHttpClient for public internet requests (e.g. GitHub Releases OTA updates):
     * - Uses standard Android system CA trust store (NOT Bridge self-signed cert pinning)
     * - Does not attach Bridge Authorization headers
     * - Follows HTTPS redirects for GitHub release asset CDN downloads
     */
    @Provides
    @Singleton
    @Named("publicOkHttpClient")
    fun providePublicOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(
        okHttpClient: OkHttpClient,
        json: Json
    ): Retrofit {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(PLACEHOLDER_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    fun provideAgyApiService(retrofit: Retrofit): AgyApiService =
        retrofit.create(AgyApiService::class.java)
}
