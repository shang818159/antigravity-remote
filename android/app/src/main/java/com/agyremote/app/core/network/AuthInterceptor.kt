package com.agyremote.app.core.network

import com.agyremote.app.core.storage.SecurePrefs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dynamically rewrites Retrofit's placeholder base URL to the currently paired HTTPS Bridge
 * endpoint and injects the `Authorization: Bearer <token>` header for all authenticated routes.
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val securePrefs: SecurePrefs
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val paired = securePrefs.getPairedHost()
            ?: throw IOException("No paired Antigravity Bridge host configured")

        val baseUrl = paired.endpoint.toHttpUrlOrNull()
            ?: throw IOException("Invalid paired Bridge endpoint: ${paired.endpoint}")

        if (!baseUrl.isHttps) {
            throw IOException("Cleartext HTTP endpoints are forbidden; HTTPS is required")
        }

        val targetUrlBuilder = original.url.newBuilder()
            .scheme("https")
            .host(baseUrl.host)
            .port(baseUrl.port)

        // Preserve any base path prefix configured on the paired endpoint.
        val baseSegments = baseUrl.encodedPathSegments.filter { it.isNotEmpty() }
        if (baseSegments.isNotEmpty()) {
            val existingSegments = original.url.encodedPathSegments.filter { it.isNotEmpty() }
            val joined = (baseSegments + existingSegments).joinToString(prefix = "/", separator = "/")
            targetUrlBuilder.encodedPath(joined)
        }

        val targetUrl = targetUrlBuilder.build()
        val requestBuilder = original.newBuilder().url(targetUrl)

        val path = targetUrl.encodedPath
        val requiresAuth = !path.endsWith("/api/v1/health") && !path.endsWith("/api/v1/pair")
        if (requiresAuth && paired.accessToken.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${paired.accessToken}")
        }

        return chain.proceed(requestBuilder.build())
    }
}
