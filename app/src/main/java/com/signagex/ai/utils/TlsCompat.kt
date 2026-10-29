package com.signagex.ai.utils

import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS compatibility helper for old Android (5.x / 6.x).
 *
 * The system CA store on API 21–24 predates the Let's Encrypt ISRG roots, so HTTPS
 * handshakes to servers using those roots fail with:
 *     CertPathValidatorException: Trust anchor for certification path not found.
 *
 * This builds an [SSLSocketFactory] / [X509TrustManager] that trusts BOTH the device
 * system CAs AND the bundled ISRG Root X1/X2 certificates, so validation still runs
 * fully (no blanket trust-all) — it just adds the missing roots.
 *
 * NOTE: A NetworkSecurityConfig <trust-anchors> entry is NOT used because that config
 * is only honored on API 24+, while the affected devices are API 22.
 */
object TlsCompat {

    // Public Let's Encrypt roots — https://letsencrypt.org/certificates/
    // ISRG Root X1 (RSA). SHA-256: 96:BC:EC:06:...:08:C6
    private val ISRG_ROOT_X1 = """
        -----BEGIN CERTIFICATE-----
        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
        -----END CERTIFICATE-----
    """.trimIndent()

    // ISRG Root X2 (ECDSA). SHA-256: 69:72:9B:8E:...:CB:14:70
    private val ISRG_ROOT_X2 = """
        -----BEGIN CERTIFICATE-----
        MIICGzCCAaGgAwIBAgIQQdKd0XLq7qeAwSxs6S+HUjAKBggqhkjOPQQDAzBPMQsw
        CQYDVQQGEwJVUzEpMCcGA1UEChMgSW50ZXJuZXQgU2VjdXJpdHkgUmVzZWFyY2gg
        R3JvdXAxFTATBgNVBAMTDElTUkcgUm9vdCBYMjAeFw0yMDA5MDQwMDAwMDBaFw00
        MDA5MTcxNjAwMDBaME8xCzAJBgNVBAYTAlVTMSkwJwYDVQQKEyBJbnRlcm5ldCBT
        ZWN1cml0eSBSZXNlYXJjaCBHcm91cDEVMBMGA1UEAxMMSVNSRyBSb290IFgyMHYw
        EAYHKoZIzj0CAQYFK4EEACIDYgAEzZvVn4CDCuwJSvMWSj5cz3es3mcFDR0HttwW
        +1qLFNvicWDEukWVEYmO6gbf9yoWHKS5xcUy4APgHoIYOIvXRdgKam7mAHf7AlF9
        ItgKbppbd9/w+kHsOdx1ymgHDB/qo0IwQDAOBgNVHQ8BAf8EBAMCAQYwDwYDVR0T
        AQH/BAUwAwEB/zAdBgNVHQ4EFgQUfEKWrt5LSDv6kviejM9ti6lyN5UwCgYIKoZI
        zj0EAwMDaAAwZQIwe3lORlCEwkSHRhtFcP9Ymd70/aTSVaYgLXTWNLxBo1BfASdW
        tL4ndQavEi51mI38AjEAi/V3bNTIZargCyzuFJ0nN6T5U6VR5CmD1/iQMVtCnwr1
        /q4AaOeMSQ+2b1tbFfLn
        -----END CERTIFICATE-----
    """.trimIndent()

    /** Composite trust manager: system CAs first, bundled ISRG roots as fallback. */
    val trustManager: X509TrustManager by lazy { buildCompositeTrustManager() }

    /** SSLSocketFactory backed by [trustManager]. Reused for OkHttp and MQTT. */
    val socketFactory: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), null)
        }.socketFactory
    }

    /**
     * Paho creates an unconnected socket, then connects it by address. Android 5/6
     * does not infer SNI in that path, so a shared TLS proxy returns its default
     * certificate instead of the broker's certificate. Set the configured DNS name
     * before the handshake; certificate and hostname validation remain enabled.
     */
    fun mqttSocketFactory(host: String): SSLSocketFactory {
        if (android.os.Build.VERSION.SDK_INT >= 24) return socketFactory
        val delegate = socketFactory
        @Suppress("DEPRECATION")
        val sni = android.net.SSLCertificateSocketFactory.getDefault(0)
                as android.net.SSLCertificateSocketFactory
        return object : SSLSocketFactory() {
            private fun configure(socket: java.net.Socket): java.net.Socket {
                sni.setHostname(socket, host)
                return socket
            }
            override fun getDefaultCipherSuites() = delegate.defaultCipherSuites
            override fun getSupportedCipherSuites() = delegate.supportedCipherSuites
            override fun createSocket() = configure(delegate.createSocket())
            override fun createSocket(s: java.net.Socket, h: String, p: Int, close: Boolean) =
                configure(delegate.createSocket(s, h, p, close))
            override fun createSocket(h: String, p: Int) = configure(delegate.createSocket(h, p))
            override fun createSocket(h: String, p: Int, local: java.net.InetAddress, lp: Int) =
                configure(delegate.createSocket(h, p, local, lp))
            override fun createSocket(h: java.net.InetAddress, p: Int) =
                configure(delegate.createSocket(h, p))
            override fun createSocket(h: java.net.InetAddress, p: Int, local: java.net.InetAddress, lp: Int) =
                configure(delegate.createSocket(h, p, local, lp))
        }
    }

    private fun defaultTrustManager(keyStore: KeyStore?): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(keyStore)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun bundledTrustManager(): X509TrustManager {
        val cf = CertificateFactory.getInstance("X.509")
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        listOf(ISRG_ROOT_X1, ISRG_ROOT_X2).forEachIndexed { index, pem ->
            val cert = ByteArrayInputStream(pem.toByteArray()).use {
                cf.generateCertificate(it) as X509Certificate
            }
            keyStore.setCertificateEntry("isrg-root-$index", cert)
        }
        return defaultTrustManager(keyStore)
    }

    private fun buildCompositeTrustManager(): X509TrustManager {
        val system = defaultTrustManager(null)          // device system CA store
        val bundled = bundledTrustManager()             // ISRG Root X1 + X2
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                system.checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                try {
                    system.checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    // System store lacks the root (old Android) — try the bundled ISRG roots.
                    bundled.checkServerTrusted(chain, authType)
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                system.acceptedIssuers + bundled.acceptedIssuers
        }
    }
}
