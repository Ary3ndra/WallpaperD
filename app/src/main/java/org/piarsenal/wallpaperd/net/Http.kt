package org.piarsenal.wallpaperd.net

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Marks [names] as headers meant only for [origin]. See [privateHeaders]. */
private class PrivateHeaders(val origin: HttpUrl, val names: Set<String>)

// Harmless anywhere, and some image hosts need them.
private val SHAREABLE = setOf("accept", "referer", "user-agent")

/**
 * Add user-supplied headers, which may hold API keys, so that they only ever reach [origin]. They
 * are dropped if the request targets, or is redirected to, any other host.
 */
internal fun Request.Builder.privateHeaders(origin: HttpUrl, headers: Map<String, String>): Request.Builder {
    headers.forEach { (k, v) -> addHeader(k, v) }
    val names = headers.keys.filterNot { it.lowercase() in SHAREABLE }.toSet()
    return tag(PrivateHeaders::class.java, PrivateHeaders(origin, names))
}

private fun HttpUrl.sameOrigin(other: HttpUrl) =
    scheme == other.scheme && host == other.host && port == other.port

/** Shared OkHttp client. Lazily created so it costs nothing until a fetch actually runs. */
object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // Some image hosts reject requests without a UA.
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", "WallpaperD/1.0 (Android)")
                    .build()
                chain.proceed(req)
            }
            // Network-level, so it also runs for every redirect hop.
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                val secret = req.tag(PrivateHeaders::class.java)
                if (secret == null || req.url.sameOrigin(secret.origin)) chain.proceed(req)
                else chain.proceed(req.newBuilder().apply { secret.names.forEach { removeHeader(it) } }.build())
            }
            .build()
    }
}
