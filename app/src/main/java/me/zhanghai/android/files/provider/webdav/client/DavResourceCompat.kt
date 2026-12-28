/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import at.bitfire.dav4jvm.DavResource
import at.bitfire.dav4jvm.DavResourceAccessor
import at.bitfire.dav4jvm.QuotedStringUtils
import at.bitfire.dav4jvm.ResponseCallback
import at.bitfire.dav4jvm.exception.DavException
import at.bitfire.dav4jvm.exception.HttpException
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.Pipe
import okio.buffer
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Throws(DavException::class, IOException::class)
fun DavResource.getCompat(accept: String, headers: Headers?): InputStream =
    get(accept, headers).also { checkStatus(it) }.body!!.byteStream()

@Throws(DavException::class, IOException::class)
internal fun DavResource.getRangeCompat(
    accept: String,
    offset: Long,
    size: Int,
    headers: Headers?,
    cancellation: RangeCallCancellation? = null,
    retryEmbeddedCapacity: Boolean = false
): InputStream? =
    followRedirects {
        val request = Request.Builder().get().url(location)
        if (headers != null) {
            request.headers(headers)
        }
        request.header("Accept", accept)
        val lastIndex = offset + size - 1
        request.header("Range", "bytes=$offset-$lastIndex")
        request.tag(RangeCallCancellation::class.java, cancellation)
        val rangeRequest = request.build()
        if (retryEmbeddedCapacity && cancellation != null) {
            executeWithEmbeddedCapacityRetry(rangeRequest, cancellation)
        } else {
            httpClient.newCall(rangeRequest).also { cancellation?.attach(it) }.execute()
        }
    }.let { response ->
        try {
            val range = response.header("Content-Range")
            // The embedded DAV server can also use 416 for an upstream open error.
            // Only an explicit unsatisfied range at/past a known end is EOF.
            if (response.code == HTTP_RANGE_NOT_SATISFIABLE && isRangeAtEof(range, offset)) {
                response.close()
                return@let null
            }
            checkStatus(response)
            if (response.code != HttpURLConnection.HTTP_PARTIAL) throw HttpException(response)
            val body = response.body
            val rangeLength = validatePartialRange(range, offset, size)
            if (body.contentLength() >= 0L && body.contentLength() != rangeLength) {
                throw IOException("WebDAV byte-range body length does not match Content-Range")
            }
            body.byteStream()
        } catch (e: Exception) {
            response.close()
            throw e
        }
    }

private fun DavResource.executeWithEmbeddedCapacityRetry(
    request: Request,
    cancellation: RangeCallCancellation
): Response {
    for (attempt in 0..2) {
        val response = httpClient.newCall(request).also { cancellation.attach(it) }.execute()
        // Only the embedded origin can opt in; a 503 from any download redirect is unrelated.
        val delaySeconds = response.header("Retry-After")?.toLongOrNull()
        if (attempt == 2 || response.code != HttpURLConnection.HTTP_UNAVAILABLE ||
            response.request.url != request.url || delaySeconds == null || delaySeconds !in 1L..2L) {
            return response
        }
        response.close()
        cancellation.waitToRetry(delaySeconds)
    }
    error("Unreachable range retry")
}

/** Bridges a channel read's lifetime to OkHttp, including response-body reads and redirects. */
internal class RangeCallCancellation(timeoutMillis: Long) {
    private val startedAt = System.nanoTime()
    private val timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    private val cancelledSignal = CountDownLatch(1)
    private var call: Call? = null

    private fun remainingNanos(): Long = timeoutNanos - (System.nanoTime() - startedAt)

    fun waitToRetry(seconds: Long) {
        val delayNanos = TimeUnit.SECONDS.toNanos(seconds)
        if (delayNanos >= remainingNanos()) throw InterruptedIOException("WebDAV range read timed out")
        if (cancelledSignal.await(delayNanos, TimeUnit.NANOSECONDS)) {
            throw InterruptedIOException("WebDAV range read cancelled")
        }
    }

    @Synchronized
    fun attach(call: Call) {
        val remainingNanos = remainingNanos()
        if (cancelledSignal.count == 0L || remainingNanos <= 0L) {
            call.cancel()
        } else {
            call.timeout().timeout(remainingNanos, TimeUnit.NANOSECONDS)
            this.call = call
        }
    }

    @Synchronized
    fun cancel() {
        cancelledSignal.countDown()
        call?.cancel()
        call = null
    }

    @Synchronized
    fun finish() {
        call = null
    }
}

private const val HTTP_RANGE_NOT_SATISFIABLE = 416
private val UNSATISFIED_RANGE = Regex("bytes\\s+\\*/(\\d+)", RegexOption.IGNORE_CASE)
private val PARTIAL_RANGE = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)

internal fun isRangeAtEof(contentRange: String?, offset: Long): Boolean =
    UNSATISFIED_RANGE.matchEntire(contentRange?.trim().orEmpty())?.groupValues?.get(1)
        ?.toLongOrNull()?.let { offset >= it } == true

internal fun validatePartialRange(contentRange: String?, offset: Long, size: Int): Long {
    val match = PARTIAL_RANGE.matchEntire(contentRange?.trim().orEmpty())
        ?: throw IOException("Missing or invalid WebDAV Content-Range")
    val (startText, endText, totalText) = match.destructured
    val start = startText.toLongOrNull()
    val end = endText.toLongOrNull()
    val total = totalText.toLongOrNull()
    if (size <= 0 || offset < 0L || start != offset || end == null || end < offset ||
        end - offset >= size || (totalText != "*" && (total == null || total <= end))) {
        throw IOException("WebDAV Content-Range does not match requested bytes")
    }
    return end - offset + 1L
}

