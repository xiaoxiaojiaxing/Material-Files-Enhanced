/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.os.Build
import coil.Coil
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.size.Size
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.provider.webdav.WebDavPath
import me.zhanghai.android.files.storage.WebDavServerAuthenticator
import java.io.IOException

private const val FILE_LIST_THUMBNAIL = "coil#file_list_thumbnail"

internal fun ImageRequest.Builder.fileListThumbnail() {
    setParameter(FILE_LIST_THUMBNAIL, true, null)
    fetcherDispatcher(Dispatchers.IO)
    decoderDispatcher(Dispatchers.IO)
}

internal val ImageRequest.isFileListThumbnail: Boolean
    get() = parameters.value<Boolean>(FILE_LIST_THUMBNAIL) == true

internal val coil.request.Options.isFileListThumbnail: Boolean
    get() = parameters.value<Boolean>(FILE_LIST_THUMBNAIL) == true

// Keep the permit across fetch AND decode: an ImageSource can read from the network during decode.
private class RemoteThumbnailInterceptor : Interceptor {
    private val remote = Semaphore(2)
    private val embedded = Semaphore(1)
    private val keys = Array(32) { Mutex() }
    private val failures = LinkedHashMap<Key, Long>(32, 0.75f, true)

    private data class Key(val path: Path, val version: Long, val length: Long, val size: Size)

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (!request.isFileListThumbnail) return chain.proceed(request)
        val data = request.data as? Pair<*, *> ?: return chain.proceed(request)
        val path = data.first as? Path ?: return chain.proceed(request)
        val attributes = data.second as? BasicFileAttributes ?: return chain.proceed(request)
        if (!path.isRemotePath) return chain.proceed(request)
        val key = Key(path, attributes.lastModifiedTime().toMillis(), attributes.size(), chain.size)
        return keys[(key.hashCode() and Int.MAX_VALUE) % keys.size].withLock {
            if (synchronized(failures) { (failures[key] ?: 0L) > android.os.SystemClock.elapsedRealtime() }) {
                ErrorResult(null, request, IOException("Remote thumbnail temporarily unavailable"))
            } else {
                suspend fun load(): ImageResult = remote.withPermit { chain.proceed(request) }
                val result = if (path is WebDavPath &&
                    WebDavServerAuthenticator.isEmbeddedOpenList(path.authority)) {
                    embedded.withPermit { load() }
                } else load()
                if (result is ErrorResult) {
                    synchronized(failures) {
                        failures[key] = android.os.SystemClock.elapsedRealtime() + 15_000L
                        if (failures.size > 256) failures.remove(failures.entries.first().key)
                    }
                }
                result
            }
        }
    }
}

fun initializeCoil() {
    Coil.setImageLoader(
        ImageLoader.Builder(application)
            .components {
                add(RemoteThumbnailInterceptor())
                add(AppIconApplicationInfoKeyer())
                add(AppIconApplicationInfoFetcherFactory(application))
                add(AppIconPackageNameKeyer())
                add(AppIconPackageNameFetcherFactory(application))
                add(PathAttributesKeyer())
                add(PathAttributesFetcher.Factory(application))
                add(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        ImageDecoderDecoder.Factory()
                    } else {
                        GifDecoder.Factory()
                    }
                )
                add(SvgDecoder.Factory(false))
            }
            .build()
    )
}
