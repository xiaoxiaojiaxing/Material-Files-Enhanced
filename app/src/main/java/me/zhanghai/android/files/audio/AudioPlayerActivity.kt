/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.content.ComponentName
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.MediaItem
import me.zhanghai.android.files.app.AppActivity
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.AudioPlayerActivityBinding
import me.zhanghai.android.files.databinding.AudioPlayerQueueItemBinding
import java.util.concurrent.Executors

/**
 * Native "now playing" screen. [AudioPlaybackService] owns the queue and background
 * playback; this activity is only a controller attached through [MediaController].
 *
 * Integrates the Gramophone (留声机) player feature set: favorites, playback speed,
 * sleep timer and queue management on top of the core transport controls.
 */
class AudioPlayerActivity : AppActivity() {
    private lateinit var binding: AudioPlayerActivityBinding
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val queueAdapter = QueueAdapter()
    private var isUserSeeking = false
    private var progressLoopStarted = false
    private var coverLoadToken = 0

    private val controllerListener: Player.Listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            updatePlayer()
            if (events.containsAny(
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED
                )
            ) {
                queueAdapter.notifyDataSetChanged()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            binding.title.text = getString(R.string.audio_player_playback_error)
        }
    }

    private val progressUpdater = object : Runnable {
        override fun run() {
            updateProgress()
            updateSleepLabel()
            // 歌词时间联动
            binding.lrcView?.takeIf { showingLyrics && it.visibility == View.VISIBLE }
                ?.updateTime(controller?.currentPosition ?: 0L)
            if (!isFinishing && !isDestroyed) {
                binding.root.postDelayed(this, PROGRESS_UPDATE_INTERVAL_MS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = AudioPlayerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 沉浸式状态栏/导航栏：edge-to-edge 后自行消费 insets
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // 竖屏折叠动画：向下滚动队列时专辑图向上收缩，让出可视空间
        binding.appBarLayout.takeIf { it.visibility == android.view.View.VISIBLE }?.let { appBar ->
            val coverContainer = binding.coverContainer
            val cover = binding.cover
            appBar.addOnOffsetChangedListener(
                AppBarLayout.OnOffsetChangedListener { _, verticalOffset ->
                    val totalRange = appBar.totalScrollRange.takeIf { it > 0 } ?: return@OnOffsetChangedListener
                    val fraction = 1f - (-verticalOffset.toFloat() / totalRange).coerceIn(0f, 1f)
                    // 折叠过程中封面从 1.0 缩到 0.55，透明度略降，形成"向上缩小"效果
                    val scale = 0.55f + 0.45f * fraction
                    cover.scaleX = scale
                    cover.scaleY = scale
                    cover.alpha = 0.5f + 0.5f * fraction
                    coverContainer.alpha = 0.3f + 0.7f * fraction
                }
            )
        }
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.queue.layoutManager = LinearLayoutManager(this)
        binding.queue.adapter = queueAdapter
        binding.playPause.setOnClickListener { togglePlayPause() }
        binding.previous.setOnClickListener { controller?.seekToPreviousMediaItem() }
        binding.next.setOnClickListener { controller?.seekToNextMediaItem() }
        binding.rewind.setOnClickListener { controller?.seekBack() }
        binding.forward.setOnClickListener { controller?.seekForward() }
        binding.shuffle.setOnClickListener {
            val player = controller ?: return@setOnClickListener
            player.shuffleModeEnabled = !player.shuffleModeEnabled
            updatePlayer()
        }
        binding.repeat.setOnClickListener { cycleRepeatMode() }
        binding.favorite.setOnClickListener { toggleFavorite() }
        binding.speed.setOnClickListener { showSpeedDialog() }
        binding.sleepTimer.setOnClickListener { showSleepTimerDialog() }
        binding.clearQueue.setOnClickListener { confirmClearQueue() }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                controller?.seekTo(seekBar.progress.toLong())
                isUserSeeking = false
            }

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.position.text = formatTime(progress.toLong())
                }
            }
        })
        // 默认速度（倍速在服务侧生效，这里同步显示）
        binding.speedLabel.text = getString(
            R.string.audio_player_speed_format, AudioPrefs.getSpeed(this)
        )
        setupCoverSwipe()
        val token = SessionToken(this, ComponentName(this, AudioPlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { future ->
            future.addListener({
                runCatching { future.get() }.onSuccess { mediaController ->
                    controller = mediaController
                    mediaController.addListener(controllerListener)
                    // Restored speed applies to the shared player.
                    mediaController.setPlaybackSpeed(AudioPrefs.getSpeed(this))
                    updatePlayer()
                    queueAdapter.notifyDataSetChanged()
                }
            }, MoreExecutors.directExecutor())
        }
    }

    private fun togglePlayPause() {
        val player = controller ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            player.play()
        }
        updatePlayer()
    }

    private fun cycleRepeatMode() {
        val player = controller ?: return
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        updatePlayer()
    }

    private fun currentUri() =
        controller?.currentMediaItem?.let { it.localConfiguration?.uri ?: it.requestMetadata.mediaUri }

    private fun toggleFavorite() {
        val uri = currentUri() ?: return
        val nowFavorite = AudioPrefs.toggleFavorite(this, uri)
        Toast.makeText(
            this,
            getString(
                if (nowFavorite) R.string.audio_player_favorite
                else R.string.audio_player_unfavorite
            ),
            Toast.LENGTH_SHORT
        ).show()
        updatePlayer()
    }

    private fun showSpeedDialog() {
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        val labels = speeds.map { getString(R.string.audio_player_speed_format, it) }.toTypedArray()
        val current = controller?.playbackParameters?.speed ?: AudioPrefs.getSpeed(this)
        val checked = speeds.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
            .coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.audio_player_speed)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val speed = speeds[which]
                controller?.setPlaybackSpeed(speed)
                AudioPrefs.setSpeed(this, speed)
                binding.speedLabel.text = getString(R.string.audio_player_speed_format, speed)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSleepTimerDialog() {
        val minutes = intArrayOf(15, 30, 45, 60, 90)
        val labels = minutes.map { getString(R.string.audio_player_sleep_timer_minutes, it) }
            .toMutableList()
        labels.add(0, getString(R.string.audio_player_sleep_timer_off))
        AlertDialog.Builder(this)
            .setTitle(R.string.audio_player_sleep_timer)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    AudioPlaybackService.setSleepTimerMinutes(this, null)
                    Toast.makeText(this, R.string.audio_player_sleep_timer_cancel, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    val mins = minutes[which - 1]
                    AudioPlaybackService.setSleepTimerMinutes(this, mins)
                    Toast.makeText(
                        this,
                        getString(
                            R.string.audio_player_sleep_timer_set,
                            getString(R.string.audio_player_sleep_timer_minutes, mins)
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                updateSleepLabel()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClearQueue() {
        if (controller?.mediaItemCount == 0) return
        AlertDialog.Builder(this)
            .setTitle(R.string.audio_player_clear_queue)
            .setMessage(R.string.audio_player_clear_queue_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                controller?.let {
                    it.stop()
                    it.clearMediaItems()
                }
                queueAdapter.notifyDataSetChanged()
                updatePlayer()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updatePlayer() {
        val current = controller ?: return
        val metadata = current.mediaMetadata
        val uri = current.currentMediaItem?.localConfiguration?.uri
            ?: current.currentMediaItem?.requestMetadata?.mediaUri
        val tag = uri?.let { AudioTagLoader.get(it) }
        if (uri != null && tag == null) {
            AudioTagLoader.loadAsync(this, uri) {
                binding.root.post { if (!isDestroyed) updatePlayer() }
            }
        }
        binding.title.text = tag?.title
            ?: metadata.title
            ?: uri?.lastPathSegment
            ?: getString(R.string.audio_player_title)
        binding.title.isSelected = true
        binding.artist.text = listOfNotNull(
            metadata.artist?.toString()?.takeIf { it.isNotBlank() },
            tag?.artist,
            metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() },
            tag?.album
        ).distinct().joinToString(" · ").ifEmpty { getString(R.string.audio_player_unknown_artist) }
        binding.playPause.setImageResource(
            if (current.isPlaying) R.drawable.player_icon_pause_24dp
            else R.drawable.player_icon_play_24dp
        )
        binding.shuffle.alpha = if (current.shuffleModeEnabled) 1f else 0.4f
        when (current.repeatMode) {
            Player.REPEAT_MODE_ONE -> {
                binding.repeat.setImageResource(R.drawable.player_icon_repeat_one_24dp)
                binding.repeat.alpha = 1f
            }
            Player.REPEAT_MODE_ALL -> {
                binding.repeat.setImageResource(R.drawable.player_icon_repeat_24dp)
                binding.repeat.alpha = 1f
            }
            else -> {
                binding.repeat.setImageResource(R.drawable.player_icon_repeat_24dp)
                binding.repeat.alpha = 0.4f
            }
        }
        val favorite = uri != null && AudioPrefs.isFavorite(this, uri)
        binding.favorite.setImageResource(
            if (favorite) R.drawable.player_icon_favorite_24dp
            else R.drawable.player_icon_favorite_border_24dp
        )
        binding.favorite.alpha = if (favorite) 1f else 0.6f
        val speed = current.playbackParameters.speed
        binding.speedLabel.text = getString(R.string.audio_player_speed_format, speed)
        binding.speed.alpha = if (speed == 1f) 0.6f else 1f
        updateProgress()
        updateSleepLabel()
        loadCover(current.currentMediaItem)
        // 曲目切换时加载歌词（复用上方 uri 变量）
        if (uri != null && uri != lastLyricsUri) {
            lastLyricsUri = uri
            loadLyrics(uri)
        }
    }

    private var lastLyricsUri: Uri? = null

    private fun updateSleepLabel() {
        val remaining = AudioPlaybackService.sleepTimerRemainingMs(this)
        binding.sleepTimer.alpha = if (remaining > 0) 1f else 0.6f
        binding.sleepLabel.text = if (remaining > 0) {
            val totalSeconds = (remaining / 1000).coerceAtLeast(0)
            String.format(
                java.util.Locale.ROOT, "%d:%02d", totalSeconds / 60, totalSeconds % 60
            )
        } else {
            ""
        }
    }

    private fun updateProgress() {
        val current = controller ?: return
        val duration = current.duration.takeIf { it > 0 } ?: 0L
        val position = current.currentPosition.coerceAtLeast(0L)
        binding.seekBar.max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (!isUserSeeking) {
            binding.seekBar.progress = position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        binding.position.text = formatTime(position)
        binding.duration.text = formatTime(duration)
    }

    /** Best-effort embedded cover art; never blocks the UI thread. */
    private fun loadCover(item: MediaItem?) {
        val uri = item?.localConfiguration?.uri ?: item?.requestMetadata?.mediaUri
        if (uri == null) {
            binding.cover.setImageResource(R.drawable.player_icon_album_48dp)
            return
        }
        AudioTagLoader.getCover(uri)?.let { cached ->
            if (!cached.isRecycled) {
                binding.cover.setImageBitmap(cached)
                binding.cover.scaleType = ImageView.ScaleType.CENTER_CROP
                return
            }
        }
        val token = ++coverLoadToken
        binding.cover.setImageResource(R.drawable.player_icon_album_48dp)
        COVER_EXECUTOR.execute {
            var retriever: MediaMetadataRetriever? = null
            val bitmap = runCatching {
                retriever = MediaMetadataRetriever()
                retriever!!.setDataSource(applicationContext, uri)
                retriever!!.embeddedPicture?.let { bytes ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()
            runCatching { retriever?.release() }
            if (bitmap != null) {
                AudioTagLoader.putCover(uri, bitmap)
            }
            binding.root.post {
                if (token == coverLoadToken && bitmap != null && !bitmap.isRecycled && !isDestroyed) {
                    binding.cover.setImageBitmap(bitmap)
                    binding.cover.scaleType = ImageView.ScaleType.CENTER_CROP
                }
            }
        }
    }

    // ---- 歌词：加载 + 跟手滑动切换 ----

    private var lrcToken = 0
    private var showingLyrics = false

    /** 设置专辑图区域的左右滑动手势：封面 ↔ 歌词，跟手渐入。
     *  手动追踪 + requestDisallowInterceptTouchEvent，避免被 AppBarLayout 抢走。 */
    private fun setupCoverSwipe() {
        // isShown 检查整条父链可见性（coverContainer 在横屏是 GONE 父链下的 stub）
        val swipeTarget = if (binding.coverContainer.isShown) {
            binding.coverContainer
        } else {
            binding.cover
        }
        val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0f
        var startY = 0f
        var lastX = 0f
        var dragging = false

        // 点按封面也可切换歌词（双保险）
        swipeTarget.setOnClickListener {
            if (binding.lrcView?.lines?.isNotEmpty() == true) {
                animateShowLyrics(!showingLyrics)
            }
        }
        swipeTarget.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    lastX = event.rawX
                    dragging = false
                    // 不消费 DOWN：让 clickable 视图的 click 机制正常工作
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    // 水平位移超过阈值 且 水平主导 → 拦截所有父容器的滚动拦截
                    if (!dragging && kotlin.math.abs(dx) > touchSlop * 2 &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f
                    ) {
                        dragging = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) {
                        // 跟手移动封面/歌词
                        val width = view.width.coerceAtLeast(1)
                        val progress = (kotlin.math.abs(dx) / width).coerceIn(0f, 1f)
                        if (!showingLyrics && dx < 0) {
                            // 向左拖：封面跟手左移渐隐、歌词渐入
                            binding.cover.translationX = dx
                            binding.cover.alpha = 1f - progress * 0.7f
                            binding.lrcView?.apply {
                                visibility = View.VISIBLE
                                alpha = progress
                                translationX = dx * 0.5f
                            }
                        } else if (showingLyrics && dx > 0) {
                            // 向右拖：歌词跟手右移渐隐、封面渐入
                            binding.lrcView?.let { lrc ->
                                lrc.translationX = dx * 0.5f
                                lrc.alpha = 1f - progress * 0.7f
                            }
                            binding.cover.apply {
                                visibility = View.VISIBLE
                                alpha = progress
                                translationX = dx
                            }
                        }
                        lastX = event.rawX
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - startX
                    val width = view.width.coerceAtLeast(1)
                    if (dragging && kotlin.math.abs(dx) > width * 0.25f) {
                        // 拖过 25% → 切换
                        animateShowLyrics(!showingLyrics)
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        dragging = false
                        true
                    } else if (dragging) {
                        // 未过阈值 → 回弹
                        animateShowLyrics(showingLyrics)
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        dragging = false
                        true
                    } else {
                        // 非拖动 = 点击 → 返回 false 让 click listener 处理
                        false
                    }
                }
                else -> false
            }
        }
    }

    /** 封面 ↔ 歌词切换动画（跟手渐入 / 平滑切换） */
    private fun animateShowLyrics(show: Boolean) {
        val cover = binding.cover
        val lrc = binding.lrcView ?: return
        val slideDistance = (binding.coverContainer.width * 0.3f).takeIf { it > 0f } ?: 200f
        showingLyrics = show
        if (show) {
            lrc.visibility = View.VISIBLE
            lrc.alpha = 0f
            lrc.translationX = slideDistance
            lrc.animate().alpha(1f).translationX(0f).setDuration(280).start()
            cover.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(280).start()
        } else {
            cover.visibility = View.VISIBLE
            cover.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(280).start()
            lrc.animate().alpha(0f).translationX(slideDistance)
                .setDuration(280).withEndAction { lrc.visibility = View.INVISIBLE }.start()
        }
    }

    /** 加载歌词：优先同目录同名 .lrc 文件，回退内嵌歌词 */
    private fun loadLyrics(uri: Uri?) {
        if (uri == null) return
        val token = ++lrcToken
        LYRICS_EXECUTOR.execute {
            val lrcText = findLrcFile(uri)?.let { readText(applicationContext, it) }
            val embedded = if (lrcText == null) EmbeddedLyrics.extract(applicationContext, uri) else null
            val content = lrcText ?: embedded
            val parsed = content?.let { LrcParser.parse(it) } ?: emptyList()
            binding.root.post {
                if (token != lrcToken || isDestroyed) return@post
                binding.lrcView?.lines = parsed
                if (parsed.isNotEmpty()) {
                    // 当前曲目有歌词时，右上角显示切换提示（缩小图标）
                    binding.lrcView?.updateTime(controller?.currentPosition ?: 0L)
                }
            }
        }
    }

    /** 由歌曲 URI 推导同目录同名 .lrc 文件 URI */
    private fun findLrcFile(songUri: Uri): Uri? {
        val path = songUri.path ?: return null
        val lrcPath = if (path.contains('.')) {
            path.substringBeforeLast('.') + ".lrc"
        } else {
            "$path.lrc"
        }
        return songUri.buildUpon().path(lrcPath).build()
    }

    private fun readText(context: android.content.Context, uri: Uri): String? = try {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
    } catch (_: Exception) {
        null
    }

    private fun formatTime(milliseconds: Long): String {
        val totalSeconds = (milliseconds / 1000).coerceAtLeast(0)
        return String.format(java.util.Locale.ROOT, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }

    override fun onStart() {
        super.onStart()
        if (!progressLoopStarted) {
            progressLoopStarted = true
            binding.root.post(progressUpdater)
        }
    }

    override fun onStop() {
        binding.root.removeCallbacks(progressUpdater)
        progressLoopStarted = false
        super.onStop()
    }

    override fun onDestroy() {
        controller?.removeListener(controllerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }

    private inner class QueueAdapter : RecyclerView.Adapter<QueueAdapter.Holder>() {
        inner class Holder(val binding: AudioPlayerQueueItemBinding) :
            RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(
                AudioPlayerQueueItemBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
            )

        override fun getItemCount(): Int = controller?.mediaItemCount ?: 0

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val player = controller ?: return
            val item = player.getMediaItemAt(position)
            val metadata = item.mediaMetadata
            val isCurrent = position == player.currentMediaItemIndex
            val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
            val tag = uri?.let { AudioTagLoader.get(it) }
            // 当前曲目优先用播放器实时元数据（Media3 边播边提取），其余行用标签缓存。
            val title = tag?.title
                ?: (if (isCurrent) player.mediaMetadata.title else null)
                ?: metadata.title
                ?: uri?.lastPathSegment
                ?: "?"
            val artist = (if (isCurrent) player.mediaMetadata.artist else null)
                ?: tag?.artist
                ?: metadata.artist
                ?: tag?.album
                ?: ""
            holder.binding.index.text = (position + 1).toString()
            holder.binding.title.text = title
            holder.binding.artist.text = artist
            holder.binding.title.alpha = if (isCurrent) 1f else 0.7f
            holder.binding.index.alpha = if (isCurrent) 1f else 0.5f
            if (uri != null && tag == null) {
                AudioTagLoader.loadAsync(holder.binding.root.context, uri) {
                    // 队列很短，整表刷新即可，避免 holder 复用导致的错位更新
                    binding.root.post {
                        if (!isDestroyed) {
                            queueAdapter.notifyDataSetChanged()
                        }
                    }
                }
            }
            holder.binding.root.setOnClickListener {
                controller?.let {
                    it.seekToDefaultPosition(position)
                    it.play()
                }
            }
            // 长按移除该曲目（留声机队列管理）
            holder.binding.root.setOnLongClickListener {
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) {
                    controller?.removeMediaItem(index)
                    queueAdapter.notifyDataSetChanged()
                    updatePlayer()
                    true
                } else {
                    false
                }
            }
        }
    }

    companion object {
        private const val PROGRESS_UPDATE_INTERVAL_MS = 500L
        private val COVER_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "audio-cover").apply { isDaemon = true }
        }
        private val LYRICS_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "audio-lyrics").apply { isDaemon = true }
        }
    }
}
