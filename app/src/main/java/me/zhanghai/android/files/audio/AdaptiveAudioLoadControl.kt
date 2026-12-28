/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.upstream.DefaultAllocator

/** Keep Media3's steady-state and recovery rules; change only initial playout for remote files. */
internal class AdaptiveAudioLoadControl : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    15_000, DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    45_000, DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_MS, DEFAULT_BUFFER_FOR_PLAYBACK_FOR_LOCAL_PLAYBACK_MS,
    3_000, DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_TARGET_BUFFER_BYTES,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS_FOR_LOCAL_PLAYBACK,
    DEFAULT_BACK_BUFFER_DURATION_MS, DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
    mapOf(PlayerId.PRELOAD.name to DEFAULT_TARGET_BUFFER_BYTES_FOR_PRELOAD)
) {
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (super.shouldStartPlayback(parameters)) return true
        if (parameters.rebuffering) return false
        val timeline = parameters.timeline
        val periodIndex = timeline.getIndexOfPeriod(parameters.mediaPeriodId.periodUid)
        if (periodIndex < 0) return false
        timeline.getPeriod(periodIndex, period)
        timeline.getWindow(period.windowIndex, window)
        val item = window.mediaItem
        if (window.isLive() || item.localConfiguration?.uri?.isRemoteAudioPlaybackUri != true) {
            return false
        }
        val size = item.requestMetadata.extras?.getLong(AUDIO_FILE_SIZE_EXTRA, -1L) ?: -1L
        val targetUs = remoteStartupTargetUs(size, period.durationUs)
        val playoutUs = Util.getPlayoutDurationForMediaDuration(
            parameters.bufferedDurationUs, parameters.playbackSpeed
        )
        return playoutUs >= targetUs
    }
}

/** Bound startup in playout time and by roughly 96 KiB of audio at the track's average rate. */
internal fun remoteStartupTargetUs(fileSize: Long, durationUs: Long): Long {
    // No new metadata request: unknown sizes/durations use the normal one-second threshold.
    if (fileSize <= 0L || durationUs <= 0L) return 1_000_000L
    val sizeBased = (durationUs.toDouble() * (96 * 1024) / fileSize).coerceAtMost(1_000_000.0)
    val durationBased = (durationUs / 80L).coerceAtMost(1_000_000L)
    return minOf(sizeBased.toLong(), durationBased).coerceAtLeast(300_000L)
}
