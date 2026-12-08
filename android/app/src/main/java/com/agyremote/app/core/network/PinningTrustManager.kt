package com.agyremote.app.core.network

import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Custom X509TrustManager enforcing strict leaf-certificate SHA-256 pinning for Bridge's
 * self-signed ECDSA TLS certificate (format: "sha256:<64 lowercase hex>" or raw 64 hex).
 *
 * When [expectedPinProvider] returns a non-blank pin, ONLY a server presenting a leaf certificate
 * whose DER-encoded SHA-256 fingerprint matches the expected pin (constant-time comparison) is
 * accepted. When the pin is null/blank (e.g. Tailscale-only mode with CA-issued `tailscale cert`),
 * verification delegates strictly to the Android system default TrustManager.
 */
class PinningTrustManager(
    private val expectedPinProvider: () -> String?,
    private val systemTrustManager: X509TrustManager = defaultSystemTrustManager()
) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        systemTrustManager.checkClientTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("Server certificate chain is empty")
        }
        val expectedRaw = expectedPinProvider()?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedRaw == null) {
            // Tailscale CA-signed certificate fallback: strictly use system trust anchors.
            systemTrustManager.checkServerTrusted(chain, authType)
            return
        }

        val expectedHex = normalizePinHex(expectedRaw)
            ?: throw CertificateException("Invalid cert_sha256 format: expected 64 hex characters")

        val leafCert = chain[0]
        leafCert.checkValidity()

        val actualHex = sha256Hex(leafCert)
        if (!constantTimeEquals(expectedHex, actualHex)) {
            throw CertificateException(
                "Certificate pin mismatch: expected sha256:$expectedHex but server presented sha256:$actualHex"
            )
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = systemTrustManager.acceptedIssuers

    companion object {
        private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

        fun normalizePinHex(pin: String): String? {
            val stripped = pin.trim()
                .lowercase()
                .removePrefix("sha256:")
                .replace(":", "")
            return stripped.takeIf { HEX_64_REGEX.matches(it) }
        }

        fun formatPin(cert: X509Certificate): String = "sha256:${sha256Hex(cert)}"

        fun sha256Hex(cert: X509Certificate): String = sha256Hex(cert.encoded)

        fun sha256Hex(derBytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(derBytes)
            val chars = CharArray(digest.size * 2)
            val hexDigits = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = hexDigits[v ushr 4]
                chars[i * 2 + 1] = hexDigits[v and 0x0F]
            }
            return String(chars)
        }

        fun matchesPin(cert: X509Certificate, expectedPin: String): Boolean {
            val expectedHex = normalizePinHex(expectedPin) ?: return false
            return constantTimeEquals(expectedHex, sha256Hex(cert))
        }

        fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) {
                diff = diff or (a[i].code xor b[i].code)
            }
            return diff == 0
        }

        fun defaultSystemTrustManager(): X509TrustManager {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            return factory.trustManagers
                .filterIsInstance<X509TrustManager>()
                .firstOrNull()
                ?: throw IllegalStateException("No default X509TrustManager found")
        }
    }
}

/**
 * HostnameVerifier bound to the pinned leaf certificate.
 *
 * When a `cert_sha256` pin is active, it verifies that the TLS session's peer leaf certificate
 * still matches the exact pinned SHA-256 fingerprint (allowing LAN / Tailscale IP endpoints
 * whose IP may have rotated after cert generation while preventing MITM).
 * When no pin is active, it delegates to OkHttp's default RFC 2818 hostname verification.
 */
class PinnedHostnameVerifier(
    private val expectedPinProvider: () -> String?,
    private val expectedHostProvider: () -> String? = { null },
    private val fallbackVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
) : HostnameVerifier {

    override fun verify(hostname: String, session: SSLSession): Boolean {
        val expectedRaw = expectedPinProvider()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fallbackVerifier.verify(hostname, session)

        val expectedHost = expectedHostProvider()?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedHost != null && !hostname.equals(expectedHost, ignoreCase = true)) {
            return false
        }

        val peerCerts = try {
            session.peerCertificates
        } catch (_: SSLPeerUnverifiedException) {
            return false
        }
        val leaf = peerCerts.firstOrNull() as? X509Certificate ?: return false
        return PinningTrustManager.matchesPin(leaf, expectedRaw)
    }
}

/**
 * Helper to apply TLS certificate pinning to any OkHttpClient.Builder (used for both
 * the main Hilt OkHttpClient and ephemeral pairing-probe clients).
 */
object TlsPinningConfig {
    fun applyPinning(
        builder: OkHttpClient.Builder,
        expectedPinProvider: () -> String?,
        expectedHostProvider: () -> String? = { null }
    ): OkHttpClient.Builder {
        val trustManager = PinningTrustManager(expectedPinProvider)
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
        val hostnameVerifier = PinnedHostnameVerifier(
            expectedPinProvider = expectedPinProvider,
            expectedHostProvider = expectedHostProvider
        )
        return builder
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(hostnameVerifier)
    }
}
