package com.xlinetv.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private var isMuted = false
    private var userPaused = false
    private var commentsOpen = false
    private var lastThumbUrl: String = ""
    private var commentsJob: Job? = null

    private val slideInterpolator = DecelerateInterpolator(1.6f)
    private val splitInterpolator = DecelerateInterpolator(1.6f)
    private val handler = Handler(Looper.getMainLooper())
    private val hideOverlayTask = Runnable {
        if (!isActionFocused() && !commentsOpen && !userPaused && player.isPlaying) {
            b.videoOverlay.animate().alpha(0f).setDuration(220).start()
        }
    }
    private val progressTicker = object : Runnable {
        override fun run() {
            val dur = player.duration
            if (dur > 0) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                b.progressPlayback.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
            }
            handler.postDelayed(this, 350L)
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
        if (commentsOpen) closeCommentsSplit(immediate = true)
        val prevThumb = lastThumbUrl
        currentIndex = index
        userPaused = false
        lockRightRail(true)
        b.videoRoot.requestFocus()
        val tweet = queue[index]
        val video = tweet.primaryVideo ?: return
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

        b.progressPlayback.progress = 0
        b.progressVideo.visibility = View.VISIBLE
        b.ivPaused.visibility = View.GONE

        player.stop()
        player.setMediaItem(ExoMediaItem.fromUri(video.mediaUrl))
        player.volume = if (isMuted) 0f else 1f
        player.prepare()
        player.playWhenReady = true

        if (!fetchingMore && currentIndex >= queue.lastIndex - 2) {
            prefetchMoreVideos(pinnedId = tweet.id)
        }
    }

    private fun prefetchMoreVideos(pinnedId: String?) {
        fetchingMore = true
        val seenIds = queue.map { it.id }
        lifecycleScope.launch {
            val res = XLineApp.instance.api.fetchVideoTimeline(
                startCursor = nextCursor,
                pinnedTweetId = pinnedId,
                seenTweetIds = seenIds
            )
            fetchingMore = false
            res.onSuccess { page ->
                if (!page.bottomCursor.isNullOrBlank()) {
                    nextCursor = page.bottomCursor
                }
                val existing = queue.mapTo(HashSet()) { it.id }
                val fresh = page.items.filter { it.primaryVideo != null && existing.add(it.id) }
                if (fresh.isNotEmpty()) {
                    queue.addAll(fresh)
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (commentsOpen) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    closeCommentsSplit(immediate = false)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            wakeOverlay()
            val onActions = isActionFocused()
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (!onActions) {
                        if (currentIndex > 0) playIndex(currentIndex - 1, slideDir = -1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!onActions) {
                        if (currentIndex < queue.lastIndex) playIndex(currentIndex + 1, slideDir = 1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!onActions) {
                        lockRightRail(false)
                        wakeOverlay(autoHide = false)
                        b.btnVideoThread.requestFocus()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    return if (onActions) {
                        lockRightRail(true)
                        b.videoRoot.requestFocus()
                        scheduleHideOverlay()
                        true
                    } else {
                        player.seekTo((player.currentPosition - 5_000L).coerceAtLeast(0L))
                        true
                    }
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
