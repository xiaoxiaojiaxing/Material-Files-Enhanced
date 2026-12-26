/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Asynchronous ID3/media-tag reader with a small in-memory cache.
 *
 * Media3 only extracts tags for the *current* item while playing, so the queue
 * list needs its own reader to show real artist/album titles for every row.
 * Lookups run on a single daemon thread; results are cached per URI.
 * Embedded cover art is cached alongside the tags for the mini player / full player.
 */
object AudioTagLoader {

    data class TagInfo(
        val title: String?,
        val artist: String?,
        val album: String?
    )

    private val cache = ConcurrentHashMap<String, TagInfo>()
    private val coverCache = ConcurrentHashMap<String, Bitmap>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "audio-tag-loader").apply { isDaemon = true }
    }

    /** Returns cached tags instantly, or null when they still need loading. */
    fun get(uri: Uri): TagInfo? = cache[uri.toString()]

    /** Returns a cached embedded cover, or null. */
    fun getCover(uri: Uri): Bitmap? = coverCache[uri.toString()]

    /** Stores an embedded cover (called by cover loaders after extraction). */
    fun putCover(uri: Uri, bitmap: Bitmap) {
        // Cap the cache so long browsing sessions do not grow without bound.
        if (coverCache.size > 32) {
            coverCache.keys.take(8).forEach { coverCache.remove(it) }
        }
        coverCache[uri.toString()] = bitmap
    }

    /** Loads tags once per URI; [onLoaded] runs on the loader thread (post to main as needed). */
    fun loadAsync(context: Context, uri: Uri, onLoaded: (TagInfo) -> Unit) {
        val key = uri.toString()
        cache[key]?.let {
            return
        }
        if (!inFlight.add(key)) {
            return
        }
        val appContext = context.applicationContext
        executor.execute {
            val info = readTags(appContext, uri)
            cache[key] = info
            inFlight.remove(key)
            runCatching { onLoaded(info) }
        }
    }

    private fun readTags(context: Context, uri: Uri): TagInfo =
        try {
            MediaMetadataRetriever().let { retriever ->
                try {
                    retriever.setDataSource(context, uri)
                    // Pull the cover in the same pass so the UI never re-opens the file.
                    runCatching {
                        retriever.embeddedPicture?.let { bytes ->
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                    }.getOrNull()?.let { putCover(uri, it) }
                    TagInfo(
                        title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                            ?.takeIf { it.isNotBlank() },
                        artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                            ?.takeIf { it.isNotBlank() },
                        album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                            ?.takeIf { it.isNotBlank() }
                    )
                } finally {
                    runCatching { retriever.release() }
                }
            }
        } catch (e: Exception) {
            TagInfo(null, null, null)
        }
}
