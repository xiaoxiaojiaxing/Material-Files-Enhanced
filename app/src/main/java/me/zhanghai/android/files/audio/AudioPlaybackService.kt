/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import me.zhanghai.android.files.BuildConfig

/**
 * Process-wide audio playback owner.
 *
 * The service keeps the [ExoPlayer] instance (and therefore the queue) alive across
 * activity navigation and app switching; [MediaSessionService] derives the media
 * notification and system media controls from the session automatically.
 *
 * Also owns the sleep timer so it survives activity teardown.
 */
class AudioPlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private val sleepHandler = Handler(Looper.getMainLooper())
    private val sleepRunnable = Runnable {
        player?.pause()
        AudioPrefs.setSleepDeadline(this, 0L)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val localDataSourceFactory = DefaultDataSource.Factory(this)
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory {
                RoutingAudioDataSource(localDataSourceFactory, this)
            }
            .setLoadErrorHandlingPolicy(RemoteAudioLoadErrorPolicy())
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMsForStreaming(15_000, 45_000, 1_000, 3_000)
            .setPrioritizeTimeOverSizeThresholdsForStreaming(false)
            .build()
        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            // true: transient focus loss ducks, permanent loss pauses, gain resumes.
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            // Pause when headphones are unplugged / Bluetooth is disconnected.
            .setHandleAudioBecomingNoisy(true)
            // Keep Wi-Fi/CPU alive while streaming from WebDAV / OpenList / SMB in background.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player = exoPlayer
        exoPlayer.addListener(PlayerEventListener())
        // Restore user speed preference on the shared player.
        exoPlayer.setPlaybackSpeed(AudioPrefs.getSpeed(this))
        // Re-arm a sleep timer that was set before process death.
        val deadline = AudioPrefs.getSleepDeadline(this)
        if (deadline > System.currentTimeMillis()) {
            scheduleSleepAt(deadline)
        } else if (deadline != 0L) {
            AudioPrefs.setSleepDeadline(this, 0L)
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, AudioPlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setCallback(PlaybackCallback())
            .setSessionActivity(sessionActivity)
            .build()
    }

    private fun scheduleSleepAt(deadline: Long) {
        sleepHandler.removeCallbacks(sleepRunnable)
        sleepHandler.postDelayed(sleepRunnable, (deadline - System.currentTimeMillis()).coerceAtLeast(0))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = player
        // Swiping the app away from recents: keep audio playing (that is what a music
        // player is for) unless nothing is actually playing any more.
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        sleepHandler.removeCallbacks(sleepRunnable)
        if (instance === this) {
            instance = null
        }
        player?.release()
        mediaSession?.release()
        mediaSession = null
        player = null
        super.onDestroy()
    }

    /** Keeps playback resilient: a broken track must not stall the whole queue. */
    private inner class PlayerEventListener : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val player = player ?: return
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            } else {
                player.stop()
            }
        }
    }

    private class RemoteAudioLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val info = loadErrorInfo.loadEventInfo
            if (info.dataSpec.uri.isRemoteAudioPlaybackUri &&
                loadErrorInfo.exception is UnrecognizedInputFormatException) {
                // A remote response can be incomplete on open. Retry format detection only
                // before any bytes were supplied, once, on the loader thread; never retry local
                // files or repeatedly reopen a response containing unsupported audio data.
                if (info.bytesLoaded == 0L && loadErrorInfo.errorCount == 1) return 500L
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    private class PlaybackCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ) = Futures.immediateFuture(
            mediaItems.mapNotNull { item ->
                val uri = item.audioFileUri ?: return@mapNotNull null
                val isOwnController = controller.uid == Process.myUid()
                if (uri.isRemoteAudioPlaybackUri || (!isOwnController &&
                        uri.authority == BuildConfig.FILE_PROVIDIER_AUTHORITY)) {
                    return@mapNotNull null
                }
                item.buildUpon()
                    .setMediaId("mf_audio:${uri}")
                    .setUri(
                        if (isOwnController &&
                            item.requestMetadata.extras?.getBoolean(REMOTE_AUDIO_EXTRA) == true) {
                            uri.asRemoteAudioPlaybackUri()
                        } else uri
                    )
                    .setRequestMetadata(
                        item.requestMetadata.buildUpon().setMediaUri(uri).build()
                    )
                    .setMediaMetadata(
                        item.mediaMetadata.buildUpon()
                            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                            .setTitle(item.mediaMetadata.title ?: uri.lastPathSegment ?: "Audio")
                            .build()
                    )
                    .build()
            }
        )
    }

    companion object {
        private var instance: AudioPlaybackService? = null

        fun mediaItem(uri: Uri, title: String, isRemote: Boolean): MediaItem =
            MediaItem.Builder()
                .setMediaId("mf_audio:${uri}")
                .setUri(uri)
                .setRequestMetadata(
                    MediaItem.RequestMetadata.Builder()
                        .setMediaUri(uri)
                        .setExtras(Bundle().apply { putBoolean(REMOTE_AUDIO_EXTRA, isRemote) })
                        .build()
                )
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                        .build()
                )
                .build()

        /**
         * Sets the sleep timer. [minutes] null cancels. Survives activity teardown
         * because the handler lives in the service; the deadline is also persisted.
         */
        fun setSleepTimerMinutes(context: Context, minutes: Int?) {
            val deadline = if (minutes == null) 0L else System.currentTimeMillis() + minutes * 60_000L
            AudioPrefs.setSleepDeadline(context, deadline)
            val service = instance
            if (service != null) {
                if (deadline == 0L) {
                    service.sleepHandler.removeCallbacks(service.sleepRunnable)
                } else {
                    service.scheduleSleepAt(deadline)
                }
            }
        }

        /** Remaining sleep-timer milliseconds, 0 when inactive. */
        fun sleepTimerRemainingMs(context: Context): Long {
            val deadline = AudioPrefs.getSleepDeadline(context)
            return (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
        }
    }
}
