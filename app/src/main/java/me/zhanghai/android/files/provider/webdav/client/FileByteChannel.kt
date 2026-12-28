/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import at.bitfire.dav4jvm.DavResource
import at.bitfire.dav4jvm.property.webdav.GetContentLength
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.asFuture
import me.zhanghai.android.files.provider.common.EMPTY
import me.zhanghai.android.files.provider.common.readFully
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Future

// https://blog.sphere.chronosempire.org.uk/2012/11/21/webdav-and-the-http-patch-nightmare
class FileByteChannel(
    private val resource: DavResource,
    private val patchSupport: PatchSupport,
    isAppend: Boolean,
    private val retryEmbeddedCapacity: Boolean = false,
    initialReadSize: Int? = null
) : AbstractFileByteChannel(isAppend, initialReadSize = initialReadSize) {
    private var nextSequentialWritePosition = 0L
    private var sequentialWriteOutputStream: OutputStream? = null

    @OptIn(DelicateCoroutinesApi::class)
    override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> {
        val cancellation = RangeCallCancellation(timeoutMillis)
        val future = GlobalScope.async(Dispatchers.IO) {
            try {
                readRange(position, size, cancellation)
            } finally {
                cancellation.finish()
            }
        }.asFuture()
        return object : Future<ByteBuffer> by future {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                val cancelled = future.cancel(mayInterruptIfRunning)
                if (cancelled) cancellation.cancel()
                return cancelled
            }
        }
    }

    @Throws(IOException::class)
    private fun readRange(position: Long, size: Int, cancellation: RangeCallCancellation): ByteBuffer {
        val inputStream = resource.getRangeCompat(
            "*/*", position, size, null, cancellation, retryEmbeddedCapacity
        ) ?: return ByteBuffer::class.EMPTY
        val destination = ByteBuffer.allocate(size)
        val limit = inputStream.use {
            it.readFully(destination.array(), destination.arrayOffset(), size)
        }
        destination.limit(limit)
        return destination
    }

    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        when (patchSupport) {
            PatchSupport.APACHE ->
                resource.putRangeCompat(source, position) {}
            PatchSupport.SABRE ->
                resource.patchCompat(source, position) {}
            PatchSupport.NONE -> {
                if (position != nextSequentialWritePosition) {
                    throw IOException("Unsupported non-sequential write")
                }
                val outputStream = sequentialWriteOutputStream
                    ?: resource.putCompat().also { sequentialWriteOutputStream = it }
                val remaining = source.remaining()
                // I don't think we are using native or read-only ByteBuffer, so just call array()
                // here.
                outputStream.write(
                    source.array(), source.arrayOffset() + source.position(), remaining
                )
                nextSequentialWritePosition += remaining
            }
        }
    }

    @Throws(IOException::class)
    override fun onTruncate(size: Long) {
        if (size == 0L) {
            resource.put(byteArrayOf().toRequestBody()) {}
        } else {
            throw IOException("Unsupported truncate to non-zero size")
        }
    }

    @Throws(IOException::class)
    override fun onSize(): Long {
        val getContentLength =
            Client.findProperties(resource, GetContentLength.NAME)[GetContentLength::class.java]
                ?: throw IOException("Missing GetContentLength")
        return getContentLength.contentLength ?: throw IOException("Invalid GetContentLength")
    }

    @Throws(IOException::class)
    override fun onClose() {
        sequentialWriteOutputStream?.close()
    }
}
