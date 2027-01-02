package com.yukiorita.halfbrowser.data

import com.yukiorita.halfbrowser.core.TrustPolicy
import com.yukiorita.halfbrowser.core.TrustedSite
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS trust for `HttpURLConnection` downloads/fetches, following the same
 * rules as the in-app WebView interstitial: the platform CA store is tried
 * first, then a certificate pinned for this exact host+port (TOFU). Extracted
 * from [SiteFetcher] so the download engine honours the very same pins — a
 * self-signed download target the user already trusted in the browser must
 * not fail just because it left the WebView.
 */
internal object PinnedSsl {

    fun applyTo(connection: HttpsURLConnection, pin: TrustedSite?) {
        if (pin == null) return
        connection.sslSocketFactory = sslContext(pin).socketFactory
        connection.hostnameVerifier = hostnameVerifier(pin)
    }

    private fun sslContext(pin: TrustedSite): SSLContext {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val system = factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw IllegalStateException("no system trust manager")
        val custom = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                system.checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                try {
                    system.checkServerTrusted(chain, authType)
                    return
                } catch (_: CertificateException) {
                    // Fall through to the pinned certificate.
                }
                val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
                val fingerprint = TrustPolicy.fingerprintOf(leaf)
                if (TrustPolicy.normalizeFingerprint(fingerprint) !=
                    TrustPolicy.normalizeFingerprint(pin.fingerprintSha256)
                ) {
                    throw CertificateException("pinned certificate mismatch")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
        }
        val managers = arrayOf<TrustManager>(custom)
        return SSLContext.getInstance("TLS").apply {
            init(null, managers, null)
        }
    }

    private fun hostnameVerifier(pin: TrustedSite): HostnameVerifier = HostnameVerifier { hostname, session ->
        if (HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session)) {
            true
        } else {
            runCatching {
                val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                    ?: return@runCatching false
                TrustPolicy.normalizeFingerprint(TrustPolicy.fingerprintOf(leaf)) ==
                    TrustPolicy.normalizeFingerprint(pin.fingerprintSha256)
            }.getOrDefault(false)
        }
    }
}
