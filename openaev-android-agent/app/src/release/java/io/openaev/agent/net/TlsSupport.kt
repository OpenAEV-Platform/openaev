package io.openaev.agent.net

import okhttp3.OkHttpClient

/** Release build: platform trust store only. Never trust-all in release. */
object TlsSupport {
    @Suppress("UNUSED_PARAMETER")
    fun configure(builder: OkHttpClient.Builder): OkHttpClient.Builder = builder
}
