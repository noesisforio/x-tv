package com.xlinetv.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import kotlin.math.pow
import kotlin.math.roundToLong
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.TweetItem
import com.xlinetv.app.databinding.ActivityVideoBinding
import com.xlinetv.app.media.ProxyGlideRegistrar
import com.xlinetv.app.media.SharedPlayerHolder
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Douyin-style TV Short Video viewer:
 * - 1.0s auto-hide HUD after first rendered frame
 * - 2-line compact bottom caption over black gradient scrim
 * - Side-by-side animated 430dp split comments pane (video stays on left, full video post + comments on right!)
 * - Rounded-rectangle focus indicator on Douyin right rail
 * - Explicit-pause-only play emblem (never shown during loading/buffering)
 */
class ShortVideoActivity : AppCompatActivity() {

    private lateinit var b: ActivityVideoBinding
    private lateinit var player: ExoPlayer
    private lateinit var commentsAdapter: TweetAdapter

    private val queue = ArrayList<TweetItem>()
    private val modified = LinkedHashMap<String, TweetItem>()
    private var currentIndex = 0
    private var nextCursor: String? = null
    private var fetchingMore = false
    private var pendingAdvanceDown = false
    private var isMuted = false
    private var userPaused = false
    private var commentsOpen = false
    private var lastThumbUrl: String = ""
    private var commentsJob: Job? = null

    private val slideInterpolator = DecelerateInterpolator(1.6f)
    private val splitInterpolator = DecelerateInterpolator(1.6f)
    private val handler = Handler(Looper.getMainLooper())

    // 60fps precision scrubbing state (tap = exact ±1s, hold = fast smooth progressive scrub)
    private var isScrubbing = false
    private var seekSessionActive = false
    private var scrubDir = 0 // -1 left, +1 right, 0 idle
    private var scrubPosMs = 0L
    private var scrubHoldSeconds = 0f
    private var scrubLoopRunning = false
    private var scrubLastFrameNanos = 0L

