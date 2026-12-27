/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

/**
 * LRC 歌词格式解析器。
 *
 * 支持标准行内时间戳 `[mm:ss]`、`[mm:ss.xx]`、`[mm:ss.xxx]`，同行多时间戳，
 * 以及元数据标签（ti/ar/al/by/offset）。
 */
object LrcParser {

    data class Line(val timeMs: Long, val text: String)

    private val TIME_TAG = Regex("""\[(\d{1,2}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val META_TAG = Regex("""^\[(\w+):(.*)]$""")

    /** 解析 LRC 文本，返回按时间排序的歌词行；解析失败返回空列表。 */
    fun parse(content: String): List<Line> {
        val lines = mutableListOf<Line>()
        var offsetMs = 0L
        for (raw in content.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            // 元数据行：[ti:xxx]、[offset:+100] 等
            val meta = META_TAG.matchEntire(trimmed)
            if (meta != null && TIME_TAG.find(trimmed) == null) {
                if (meta.groupValues[1].equals("offset", ignoreCase = true)) {
                    offsetMs = meta.groupValues[2].trim().toLongOrNull() ?: 0L
                }
                continue
            }
            // 提取所有时间标签（同行多标签 = 多行歌词）
            val tags = TIME_TAG.findAll(trimmed).toList()
            if (tags.isEmpty()) continue
            val text = TIME_TAG.replace(trimmed, "").trim()
            for (tag in tags) {
                val (mm, ss, frac) = tag.destructured
                val minutes = mm.toLongOrNull() ?: continue
                val seconds = ss.toLongOrNull() ?: continue
                val fraction = when (frac.length) {
                    0 -> 0L
                    1 -> frac.toLong() * 100L
                    2 -> frac.toLong() * 10L
                    else -> frac.take(3).toLong()
                }
                val timeMs = minutes * 60_000L + seconds * 1000L + fraction
                lines.add(Line(timeMs, text))
            }
        }
        return lines.sortedBy { it.timeMs }.map { Line(it.timeMs + offsetMs, it.text) }
    }
}
