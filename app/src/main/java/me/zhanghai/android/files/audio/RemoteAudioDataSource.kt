/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessDeniedException
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.file.fileProviderPath
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.sftp.isSftpPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.provider.webdav.WebDavPath
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient
import me.zhanghai.android.files.provider.webdav.isWebDavPath
import me.zhanghai.android.files.provider.webdav.toFileSystemException
import at.bitfire.dav4jvm.exception.DavException
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer

// The private scheme lets Media3 apply its streaming load policy. Keep the original content
// URI separate so Android tag/cover readers, sidecar lyrics and favorites keep their old identity.
internal val MediaItem.audioFileUri: Uri?
    get() = requestMetadata.mediaUri ?: localConfiguration?.uri

internal const val REMOTE_AUDIO_EXTRA = "me.zhanghai.android.files.audio.REMOTE"
internal const val AUDIO_FILE_SIZE_EXTRA = "me.zhanghai.android.files.audio.FILE_SIZE"
private const val REMOTE_AUDIO_SCHEME = "mf-audio-remote"

// A reliable duration/bitrate is not available before the first read. Keep the existing
// WebDAV window for WAV, lossless formats and unknown containers; MP3 fits the small probe.
internal fun hasShortWebDavAudioRead(fileName: String?): Boolean =
    fileName?.endsWith(".mp3", ignoreCase = true) == true

internal fun Uri.asRemoteAudioPlaybackUri(): Uri =
    if (scheme == ContentResolver.SCHEME_CONTENT) buildUpon().scheme(REMOTE_AUDIO_SCHEME).build()
    else this

internal val Uri.isRemoteAudioPlaybackUri: Boolean
    get() = scheme == REMOTE_AUDIO_SCHEME

internal val Uri.networkAudioPath: Path?
    get() = if (scheme == ContentResolver.SCHEME_CONTENT &&
        authority == BuildConfig.FILE_PROVIDIER_AUTHORITY) {
        fileProviderPath.takeIf { it.isWebDavPath || it.isFtpPath || it.isSftpPath || it.isSmbPath }
    } else null

internal class RoutingAudioDataSource(
    private val localFactory: DataSource.Factory,
    private val context: Context
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        if (transferListener in listeners) return
        listeners += transferListener
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        check(active == null)
        val source = if (dataSpec.uri.isRemoteAudioPlaybackUri) RemoteAudioDataSource(context)
        else localFactory.createDataSource()
        listeners.forEach { source.addTransferListener(it) }
        active = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        val source = active
        active = null
        source?.close()
    }
}

/** Accesses app paths directly, avoiding a serialized Android proxy-FD for the playback stream. */
internal class RemoteAudioDataSource(context: Context) : BaseDataSource(true) {
    private val contentSource = DefaultDataSource.Factory(context).createDataSource()
    private val window = RemoteAudioReadBuffer()
    private var channel: SeekableByteChannel? = null
    private var contentOpened = false
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        check(uri == null && channel == null && !contentOpened)
        val contentUri = dataSpec.uri.buildUpon().scheme(ContentResolver.SCHEME_CONTENT).build()
        transferInitializing(dataSpec)
        try {
            val path = contentUri.networkAudioPath
            val available = if (path != null) {
                val opened = openPlaybackChannel(path).also { channel = it }
                val size = opened.size()
                if (dataSpec.position > size) {
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                }
                opened.position(dataSpec.position)
                size - dataSpec.position
            } else {
                // SAF cloud providers may supply either a descriptor or a streaming pipe.
                contentOpened = true
                contentSource.open(dataSpec.withUri(contentUri))
            }
            val length = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else dataSpec.length
            window.reset(length)
            uri = dataSpec.uri
            transferStarted(dataSpec)
            return length
        } catch (e: Exception) {
            try {
                close()
            } catch (closeError: IOException) {
                e.addSuppressed(closeError)
            }
            throw when (e) {
                is NoSuchFileException -> FileNotFoundException("Remote audio no longer exists").apply { initCause(e) }
                is AccessDeniedException -> DataSourceException(
                    e, PlaybackException.ERROR_CODE_IO_NO_PERMISSION
                )
                else -> e
            }
        }
    }

    private fun openPlaybackChannel(path: Path): SeekableByteChannel =
        if (path is WebDavPath && hasShortWebDavAudioRead(path.fileName?.toString())) {
            try {
                WebDavClient.openByteChannel(
                    path, isAppend = false, isWritable = false, initialReadSize = 128 * 1024
                )
            } catch (e: DavException) {
                throw e.toFileSystemException(path.toString())
            }
        } else path.newByteChannel(StandardOpenOption.READ)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = window.read(buffer, offset, length) { data, size ->
            val channel = channel
            if (channel != null) channel.read(ByteBuffer.wrap(data, 0, size))
            else contentSource.read(data, 0, size)
        }
        if (count > 0) bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val opened = channel
        val closeContent = contentOpened
        val transferred = uri != null
        channel = null
        contentOpened = false
        uri = null
        window.close()
        try {
            if (closeContent) contentSource.close() else opened?.close()
        } finally {
            if (transferred) transferEnded()
            if (BuildConfig.DEBUG && (opened != null || closeContent)) {
                Log.d("RemoteAudio", "Closed remote audio source")
            }
        }
    }
}