    private val hideOverlayTask = Runnable {
        if (!isActionFocused() && !commentsOpen && !userPaused && !isScrubbing && !seekSessionActive && player.isPlaying) {
            b.videoOverlay.animate().alpha(0f).setDuration(220).start()
        }
    }
    private val commitScrubTask = Runnable {
        commitScrubSeek()
    }
    private val hideSeekTimeTask = Runnable {
        if (!isScrubbing) {
            seekSessionActive = false
            b.tvSeekTime.animate().alpha(0f).setDuration(180).withEndAction {
                if (!isScrubbing && !seekSessionActive) b.tvSeekTime.visibility = View.GONE
            }.start()
        }
    }
    private val scrubFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!scrubLoopRunning || isFinishing || scrubDir == 0) {
                scrubLoopRunning = false
                return
            }
            val dur = player.duration
            if (dur <= 0L) {
                scrubLoopRunning = false
                return
            }
            val dt = if (scrubLastFrameNanos == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - scrubLastFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            }
            scrubLastFrameNanos = frameTimeNanos
            scrubHoldSeconds += dt

            // Wait 100ms after initial tap before continuous hold-scrubbing kicks in
            if (scrubHoldSeconds > 0.10f) {
                val holdElapsed = (scrubHoldSeconds - 0.10f).coerceAtMost(1.4f)
                val t = (holdElapsed / 1.4f).coerceIn(0f, 1f)
                // Fast, responsive progressive scrub: starts at 5s/s and ramps up to 18s/s..60s/s
                val maxRateMsPerSec = ((dur / 5f).coerceIn(18_000f, 60_000f))
                val baseRateMsPerSec = 5_000f
                val rate = baseRateMsPerSec + (maxRateMsPerSec - baseRateMsPerSec) * t.toDouble().pow(1.35).toFloat()
                scrubPosMs = (scrubPosMs + scrubDir * (rate * dt).roundToLong()).coerceIn(0L, dur)
                renderScrubUi(scrubPosMs, dur)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isScrubbing) {
                val dur = player.duration
                if (dur > 0) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    b.progressPlayback.progress = ((pos * 10000L) / dur).toInt().coerceIn(0, 10000)
                }
            }
            handler.postDelayed(this, 100L)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            b.progressVideo.visibility = View.GONE
            b.ivVideoPoster.animate().alpha(0f).setDuration(220L).withEndAction {
                b.ivVideoPoster.visibility = View.GONE
            }.start()
            if (!userPaused && !commentsOpen && !isActionFocused()) {
                scheduleHideOverlay()
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            b.progressVideo.visibility = if (state == Player.STATE_BUFFERING && !userPaused) View.VISIBLE else View.GONE
            if (state == Player.STATE_ENDED) {
                if (!commentsOpen && XLineApp.instance.prefs.videoAutoPlayNext && currentIndex < queue.lastIndex) {
                    playIndex(currentIndex + 1, slideDir = 1)
                } else {
                    player.seekTo(0)
                    player.playWhenReady = true
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            b.ivPaused.visibility = if (userPaused) View.VISIBLE else View.GONE
            if (isPlaying && !commentsOpen && !isActionFocused()) scheduleHideOverlay()
        }

        override fun onPlayerError(error: PlaybackException) {
            b.progressVideo.visibility = View.GONE
            Toast.makeText(this@ShortVideoActivity, "视频播放失败", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityVideoBinding.inflate(layoutInflater)
        setContentView(b.root)

        @Suppress("UNCHECKED_CAST", "DEPRECATION")
        val incoming = intent.getSerializableExtra(EXTRA_VIDEOS) as? ArrayList<TweetItem>
        if (incoming.isNullOrEmpty()) {
            finish()
            return
        }
        queue.addAll(incoming)
        currentIndex = intent.getIntExtra(EXTRA_START_INDEX, 0).coerceIn(0, queue.lastIndex)
        nextCursor = intent.getStringExtra(EXTRA_CURSOR)

        player = SharedPlayerHolder.acquire(this, XLineApp.instance.httpClient)
        player.setSeekParameters(SeekParameters.EXACT)
        b.playerView.player = player
        player.addListener(playerListener)

        setupCommentsPane()
        wireActionButtons()
        lockRightRail(true)
        b.videoRoot.requestFocus()
        playIndex(currentIndex, slideDir = 0)
    }

    private fun lockRightRail(locked: Boolean) {
        b.layoutVideoActions.descendantFocusability = if (locked) {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
    }

    private fun setupCommentsPane() {
        commentsAdapter = TweetAdapter(
            forceSpineForReplies = false,
            isDetailMode = true,
            isReplyPane = true,
            hasVideoPostHeader = true,
            onOpenTweet = { tweet, _ ->
                if (tweet.primaryVideo != null) {
                    closeCommentsSplit(immediate = true)
                    queue.add(currentIndex + 1, tweet)
                    playIndex(currentIndex + 1, slideDir = 1)
                }
            },
            onOpenReplies = { _ -> },
            onToggleLike = { tweet, pos -> toggleCommentLike(tweet, pos) },
            onToggleBookmark = { tweet, pos -> toggleCommentBookmark(tweet, pos) },
            onFocusRail = { closeCommentsSplit(immediate = false) },
            onRequestTranslate = { tweet ->
                val app = XLineApp.instance
                if (app.prefs.autoTranslate && tweet.translatedText.isNullOrBlank()) {
                    lifecycleScope.launch {
                        val zh = app.translator.translateToZh(tweet.id, tweet.text)
                        if (!isFinishing && !zh.isNullOrBlank()) {
                            commentsAdapter.updateTranslationById(tweet.id, zh)
                        }
                    }
                }
            },
            onRequestTranslateQuote = { tweet ->
                val quote = tweet.quoted ?: return@TweetAdapter
                val app = XLineApp.instance
                if (app.prefs.autoTranslate && quote.translatedText.isNullOrBlank()) {
                    lifecycleScope.launch {
                        val zh = app.translator.translateToZh("q_${quote.id}", quote.text)
                        if (!isFinishing && !zh.isNullOrBlank()) {
                            commentsAdapter.updateQuoteTranslationById(tweet.id, zh)
                        }
                    }
                }
            },
            onLongPressTranslate = { tweet -> handleCommentLongPressTranslate(tweet) }
        )
        b.rvVideoComments.layoutManager = TvLinearLayoutManager(this)
        b.rvVideoComments.adapter = commentsAdapter
        b.rvVideoComments.itemAnimator = null
    }

    private fun handleCommentLongPressTranslate(tweet: TweetItem) {
        val app = XLineApp.instance
        val cached = tweet.translatedText ?: app.translator.cached(tweet.id)
        if (!cached.isNullOrBlank()) {
            val nowOriginal = commentsAdapter.toggleOriginalById(tweet.id)
            Toast.makeText(this, if (nowOriginal) "已显示原文" else "已显示译文", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在翻译...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val zh = app.translator.translateToZh(tweet.id, tweet.text, force = true)
            if (isFinishing) return@launch
            if (!zh.isNullOrBlank()) {
                commentsAdapter.updateTranslationById(tweet.id, zh, forceShowTranslated = true)
            } else {
                Toast.makeText(this@ShortVideoActivity, "无需翻译或翻译失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Pure GPU-accelerated 60fps side-by-side split animation (ZERO layout passes during animation!):
     * - videoContainer smoothly scales with pivotX=0 to fit exact left space beside the 430dp comments pane
     * - layoutCommentsDrawer slides smoothly via pure translationX on a hardware layer
     */
    private fun openCommentsSplit() {
        val tweet = queue.getOrNull(currentIndex) ?: return
        if (commentsOpen) return
        commentsOpen = true
        handler.removeCallbacks(hideOverlayTask)

        lockRightRail(true)
        b.videoOverlay.animate().cancel()
        b.videoOverlay.animate().alpha(0f).setDuration(150L).start()

        val drawerW = 430f * resources.displayMetrics.density
        val rootW = b.videoRoot.width.coerceAtLeast(1280).toFloat()
        val rootH = b.videoRoot.height.coerceAtLeast(720).toFloat()
        val targetScale = ((rootW - drawerW) / rootW).coerceIn(0.45f, 0.85f)

        // GPU-scale videoContainer cleanly into the left space (zero TextureView reallocation!)
        b.videoContainer.pivotX = 0f
        b.videoContainer.pivotY = rootH * 0.5f
        b.videoContainer.animate().cancel()
        b.videoContainer.animate()
            .scaleX(targetScale)
            .scaleY(targetScale)
            .setDuration(440L)
            .setInterpolator(splitInterpolator)
            .withLayer()
            .start()

        // GPU-slide 430dp comments pane in from the right edge
        b.layoutCommentsDrawer.animate().cancel()
        b.layoutCommentsDrawer.visibility = View.VISIBLE
        b.layoutCommentsDrawer.translationX = drawerW
        b.layoutCommentsDrawer.animate()
            .translationX(0f)
            .setDuration(440L)
            .setInterpolator(splitInterpolator)
            .withLayer()
            .start()

        // Top of right pane immediately displays the COMPLETE untruncated video post content
        commentsAdapter.setVideoPostHeader(tweet, repliesCount = tweet.replyCount, loaded = false)
        commentsAdapter.submitList(emptyList())
        b.tvCommentsEmpty.visibility = View.GONE
        b.progressComments.visibility = View.VISIBLE
        b.tvDrawerCommentsTitle.text =
            if (tweet.replyCount > 0) "评论 · ${TweetAdapter.formatCount(tweet.replyCount)}" else "评论"

        b.rvVideoComments.post {
            b.rvVideoComments.findViewHolderForAdapterPosition(0)?.itemView
                ?.findViewById<View>(R.id.layoutVideoHeaderContent)?.requestFocus()
        }

        commentsJob?.cancel()
        commentsJob = lifecycleScope.launch {
            val res = XLineApp.instance.api.fetchTweetDetail(tweet.id)
            if (isFinishing || !commentsOpen) return@launch
            b.progressComments.visibility = View.GONE
            res.onSuccess { page ->
                val richFocal = page.focalTweet?.let { f ->
                    if (f.translatedText.isNullOrBlank() && !tweet.translatedText.isNullOrBlank()) {
                        f.copy(translatedText = tweet.translatedText)
                    } else f
                } ?: tweet
                commentsAdapter.setVideoPostHeader(richFocal, repliesCount = page.replies.size, loaded = true)
                commentsAdapter.submitList(page.replies)
                b.tvDrawerCommentsTitle.text = if (page.replies.isNotEmpty()) "评论 · ${page.replies.size}" else "评论"
                b.tvCommentsEmpty.visibility = if (page.replies.isEmpty()) View.VISIBLE else View.GONE
            }.onFailure {
                b.tvCommentsEmpty.visibility = View.VISIBLE
                b.tvCommentsEmpty.text = it.message ?: "加载评论失败"
            }
        }
    }

    private fun closeCommentsSplit(immediate: Boolean) {
        if (!commentsOpen) return
        commentsOpen = false
        commentsJob?.cancel()

        val drawerW = 430f * resources.displayMetrics.density
        b.videoContainer.animate().cancel()
        b.layoutCommentsDrawer.animate().cancel()

        if (immediate) {
            b.videoContainer.scaleX = 1f
            b.videoContainer.scaleY = 1f
            b.layoutCommentsDrawer.translationX = drawerW
            b.layoutCommentsDrawer.visibility = View.GONE
            b.videoOverlay.alpha = 1f
            lockRightRail(true)
            b.videoRoot.requestFocus()
        } else {
            b.videoContainer.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(380L)
                .setInterpolator(splitInterpolator)
                .withLayer()
                .start()

            b.layoutCommentsDrawer.animate()
                .translationX(drawerW)
                .setDuration(380L)
                .setInterpolator(splitInterpolator)
                .withLayer()
                .withEndAction {
                    if (!commentsOpen) b.layoutCommentsDrawer.visibility = View.GONE
                }
                .start()

            lockRightRail(false)
            b.btnVideoThread.requestFocus()
            wakeOverlay(autoHide = false)
        }
    }

    private fun wireActionButtons() {
        b.btnVideoAvatar.setOnClickListener {
            val tweet = queue.getOrNull(currentIndex) ?: return@setOnClickListener
            if (tweet.authorHandle.isNotBlank()) {
                ProfileActivity.start(
                    this,
                    handle = tweet.authorHandle,
                    name = tweet.authorName,
                    avatarUrl = tweet.authorAvatarUrl,
                    isVerified = tweet.isVerified
                )
            }
        }
        b.btnVideoLike.setOnClickListener { toggleLikeCurrent() }
        b.btnVideoBookmark.setOnClickListener { toggleBookmarkCurrent() }
        b.btnVideoThread.setOnClickListener { openCommentsSplit() }
        b.btnVideoMute.setOnClickListener {
            isMuted = !isMuted
            player.volume = if (isMuted) 0f else 1f
            b.btnVideoMute.setImageResource(
                if (isMuted) R.drawable.ic_video_volume_off_filled else R.drawable.ic_video_volume_on_filled
            )
        }

        val actionFocusListener = View.OnFocusChangeListener { _, hasFocus ->
            if (hasFocus && !commentsOpen) wakeOverlay(autoHide = false)
        }
        b.btnVideoAvatar.onFocusChangeListener = actionFocusListener
        b.btnVideoLike.onFocusChangeListener = actionFocusListener
        b.btnVideoBookmark.onFocusChangeListener = actionFocusListener
        b.btnVideoThread.onFocusChangeListener = actionFocusListener
        b.btnVideoMute.onFocusChangeListener = actionFocusListener
    }

    private fun playIndex(index: Int, slideDir: Int) {
        if (index !in queue.indices) return
        pendingAdvanceDown = false
        if (commentsOpen) closeCommentsSplit(immediate = true)
        val prevThumb = lastThumbUrl
        currentIndex = index
        userPaused = false
        lockRightRail(true)
        b.videoRoot.requestFocus()
        val tweet = queue[index]
        val video = tweet.primaryVideo ?: return
        XLineApp.instance.history.record(tweet)
        lastThumbUrl = video.thumbnailUrl

        if (slideDir != 0) {
            val screenH = b.videoContainer.height.coerceAtLeast(720).toFloat()
            if (prevThumb.isNotBlank()) {
                b.ivOutgoingPoster.visibility = View.VISIBLE
                b.ivOutgoingPoster.alpha = 1f
                b.ivOutgoingPoster.translationY = 0f
                Glide.with(this)
                    .load(prevThumb)
                    .apply(ProxyGlideRegistrar.lowMemOptions)
                    .into(b.ivOutgoingPoster)
                b.ivOutgoingPoster.animate().cancel()
                b.ivOutgoingPoster.animate()
                    .translationY(-slideDir * screenH)
                    .alpha(0.25f)
                    .setDuration(480L)
                    .setInterpolator(slideInterpolator)
                    .withEndAction { b.ivOutgoingPoster.visibility = View.GONE }
                    .start()
            }
            b.videoStage.animate().cancel()
            b.videoStage.translationY = slideDir * screenH
            b.videoStage.alpha = 0.7f
            b.videoStage.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(520L)
                .setInterpolator(slideInterpolator)
                .start()
        }

        b.ivVideoPoster.animate().cancel()
        b.ivVideoPoster.alpha = 1f
        b.ivVideoPoster.visibility = View.VISIBLE
        if (video.thumbnailUrl.isNotBlank()) {
            Glide.with(this)
                .load(video.thumbnailUrl)
                .apply(ProxyGlideRegistrar.lowMemOptions)
                .into(b.ivVideoPoster)
        } else {
            b.ivVideoPoster.setImageDrawable(null)
        }

        bindMetadata(tweet)
        wakeOverlay(autoHide = false)

        stopScrubbing(commit = false)
        b.progressPlayback.progress = 0
        b.tvSeekTime.visibility = View.GONE
        b.progressVideo.visibility = View.VISIBLE
        b.ivPaused.visibility = View.GONE

        player.stop()
        player.setMediaItem(ExoMediaItem.fromUri(video.mediaUrl))
        player.volume = if (isMuted) 0f else 1f
        player.prepare()
        player.playWhenReady = true

        if (!fetchingMore && currentIndex >= queue.lastIndex - 2) {
            prefetchMoreVideos(
                pinnedId = tweet.id,
                quickFirstBatch = currentIndex >= queue.lastIndex
            )
        }
    }

    private fun prefetchMoreVideos(pinnedId: String?, quickFirstBatch: Boolean = false) {
        if (fetchingMore) return
        fetchingMore = true
        val seenIds = queue.map { it.id }
        lifecycleScope.launch {
            val res = XLineApp.instance.api.fetchVideoTimeline(
                startCursor = nextCursor,
                pinnedTweetId = pinnedId,
                seenTweetIds = seenIds,
                targetCount = if (quickFirstBatch) 5 else 15
            )
            fetchingMore = false
            if (isFinishing) return@launch
            res.onSuccess { page ->
                if (!page.bottomCursor.isNullOrBlank()) {
                    nextCursor = page.bottomCursor
                }
                val existing = queue.mapTo(HashSet()) { it.id }
                val fresh = page.items.filter { it.primaryVideo != null && existing.add(it.id) }
                if (fresh.isNotEmpty()) {
                    queue.addAll(fresh)
                    if (pendingAdvanceDown && !commentsOpen && currentIndex < queue.lastIndex) {
                        pendingAdvanceDown = false
                        playIndex(currentIndex + 1, slideDir = 1)
                    } else if (queue.size < 6) {
                        // Top up in background after quick first batch so scrolling stays endless
                        prefetchMoreVideos(pinnedId = null, quickFirstBatch = false)
                    }
                } else if (pendingAdvanceDown) {
                    pendingAdvanceDown = false
                    Toast.makeText(this@ShortVideoActivity, "暂无更多视频", Toast.LENGTH_SHORT).show()
                }
            }.onFailure {
                if (pendingAdvanceDown) {
                    pendingAdvanceDown = false
                    Toast.makeText(this@ShortVideoActivity, "加载更多视频失败，请再试一次", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun bindMetadata(tweet: TweetItem) {
        b.tvVideoAuthor.text = "@${tweet.authorName}"
        b.tvVideoTime.text = if (tweet.createdAtRelative.isNotBlank()) "· ${tweet.createdAtRelative}" else ""

        val app = XLineApp.instance
        val autoTrans = app.prefs.autoTranslate
        val cachedTrans = tweet.translatedText ?: app.translator.cached(tweet.id)
        val rawCaption = if (autoTrans && !cachedTrans.isNullOrBlank()) cachedTrans else tweet.text
        applyCompactCaption(rawCaption)

        if (autoTrans && cachedTrans.isNullOrBlank() && tweet.text.isNotBlank() && app.translator.needsTranslation(tweet.text)) {
            val tweetId = tweet.id
            lifecycleScope.launch {
                val zh = app.translator.translateToZh(tweetId, tweet.text)
                if (!isFinishing && !zh.isNullOrBlank() && queue.getOrNull(currentIndex)?.id == tweetId) {
                    queue[currentIndex] = queue[currentIndex].copy(translatedText = zh)
                    applyCompactCaption(zh)
                }
            }
        }

        if (tweet.authorAvatarUrl.isNotBlank()) {
            Glide.with(this)
                .load(tweet.authorAvatarUrl)
                .apply(ProxyGlideRegistrar.lowMemOptions)
                .transform(CircleCrop())
                .override(108, 108)
                .into(b.ivVideoAvatar)
        } else {
            b.ivVideoAvatar.setImageResource(R.drawable.bg_avatar_placeholder)
        }
        refreshActionIcons(tweet)
    }

    private fun applyCompactCaption(raw: String) {
        val compact = raw
            .replace(Regex("""\r\n?"""), "\n")
            .replace(Regex("""\n[ \t]*\n+"""), "\n")
            .trim()
        b.tvVideoCaption.text = compact
        b.tvVideoCaption.visibility = if (compact.isNotBlank()) View.VISIBLE else View.GONE
    }

    private fun refreshActionIcons(tweet: TweetItem) {
        b.ivVideoLike.setImageResource(
            if (tweet.liked) R.drawable.ic_heart_filled else R.drawable.ic_video_heart_white
        )
        b.tvVideoLikeCount.text = TweetAdapter.formatCount(tweet.likeCount).ifEmpty { "赞" }
        b.tvVideoLikeCount.setTextColor(
            ContextCompat.getColor(this, if (tweet.liked) R.color.heart else R.color.ink_pure)
        )

        b.tvVideoReplyCount.text = TweetAdapter.formatCount(tweet.replyCount).ifEmpty { "评论" }

        b.ivVideoBookmark.setImageResource(
            if (tweet.bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_video_bookmark_white
        )
        b.tvVideoBookmarkCount.text = TweetAdapter.formatCount(tweet.bookmarkCount)
            .ifEmpty { if (tweet.bookmarked) "已藏" else "收藏" }
        b.tvVideoBookmarkCount.setTextColor(
            ContextCompat.getColor(this, if (tweet.bookmarked) R.color.x_blue else R.color.ink_pure)
        )
    }

    private fun toggleLikeCurrent() {
        val tweet = queue.getOrNull(currentIndex) ?: return
        val nextLiked = !tweet.liked
        val nextCount = (tweet.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        val updated = tweet.copy(liked = nextLiked, likeCount = nextCount)
        queue[currentIndex] = updated
        modified[updated.id] = updated
        refreshActionIcons(updated)

        lifecycleScope.launch {
            if (XLineApp.instance.api.setLiked(tweet.id, nextLiked).isFailure) {
                queue[currentIndex] = tweet
                modified[tweet.id] = tweet
                refreshActionIcons(tweet)
            }
        }
    }

    private fun toggleBookmarkCurrent() {
        val tweet = queue.getOrNull(currentIndex) ?: return
        val nextBookmarked = !tweet.bookmarked
        val updated = tweet.copy(bookmarked = nextBookmarked)
        queue[currentIndex] = updated
        modified[updated.id] = updated
        refreshActionIcons(updated)

        lifecycleScope.launch {
            if (XLineApp.instance.api.setBookmarked(tweet.id, nextBookmarked).isFailure) {
                queue[currentIndex] = tweet
                modified[tweet.id] = tweet
                refreshActionIcons(tweet)
            }
        }
    }

    private fun toggleCommentLike(tweet: TweetItem, pos: Int) {
        val nextLiked = !tweet.liked
        val nextCount = (tweet.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        commentsAdapter.updateItem(pos, tweet.copy(liked = nextLiked, likeCount = nextCount))
        lifecycleScope.launch {
            if (XLineApp.instance.api.setLiked(tweet.id, nextLiked).isFailure && !isFinishing) {
                commentsAdapter.updateItem(pos, tweet)
            }
        }
    }

    private fun toggleCommentBookmark(tweet: TweetItem, pos: Int) {
        val nextBookmarked = !tweet.bookmarked
        commentsAdapter.updateItem(pos, tweet.copy(bookmarked = nextBookmarked))
        lifecycleScope.launch {
            if (XLineApp.instance.api.setBookmarked(tweet.id, nextBookmarked).isFailure && !isFinishing) {
                commentsAdapter.updateItem(pos, tweet)
            }
        }
    }

    private fun startOrStepScrub(dir: Int) {
        val dur = player.duration
        if (dur <= 0L) return
        handler.removeCallbacks(commitScrubTask)
        handler.removeCallbacks(hideSeekTimeTask)
        wakeOverlay(autoHide = false)

        if (!isScrubbing) {
            isScrubbing = true
            scrubPosMs = player.currentPosition.coerceIn(0L, dur)
        }
        seekSessionActive = true
        // Single tap immediately steps by exact 1 second (1000ms)
        scrubPosMs = (scrubPosMs + dir * 1_000L).coerceIn(0L, dur)
        renderScrubUi(scrubPosMs, dur)

        scrubDir = dir
        scrubHoldSeconds = 0f
        if (!scrubLoopRunning) {
            scrubLoopRunning = true
            scrubLastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(scrubFrameCallback)
        }
    }

    private fun releaseScrubKey(dir: Int) {
        if (scrubDir == dir) {
            scrubDir = 0
            scrubHoldSeconds = 0f
            if (scrubLoopRunning) {
                scrubLoopRunning = false
                Choreographer.getInstance().removeFrameCallback(scrubFrameCallback)
            }
            scrubLastFrameNanos = 0L
            if (isScrubbing) {
                handler.removeCallbacks(commitScrubTask)
                // Short 130ms debounce lets rapid +1s/+1s/+1s taps coalesce into one crisp exact seek
                handler.postDelayed(commitScrubTask, 130L)
            }
        }
    }

    private fun commitScrubSeek() {
        if (!isScrubbing) return
        val dur = player.duration
        val target = if (dur > 0L) scrubPosMs.coerceIn(0L, dur) else scrubPosMs.coerceAtLeast(0L)
        isScrubbing = false
        player.seekTo(target)
        if (dur > 0L) {
            b.progressPlayback.progress = ((target * 10000L) / dur).toInt().coerceIn(0, 10000)
        }
        handler.removeCallbacks(hideSeekTimeTask)
        handler.postDelayed(hideSeekTimeTask, 900L)
        if (!userPaused && !commentsOpen && !isActionFocused()) {
            scheduleHideOverlay()
        }
    }

    private fun stopScrubbing(commit: Boolean) {
        scrubDir = 0
        scrubHoldSeconds = 0f
        if (scrubLoopRunning) {
            scrubLoopRunning = false
            Choreographer.getInstance().removeFrameCallback(scrubFrameCallback)
        }
        scrubLastFrameNanos = 0L
        handler.removeCallbacks(commitScrubTask)
        handler.removeCallbacks(hideSeekTimeTask)
        if (commit && isScrubbing) {
            commitScrubSeek()
            seekSessionActive = false
        } else {
            isScrubbing = false
            seekSessionActive = false
            b.tvSeekTime.visibility = View.GONE
        }
    }

    private fun renderScrubUi(posMs: Long, durMs: Long) {
        if (durMs > 0L) {
            b.progressPlayback.progress = ((posMs * 10000L) / durMs).toInt().coerceIn(0, 10000)
        }
        b.tvSeekTime.animate().cancel()
        b.tvSeekTime.alpha = 1f
        b.tvSeekTime.visibility = View.VISIBLE
        b.tvSeekTime.text = "${formatSeekClock(posMs)} / ${formatSeekClock(durMs)}"
    }

    private fun formatSeekClock(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format("%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format("%02d:%02d", mins, secs)
        }
    }

    private fun openRightActionRail() {
        stopScrubbing(commit = true)
        lockRightRail(false)
        wakeOverlay(autoHide = false)
        b.btnVideoThread.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (commentsOpen) {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
                closeCommentsSplit(immediate = false)
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        val onActions = isActionFocused()

        // Handle KEY_UP for smooth 60fps left/right scrubbing
        if (event.action == KeyEvent.ACTION_UP) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (!onActions || scrubDir == -1) { releaseScrubKey(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (scrubDir == 1 || (!onActions && isScrubbing)) { releaseScrubKey(1); return true }
            }
            return super.dispatchKeyEvent(event)
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            wakeOverlay()
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (!onActions) {
                        if (currentIndex > 0) playIndex(currentIndex - 1, slideDir = -1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!onActions) {
                        if (currentIndex < queue.lastIndex) {
                            playIndex(currentIndex + 1, slideDir = 1)
                        } else {
                            if (!pendingAdvanceDown) {
                                pendingAdvanceDown = true
                                Toast.makeText(this, "正在加载下一条视频...", Toast.LENGTH_SHORT).show()
                            }
                            if (!fetchingMore) {
                                prefetchMoreVideos(
                                    pinnedId = queue.getOrNull(currentIndex)?.id,
                                    quickFirstBatch = true
                                )
                            }
                        }
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    return if (onActions) {
                        // Stay focused on the right action rail while scrubbing forward!
                        if (event.repeatCount == 0) startOrStepScrub(1)
                        true
                    } else if (isScrubbing || seekSessionActive) {
                        // Mid-scrub fine-tuning: RIGHT keeps scrubbing forward without bouncing to rail
                        if (event.repeatCount == 0) startOrStepScrub(1)
                        true
                    } else {
                        // Normal playback: RIGHT enters right action rail
                        openRightActionRail()
                        true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    return if (onActions) {
                        lockRightRail(true)
                        b.videoRoot.requestFocus()
                        scheduleHideOverlay()
                        true
                    } else {
                        if (event.repeatCount == 0) startOrStepScrub(-1)
                        true
                    }
                }
                KeyEvent.KEYCODE_MENU -> {
                    if (onActions) {
                        lockRightRail(true)
                        b.videoRoot.requestFocus()
                        scheduleHideOverlay()
                    } else {
                        openRightActionRail()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (!onActions) {
                        userPaused = !userPaused
                        player.playWhenReady = !userPaused
                        b.ivPaused.visibility = if (userPaused) View.VISIBLE else View.GONE
                        if (userPaused) {
                            b.progressVideo.visibility = View.GONE
                            wakeOverlay(autoHide = false)
                        } else {
                            scheduleHideOverlay()
                        }
                        return true
                    }
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (onActions) {
                        lockRightRail(true)
                        b.videoRoot.requestFocus()
                        scheduleHideOverlay()
                        return true
                    }
                    finishWithResult()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isActionFocused(): Boolean {
        val focused = currentFocus ?: return false
        return focused.id == R.id.btnVideoAvatar ||
            focused.id == R.id.btnVideoLike ||
            focused.id == R.id.btnVideoBookmark ||
            focused.id == R.id.btnVideoThread ||
            focused.id == R.id.btnVideoMute
    }

    private fun wakeOverlay(autoHide: Boolean = true) {
        handler.removeCallbacks(hideOverlayTask)
        b.videoOverlay.animate().cancel()
        b.videoOverlay.alpha = 1f
        if (autoHide && !userPaused && !commentsOpen && player.isPlaying) scheduleHideOverlay()
    }

    private fun scheduleHideOverlay() {
        handler.removeCallbacks(hideOverlayTask)
        handler.postDelayed(hideOverlayTask, 1_000L)
    }

    override fun onStart() {
        super.onStart()
        handler.post(progressTicker)
    }

    override fun onStop() {
        super.onStop()
        stopScrubbing(commit = false)
        handler.removeCallbacks(progressTicker)
        handler.removeCallbacks(hideOverlayTask)
        player.playWhenReady = false
    }

    override fun onDestroy() {
        super.onDestroy()
        commentsJob?.cancel()
        player.removeListener(playerListener)
        b.playerView.player = null
        SharedPlayerHolder.stopAndDetach()
    }

    private fun finishWithResult() {
        if (modified.isNotEmpty()) {
            setResult(
                Activity.RESULT_OK,
                Intent().putExtra(FeedFragment.EXTRA_UPDATED_TWEETS, ArrayList(modified.values))
            )
        }
        finish()
    }

    companion object {
        const val EXTRA_VIDEOS = "videos"
        const val EXTRA_START_INDEX = "start_index"
        const val EXTRA_CURSOR = "cursor"
    }
}