// This doesn't follow redirects since the request body is one-shot anyway.
@Throws(DavException::class, IOException::class)
fun DavResource.putCompat(
    ifETag: String? = null,
    ifScheduleTag: String? = null,
    ifNoneMatch: Boolean = false,
    headers: Map<String, String> = emptyMap(),
): OutputStream {
    val pipe = Pipe(DEFAULT_BUFFER_SIZE.toLong())
    val body = object : RequestBody() {
        override fun contentType(): MediaType? = null
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sink.writeAll(pipe.source)
        }
    }
    val builder = Request.Builder().put(body).url(location)
    if (ifETag != null) {
        // only overwrite specific version
        builder.header("If-Match", QuotedStringUtils.asQuotedString(ifETag))
    }
    if (ifScheduleTag != null) {
        // only overwrite specific version
        builder.header("If-Schedule-Tag-Match", QuotedStringUtils.asQuotedString(ifScheduleTag))
    }
    if (ifNoneMatch) {
        // don't overwrite anything existing
        builder.header("If-None-Match", "*")
    }
    // Add custom headers
    for ((key, value) in headers) {
        builder.header(key, value)
    }
    var exceptionRef: IOException? = null
    var responseRef: Response? = null
    val callbackLatch = CountDownLatch(1)
    httpClient.newCall(builder.build()).enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                exceptionRef = e
                callbackLatch.countDown()
            }

            override fun onResponse(call: Call, response: Response) {
                responseRef = response
                callbackLatch.countDown()
            }
        }
    )
    return object : DelegateOutputStream(pipe.sink.buffer().outputStream()) {
        override fun close() {
            super.close()
            callbackLatch.await()
            exceptionRef?.let { throw it }
            checkStatus(responseRef!!)
        }
    }
}

enum class PatchSupport {
    NONE,
    APACHE,
    SABRE
}

@Throws(DavException::class, IOException::class)
fun DavResource.getPatchSupport(): PatchSupport {
    lateinit var patchSupport: PatchSupport
    options { davCapabilities, response ->
        patchSupport = when {
            response.headers["Server"]?.contains("Apache") == true &&
                "<http://apache.org/dav/propset/fs/1>" in davCapabilities ->
                PatchSupport.APACHE

            "sabredav-partialupdate" in davCapabilities -> PatchSupport.SABRE
            else -> PatchSupport.NONE
        }
    }
    return patchSupport
}

// https://sabre.io/dav/http-patch/
@Throws(DavException::class, IOException::class)
fun DavResource.patchCompat(
    buffer: ByteBuffer,
    offset: Long,
    ifETag: String? = null,
    ifScheduleTag: String? = null,
    ifNoneMatch: Boolean = false,
    callback: ResponseCallback
) {
    followRedirects {
        val builder = Request.Builder()
            .patch(buffer.toRequestBody("application/x-sabredav-partialupdate".toMediaType()))
            .url(location)
        val lastIndex = offset + buffer.remaining() - 1
        builder.header("X-Update-Range", "bytes=$offset-$lastIndex")
        if (ifETag != null) {
            // only overwrite specific version
            builder.header("If-Match", QuotedStringUtils.asQuotedString(ifETag))
        }
        if (ifScheduleTag != null) {
            // only overwrite specific version
            builder.header("If-Schedule-Tag-Match", QuotedStringUtils.asQuotedString(ifScheduleTag))
        }
        if (ifNoneMatch) {
            // don't overwrite anything existing
            builder.header("If-None-Match", "*")
        }
        httpClient.newCall(builder.build()).execute()
    }.use { response ->
        checkStatus(response)
        callback.onResponse(response)
    }
}

@Throws(DavException::class, IOException::class)
fun DavResource.putRangeCompat(
    buffer: ByteBuffer,
    offset: Long,
    ifETag: String? = null,
    ifScheduleTag: String? = null,
    ifNoneMatch: Boolean = false,
    callback: ResponseCallback
) {
    followRedirects {
        val builder = Request.Builder()
            .put(buffer.toRequestBody())
            .url(location)
        val lastIndex = offset + buffer.remaining() - 1
        builder.header("Range", "bytes=$offset-$lastIndex/*")
        if (ifETag != null) {
            // only overwrite specific version
            builder.header("If-Match", QuotedStringUtils.asQuotedString(ifETag))
        }
        if (ifScheduleTag != null) {
            // only overwrite specific version
            builder.header("If-Schedule-Tag-Match", QuotedStringUtils.asQuotedString(ifScheduleTag))
        }
        if (ifNoneMatch) {
            // don't overwrite anything existing
            builder.header("If-None-Match", "*")
        }
        httpClient.newCall(builder.build()).execute()
    }.use { response ->
        checkStatus(response)
        callback.onResponse(response)
    }
}

@Throws(HttpException::class)
private fun DavResource.checkStatus(response: Response) {
    DavResourceAccessor.checkStatus(this, response)
}

private fun DavResource.followRedirects(sendRequest: () -> Response): Response =
    DavResourceAccessor.followRedirects(this, sendRequest)

private fun ByteBuffer.toRequestBody(contentType: MediaType? = null): RequestBody {
    val contentLength = remaining().toLong()
    mark()
    return object : RequestBody() {
        override fun contentType() = contentType

        override fun contentLength(): Long = contentLength

        override fun writeTo(sink: BufferedSink) {
            reset()
            sink.write(this@toRequestBody)
        }
    }
}
