/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.InputStream

/**
 * 从音频文件中提取内嵌歌词（USLT / LYRICS 帧）。
 *
 * 覆盖 MP3 ID3v2 USLT、FLAC Vorbis Comment LYRICS/UNSYNCED LYRICS、
 * MP4/M4A ©lyr atom，以及 MediaMetadataRetriever 的通用键。
 */
object EmbeddedLyrics {

    /**
     * 提取内嵌歌词文本；未找到返回 null。
     * 仅读取文件头部（≤256 KB），不下载整个远程文件。
     */
    fun extract(context: Context, uri: Uri): String? {
        // 1) 优先用 MediaMetadataRetriever 通用键（覆盖部分实现）
        val meta = extractViaRetriever(context, uri)
        if (!meta.isNullOrBlank()) return meta

        // 2) 读文件头部做 ID3v2 / Vorbis Comment 解析
        return extractViaBytes(context, uri)
    }

    private fun extractViaRetriever(context: Context, uri: Uri): String? =
        try {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_WRITER)
                    ?.takeIf { it.isNotBlank() && it.length > 20 }
            } finally {
                runCatching { retriever.release() }
            }
        } catch (_: Exception) {
            null
        }

    private fun extractViaBytes(context: Context, uri: Uri): String? {
        val bytes = readHead(context, uri) ?: return null
        return parseId3v2Uslt(bytes) ?: parseVorbisComment(bytes) ?: parseMp4Lyrics(bytes)
    }

    /** 读取文件头部（最多 256 KB） */
    private fun readHead(context: Context, uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { input: InputStream ->
            val buf = ByteArray(256 * 1024)
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n <= 0) break
                off += n
            }
            buf.copyOfRange(0, off)
        }
    } catch (_: Exception) {
        null
    }

    // ---- ID3v2 USLT ----

    private fun parseId3v2Uslt(bytes: ByteArray): String? {
        if (bytes.size < 10 || bytes[0] != 'I'.code.toByte() ||
            bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()
        ) return null
        val size = ((bytes[6].toInt() and 0x7F) shl 21) or
                ((bytes[7].toInt() and 0x7F) shl 14) or
                ((bytes[8].toInt() and 0x7F) shl 7) or
                (bytes[9].toInt() and 0x7F)
        val major = bytes[3].toInt()
        var pos = 10
        val end = minOf(10 + size, bytes.size)
        while (pos + 10 < end) {
            val id = String(bytes, pos, 4)
            val frameSize = if (major >= 4) {
                ((bytes[pos + 4].toInt() and 0x7F) shl 21) or
                        ((bytes[pos + 5].toInt() and 0x7F) shl 14) or
                        ((bytes[pos + 6].toInt() and 0x7F) shl 7) or
                        (bytes[pos + 7].toInt() and 0x7F)
            } else {
                ((bytes[pos + 4].toInt() and 0xFF) shl 24) or
                        ((bytes[pos + 5].toInt() and 0xFF) shl 16) or
                        ((bytes[pos + 6].toInt() and 0xFF) shl 8) or
                        (bytes[pos + 7].toInt() and 0xFF)
            }
            if (frameSize <= 0 || pos + 10 + frameSize > end) break
            if (id == "USLT") {
                val data = bytes.copyOfRange(pos + 10, pos + 10 + frameSize)
                return decodeUslt(data)
            }
            pos += 10 + frameSize
        }
        return null
    }

    private fun decodeUslt(data: ByteArray): String? {
        if (data.size < 4) return null
        val encoding = data[0].toInt() and 0xFF
        // encoding: 0=ISO-8859-1, 1=UTF-16 w/BOM, 2=UTF-16BE, 3=UTF-8
        // Skip language (3 bytes) + description (null-terminated)
        var pos = 4
        // skip description
        when (encoding) {
            1 -> {
                // UTF-16: description ends with 0x00 0x00
                while (pos + 1 < data.size) {
                    if (data[pos].toInt() == 0 && data[pos + 1].toInt() == 0) {
                        pos += 2; break
                    }
                    pos += 2
                }
            }
            else -> {
                while (pos < data.size && data[pos].toInt() != 0) pos++
                pos++
            }
        }
        if (pos >= data.size) return null
        val textBytes = data.copyOfRange(pos, data.size)
        return when (encoding) {
            3 -> String(textBytes, Charsets.UTF_8)
            1 -> String(textBytes, Charsets.UTF_16)
            2 -> String(textBytes, Charsets.UTF_16BE)
            else -> String(textBytes, Charsets.ISO_8859_1)
        }.trim().takeIf { it.isNotBlank() }
    }

    // ---- FLAC / Vorbis Comment ----

    private fun parseVorbisComment(bytes: ByteArray): String? {
        // FLAC magic
        if (bytes.size < 4 || String(bytes, 0, 4) != "fLaC") return null
        var pos = 4
        while (pos + 4 < bytes.size) {
            val lastBlock = bytes[pos].toInt() and 0x80 != 0
            val blockType = bytes[pos].toInt() and 0x7F
            val blockSize = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (blockType == 4 && pos + blockSize <= bytes.size) {
                // Vorbis Comment
                val block = bytes.copyOfRange(pos, pos + blockSize)
                return findVorbisComment(block)
            }
            pos += blockSize
            if (lastBlock) break
        }
        return null
    }

    private fun findVorbisComment(data: ByteArray): String? {
        try {
            var pos = 0
            val vendorLen = readLE32(data, pos); pos += 4 + vendorLen
            val count = readLE32(data, pos); pos += 4
            repeat(count) {
                if (pos + 4 > data.size) return@repeat
                val len = readLE32(data, pos); pos += 4
                if (pos + len > data.size) return@repeat
                val entry = String(data, pos, len, Charsets.UTF_8)
                pos += len
                val upper = entry.uppercase()
                if (upper.startsWith("LYRICS=") || upper.startsWith("UNSYNCED LYRICS=")) {
                    return entry.substringAfter('=').trim().takeIf { it.isNotBlank() }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    // ---- MP4 / M4A ©lyr ----

    private fun parseMp4Lyrics(bytes: ByteArray): String? {
        // 简易搜索 "©lyr" atom
        val marker = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
        for (i in 0 until bytes.size - 8) {
            if (bytes[i] == marker[0] && bytes[i + 1] == marker[1] &&
                bytes[i + 2] == marker[2] && bytes[i + 3] == marker[3]
            ) {
                // atom: size(4) + '©lyr'(4) + version/flags(4) + text
                val atomStart = i - 4
                if (atomStart < 0) continue
                val atomSize = readBE32(bytes, atomStart)
                if (atomSize < 12 || atomStart + atomSize > bytes.size) continue
                val textStart = atomStart + 12
                val textBytes = bytes.copyOfRange(textStart, atomStart + atomSize)
                return String(textBytes, Charsets.UTF_8).trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun readLE32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun readBE32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)
}
