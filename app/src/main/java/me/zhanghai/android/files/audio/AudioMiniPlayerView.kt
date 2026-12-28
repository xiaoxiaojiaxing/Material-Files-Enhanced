/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.content.ComponentName
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.AudioMiniPlayerBinding
import java.util.concurrent.Executors

/**
 * 缩小的正在播放控件条（留声机 preview player 对应物）。
 *
 * 自行挂接 [MediaController]，在文件列表底部常驻显示当前曲目；
 * 点按卡片打开 [AudioPlayerActivity]，支持播放/暂停与下一首。
 */
class AudioMiniPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val binding = AudioMiniPlayerBinding.inflate(LayoutInflater.from(context), this, true)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var coverToken = 0
    private var lastCoverUri: android.net.Uri? = null
    private var lastRemoteArtwork: ByteArray? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            bind()
        }
    }

    init {
        binding.playPause.setOnClickListener {
            val player = controller ?: return@setOnClickListener
            if (player.isPlaying) player.pause() else player.play()
            bind()
        }
        binding.next.setOnClickListener { controller?.seekToNextMediaItem() }
        binding.card.setOnClickListener { openPlayer() }
        isVisible = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val token = SessionToken(context, ComponentName(context, AudioPlaybackService::class.java))
        controllerFuture = MediaController.Builder(context, token).buildAsync().also { future ->
            future.addListener({
                runCatching { future.get() }.onSuccess { mediaController ->
                    if (!isAttachedToWindow) {
                        MediaController.releaseFuture(future)
                        return@onSuccess
                    }
                    controller = mediaController
                    mediaController.addListener(listener)
                    bind()
                }
            }, MoreExecutors.directExecutor())
        }
    }

    override fun onDetachedFromWindow() {
        loadCover(null, null)
        controller?.removeListener(listener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDetachedFromWindow()
    }

    private fun openPlayer() {
        ContextCompat.startActivity(
            context,
            android.content.Intent(context, AudioPlayerActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            null
        )
    }

    private fun bind() {
        val player = controller
        val showPlayer = player != null && player.mediaItemCount > 0 &&
            player.playbackState != Player.STATE_IDLE
        isVisible = showPlayer
        if (!showPlayer) {
            loadCover(null, null)
            return
        }
        val item = player.currentMediaItem
        val metadata = player.mediaMetadata
        val uri = item?.audioFileUri
        val tag = uri?.let { AudioTagLoader.get(it) }
        binding.title.text = tag?.title
            ?: metadata.title
            ?: uri?.lastPathSegment
            ?: context.getString(R.string.audio_player_title)
        // 紧凑控件只显示曲名；艺术家/专辑并入无障碍描述
        val artist = listOfNotNull(
            tag?.artist ?: metadata.artist?.toString()?.takeIf { it.isNotBlank() },
            tag?.album ?: metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
        ).distinct().joinToString(" · ")
        binding.card.contentDescription =
            if (artist.isEmpty()) binding.title.text
            else "${binding.title.text} · $artist"
        binding.playPause.setImageResource(
            if (player.isPlaying) R.drawable.player_icon_pause_24dp
            else R.drawable.player_icon_play_24dp
        )
        binding.title.isSelected = true
        if (uri != null && tag == null) {
            AudioTagLoader.loadAsync(context, uri) {
                post { if (isAttachedToWindow) bind() }
            }
        }
        loadCover(uri, metadata.artworkData)
    }

    private fun loadCover(uri: android.net.Uri?, artwork: ByteArray?) {
        if (uri?.networkAudioPath != null) {
            if (uri == lastCoverUri && lastRemoteArtwork.contentEquals(artwork)) return
            lastCoverUri = uri
            lastRemoteArtwork = artwork
            ++coverToken
            AudioTagLoader.showPlaybackArtwork(binding.cover, artwork)
            return
        }
        if (uri == lastCoverUri) return
        lastCoverUri = uri
        lastRemoteArtwork = null
        AudioTagLoader.cancelPlaybackArtwork(binding.cover)
        val token = ++coverToken
        if (uri == null) {
            binding.cover.setImageResource(R.drawable.player_icon_album_48dp)
            return
        }
        val cached = AudioTagLoader.getCover(uri)
        if (cached != null && !cached.isRecycled) {
            binding.cover.setImageBitmap(cached)
            binding.cover.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            return
        }
        binding.cover.setImageResource(R.drawable.player_icon_album_48dp)
        COVER_EXECUTOR.execute {
            var retriever: MediaMetadataRetriever? = null
            val bitmap = runCatching {
                retriever = MediaMetadataRetriever()
                retriever!!.setDataSource(context.applicationContext, uri)
                retriever!!.embeddedPicture?.let { bytes ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()
            runCatching { retriever?.release() }
            if (bitmap != null) {
                AudioTagLoader.putCover(uri, bitmap)
            }
            post {
                if (token == coverToken && bitmap != null && !bitmap.isRecycled) {
                    binding.cover.setImageBitmap(bitmap)
                    binding.cover.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                }
            }
        }
    }

    companion object {
        private val COVER_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "audio-mini-cover").apply { isDaemon = true }
        }
    }
}
