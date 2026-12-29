package dev.intent.core.protocol

import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import okhttp3.OkHttpClient

/** TLS posture: leaf SHA-256 pinning (LAN/Tailscale/Tailcat) or system CA (cloud). */
sealed class MediaTlsConfig {
    internal abstract val cacheKey: String

    class Pinned(fingerprint: String, val onPinVerified: (Boolean) -> Unit = {}) :
        MediaTlsConfig() {
        val normalizedFingerprint: String = CertificateFingerprint.normalize(fingerprint)
        override val cacheKey: String = "pinned:$normalizedFingerprint"

        override fun equals(other: Any?): Boolean =
            other is Pinned && other.normalizedFingerprint == normalizedFingerprint

        override fun hashCode(): Int = normalizedFingerprint.hashCode()

        override fun toString(): String = "MediaTlsConfig.Pinned($normalizedFingerprint)"
    }

    data object SystemCa : MediaTlsConfig() {
        override val cacheKey: String = "system-ca"
    }
}

/** Builds a leaf-pinned OkHttpClient that refuses redirects and verifies the pin first. */
fun createPinnedOkHttpClient(
    expectedFingerprint: String,
    onPinVerified: (Boolean) -> Unit = {},
    configure: OkHttpClient.Builder.() -> Unit = {}
): OkHttpClient {
    val pin = CertificateFingerprint.normalize(expectedFingerprint)
    val trust = LeafTrustManager { certificate ->
        val accepted = CertificateFingerprint.of(certificate) == pin
        onPinVerified(accepted)
        if (!accepted) {
            throw CertificateException("Certificate fingerprint mismatch")
        }
    }
    return OkHttpClient.Builder()
        .sslSocketFactory(tlsContext(trust).socketFactory, trust)
        // The confirmed certificate is the identity, including for tunnel loopback endpoints.
        .hostnameVerifier { _, session ->
            val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
            leaf != null && CertificateFingerprint.of(leaf) == pin
        }
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .apply(configure)
        .build()
}

/** Builds a system-CA OkHttpClient for cloud HTTPS endpoints with redirects disabled. */
fun createSystemCaOkHttpClient(configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient =
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .apply(configure)
        .build()

/** Builds an OkHttpClient configured for [tlsConfig]. */
fun createMediaOkHttpClient(
    tlsConfig: MediaTlsConfig,
    configure: OkHttpClient.Builder.() -> Unit = {}
): OkHttpClient = when (tlsConfig) {
    is MediaTlsConfig.Pinned -> createPinnedOkHttpClient(
        expectedFingerprint = tlsConfig.normalizedFingerprint,
        onPinVerified = tlsConfig.onPinVerified,
        configure = configure
    )
    MediaTlsConfig.SystemCa -> createSystemCaOkHttpClient(configure)
}
