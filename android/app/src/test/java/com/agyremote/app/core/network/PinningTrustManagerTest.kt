package com.agyremote.app.core.network

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

class PinningTrustManagerTest {

    private fun fakeCert(derContent: String): X509Certificate {
        val cert = mockk<X509Certificate>()
        every { cert.encoded } returns derContent.toByteArray(Charsets.UTF_8)
        justRun { cert.checkValidity() }
        return cert
    }

    @Test
    fun `normalizePinHex accepts sha256 prefix, raw hex, and colon format`() {
        val expected = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        assertEquals(expected, PinningTrustManager.normalizePinHex("sha256:$expected"))
        assertEquals(expected, PinningTrustManager.normalizePinHex("SHA256:${expected.uppercase()}"))
        assertEquals(expected, PinningTrustManager.normalizePinHex(expected))
        assertNull(PinningTrustManager.normalizePinHex("sha256:nothex"))
        assertNull(PinningTrustManager.normalizePinHex("sha256:1234"))
    }

    @Test
    fun `checkServerTrusted accepts matching pinned leaf certificate`() {
        val cert = fakeCert("bridge-self-signed-ecdsa-cert-v1")
        val pin = PinningTrustManager.formatPin(cert)
        val systemTm = mockk<X509TrustManager>(relaxed = true)

        val tm = PinningTrustManager(
            expectedPinProvider = { pin },
            systemTrustManager = systemTm
        )

        tm.checkServerTrusted(arrayOf(cert), "ECDHE_ECDSA")
        verify(exactly = 0) { systemTm.checkServerTrusted(any(), any()) }
    }

    @Test(expected = CertificateException::class)
    fun `checkServerTrusted rejects mismatched certificate fingerprint`() {
        val cert = fakeCert("attacker-cert")
        val expectedCert = fakeCert("legitimate-bridge-cert")
        val expectedPin = PinningTrustManager.formatPin(expectedCert)
        val systemTm = mockk<X509TrustManager>(relaxed = true)

        val tm = PinningTrustManager(
            expectedPinProvider = { expectedPin },
            systemTrustManager = systemTm
        )

        tm.checkServerTrusted(arrayOf(cert), "ECDHE_ECDSA")
    }

    @Test
    fun `checkServerTrusted delegates to system trust manager when pin is null`() {
        val cert = fakeCert("tailscale-ca-cert")
        val systemTm = mockk<X509TrustManager>(relaxed = true)

        val tm = PinningTrustManager(
            expectedPinProvider = { null },
            systemTrustManager = systemTm
        )

        tm.checkServerTrusted(arrayOf(cert), "ECDHE_ECDSA")
        verify(exactly = 1) { systemTm.checkServerTrusted(any(), eq("ECDHE_ECDSA")) }
    }

    @Test
    fun `PinnedHostnameVerifier verifies pinned leaf cert on IP endpoints`() {
        val cert = fakeCert("lan-bridge-cert")
        val otherCert = fakeCert("other-cert")
        val pin = PinningTrustManager.formatPin(cert)

        val session = mockk<SSLSession>()
        every { session.peerCertificates } returns arrayOf(cert)

        val verifier = PinnedHostnameVerifier(
            expectedPinProvider = { pin },
            expectedHostProvider = { "192.168.1.23" }
        )
        assertTrue(verifier.verify("192.168.1.23", session))
        assertFalse(verifier.verify("192.168.1.99", session))

        every { session.peerCertificates } returns arrayOf(otherCert)
        assertFalse(verifier.verify("192.168.1.23", session))
    }

    @Test
    fun `StreamWsClient builds wss URL and rejects cleartext http`() {
        assertEquals(
            "wss://192.168.1.23:8765/ws/v1/stream",
            StreamWsClient.buildWssUrl("https://192.168.1.23:8765/")
        )
        assertEquals(
            "wss://bridge.ts.net/ws/v1/stream",
            StreamWsClient.buildWssUrl("https://bridge.ts.net")
        )
        assertNull(StreamWsClient.buildWssUrl("http://192.168.1.23:8765"))

        assertEquals(1_000L, StreamWsClient.computeBackoffDelayMs(1, jitterFraction = 0.0))
        assertEquals(2_000L, StreamWsClient.computeBackoffDelayMs(2, jitterFraction = 0.0))
        assertEquals(4_000L, StreamWsClient.computeBackoffDelayMs(3, jitterFraction = 0.0))
        assertEquals(30_000L, StreamWsClient.computeBackoffDelayMs(10, jitterFraction = 0.0))
    }
}
