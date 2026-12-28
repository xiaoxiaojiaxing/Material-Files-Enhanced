package me.zhanghai.android.files.provider.webdav.client

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/** Keeps DAV methods on the embedded server while allowing ordinary file download redirects. */
internal class EmbeddedOpenListRedirectInterceptor(private val downloadClient: OkHttpClient) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        var response = chain.proceed(original)
        var redirects = 0
        while (response.isRedirect) {
            val nextUrl = response.header("Location")?.let { response.request.url.resolve(it) }
            response.close()
            if (original.method != "GET" && original.method != "HEAD") {
                throw IOException("Unexpected redirect for embedded OpenList ${original.method}")
            }
            if (nextUrl == null || ++redirects > MAX_REDIRECTS) {
                throw IOException("Invalid download redirect from embedded OpenList")
            }
            // Reuse the original request for Range/Accept, but never pass loopback credentials
            // to download hosts (including hops after the signed download URL).
            val download = original.newBuilder()
                .url(nextUrl)
                .removeHeader("Authorization")
                .removeHeader("Cookie")
                .removeHeader("Proxy-Authorization")
                .build()
            response = downloadClient.newCall(download).also {
                download.tag(RangeCallCancellation::class.java)?.attach(it)
            }.execute()
        }
        return response
    }

    companion object {
        private const val MAX_REDIRECTS = 5
    }
}
