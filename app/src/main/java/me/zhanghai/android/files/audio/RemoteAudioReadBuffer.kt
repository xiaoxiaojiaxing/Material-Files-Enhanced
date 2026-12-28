/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import java.io.Closeable
import java.io.EOFException
import java.io.IOException

/** A single, lazily allocated read-ahead window; never sized from the track length. */
internal class RemoteAudioReadBuffer(
    private val bufferSize: Int = 256 * 1024
) : Closeable {
    init {
        require(bufferSize > 0)
    }

    private var bytes: ByteArray? = null
    private var position = 0
    private var limit = 0
    private var remaining = 0L
    private var eof = false

    // The caller positions or opens the upstream at the new offset before resetting the window.
    // A negative length denotes a stream of unknown length.
    fun reset(length: Long) {
        require(length >= -1L)
        position = 0
        limit = 0
        remaining = length
        eof = false
    }

    fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
        readUpstream: (ByteArray, Int) -> Int
    ): Int {
        require(offset >= 0 && length >= 0 && offset <= destination.size - length)
        if (length == 0) return 0
        if (eof || remaining == 0L) return -1
        val bytes = bytes ?: ByteArray(bufferSize).also { bytes = it }
        if (position == limit) {
            val request = if (remaining < 0L) bytes.size else minOf(remaining, bytes.size.toLong()).toInt()
            val count = readUpstream(bytes, request)
            if (count == -1) {
                if (remaining > 0) throw EOFException("Truncated remote audio stream")
                eof = true
                return -1
            }
            if (count !in 1..request) throw IOException("Invalid remote audio read count: $count")
            position = 0
            limit = count
        }
        val count = minOf(length, limit - position)
        bytes.copyInto(destination, offset, position, position + count)
        position += count
        if (remaining >= 0L) remaining -= count
        return count
    }

    override fun close() {
        bytes = null
        reset(0L)
    }
}
