package com.example.openaev_agent.net

import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * DEBUG BUILD ONLY. The dev OpenAEV server uses a self-signed certificate, so the debug
 * build trusts any certificate. The release variant (src/release) is a no-op.
 */
object TlsSupport {
    fun configure(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
        return builder
            .sslSocketFactory(ctx.socketFactory, trustAll)
            .hostnameVerifier(HostnameVerifier { _, _ -> true })
    }
}
