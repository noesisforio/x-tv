package com.xlinetv.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Outline
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.MediaType
import com.xlinetv.app.data.QuoteTweet
import com.xlinetv.app.data.TweetItem
import com.xlinetv.app.databinding.ActivityDetailBinding
import com.xlinetv.app.media.ProxyGlideRegistrar
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Full-width 50:50 Split-Screen TV Post Detail:
 * - Left Pane (50%): Focal Post + Independently Clickable & Auto-Translated Quote + Per-Photo Grid + Actions
 * - Right Pane (50%): Real Replies Only (with clean empty placeholder when 0 comments)
 * - Long-Press OK on text/quote/reply forces or toggles translation!
 */
class DetailActivity : AppCompatActivity() {

    private lateinit var b: ActivityDetailBinding
    private lateinit var repliesAdapter: TweetAdapter
    private lateinit var focalTweet: TweetItem
    private val modified = LinkedHashMap<String, TweetItem>()
    private var threadJob: Job? = null
    private var showFocalOriginal = false
    private var showQuoteOriginal = false
    private var requestedFocalTranslate = false
    private var requestedQuoteTranslate = false
    private var lastFocusedLeftView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityDetailBinding.inflate(layoutInflater)
        setContentView(b.root)

        @Suppress("DEPRECATION")
        val incoming = intent.getSerializableExtra(EXTRA_TWEET) as? TweetItem
        if (incoming == null) {
            finish()
            return
        }
        focalTweet = incoming

        setupRoundedMediaCorners()
        setupLeftPaneKeys()
        setupRepliesPane()
        bindFocalPost(focalTweet)

        b.btnBack.setOnClickListener { finishWithResult() }
        b.btnBack.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> { b.btnFocalAuthor.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { focusRightPane(); true }
                    else -> false
                }
            } else false
        }

        b.layoutFocalContent.requestFocus()
        loadThread(focalTweet)
    }

    private fun setupRoundedMediaCorners() {
        val radiusPx = resources.getDimension(R.dimen.card_radius)
        val roundOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
        b.layoutSingleMediaClip.outlineProvider = roundOutline
        b.layoutSingleMediaClip.clipToOutline = true
        listOf(b.ivGridPhoto1, b.ivGridPhoto2, b.ivGridPhoto3, b.ivGridPhoto4).forEach { iv ->
            iv.outlineProvider = roundOutline
            iv.clipToOutline = true
        }
        val quoteMediaRadiusPx = 10f * resources.displayMetrics.density
        b.ivFocalQuoteMedia.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, quoteMediaRadiusPx)
            }
        }
        b.ivFocalQuoteMedia.clipToOutline = true
    }

    private fun setupRepliesPane() {
        repliesAdapter = TweetAdapter(
            forceSpineForReplies = false,
            isDetailMode = true,
            isReplyPane = true,
            onOpenTweet = { tweet, _ ->
                when {
                    tweet.primaryVideo != null -> {
                        startActivity(
                            Intent(this, ShortVideoActivity::class.java).apply {
                                putExtra(ShortVideoActivity.EXTRA_VIDEOS, arrayListOf(tweet))
                                putExtra(ShortVideoActivity.EXTRA_START_INDEX, 0)
                            }
                        )
                    }
                    else -> {
                        startActivity(
                            Intent(this, DetailActivity::class.java).putExtra(EXTRA_TWEET, tweet)
                        )
                    }
                }
            },
            onOpenReplies = { tweet ->
                startActivity(
                    Intent(this, DetailActivity::class.java).putExtra(EXTRA_TWEET, tweet)
                )
            },
            onToggleLike = { tweet, pos -> toggleReplyLike(tweet, pos) },
            onToggleBookmark = { tweet, pos -> toggleReplyBookmark(tweet, pos) },
            onFocusRail = { focusLeftPane() },
            onRequestTranslate = { tweet ->
                val app = XLineApp.instance
                if (app.prefs.autoTranslate && tweet.translatedText.isNullOrBlank()) {
                    lifecycleScope.launch {
                        val zh = app.translator.translateToZh(tweet.id, tweet.text)
                        if (!isFinishing && !zh.isNullOrBlank()) {
                            repliesAdapter.updateTranslationById(tweet.id, zh)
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
                            repliesAdapter.updateQuoteTranslationById(tweet.id, zh)
                        }
                    }
                }
            },
            onLongPressTranslate = { tweet -> handleReplyLongPressTranslate(tweet) }
        )

        b.rvDetail.layoutManager = TvLinearLayoutManager(this)
        b.rvDetail.adapter = repliesAdapter
        b.rvDetail.itemAnimator = null
    }

    private fun handleReplyLongPressTranslate(tweet: TweetItem) {
        val app = XLineApp.instance
        val cached = tweet.translatedText ?: app.translator.cached(tweet.id)
        if (!cached.isNullOrBlank()) {
            val nowOriginal = repliesAdapter.toggleOriginalById(tweet.id)
            Toast.makeText(this, if (nowOriginal) "已显示原文" else "已显示译文", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在翻译...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val zh = app.translator.translateToZh(tweet.id, tweet.text, force = true)
            if (isFinishing) return@launch
            if (!zh.isNullOrBlank()) {
                repliesAdapter.updateTranslationById(tweet.id, zh, forceShowTranslated = true)
            } else {
                Toast.makeText(this@DetailActivity, "无需翻译或翻译失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun handleFocalLongPressTranslate() {
        val app = XLineApp.instance
        val cached = focalTweet.translatedText ?: app.translator.cached(focalTweet.id)
        if (!cached.isNullOrBlank()) {
            showFocalOriginal = !showFocalOriginal
            bindFocalTextAndTranslate(focalTweet)
            Toast.makeText(this, if (showFocalOriginal) "已显示原文" else "已显示译文", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在翻译...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val zh = app.translator.translateToZh(focalTweet.id, focalTweet.text, force = true)
            if (isFinishing) return@launch
            if (!zh.isNullOrBlank()) {
                focalTweet = focalTweet.copy(translatedText = zh)
                showFocalOriginal = false
                bindFocalTextAndTranslate(focalTweet)
            } else {
                Toast.makeText(this@DetailActivity, "无需翻译或翻译失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun handleQuoteLongPressTranslate() {
        val quote = focalTweet.quoted ?: return
        val app = XLineApp.instance
        val cached = quote.translatedText ?: app.translator.cached("q_${quote.id}")
        if (!cached.isNullOrBlank()) {
            showQuoteOriginal = !showQuoteOriginal
            bindFocalQuote(focalTweet)
            Toast.makeText(this, if (showQuoteOriginal) "引用已显示原文" else "引用已显示译文", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在翻译引用...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val zh = app.translator.translateToZh("q_${quote.id}", quote.text, force = true)
            if (isFinishing) return@launch
            if (!zh.isNullOrBlank()) {
                focalTweet = focalTweet.copy(quoted = quote.copy(translatedText = zh))
                showQuoteOriginal = false
                bindFocalQuote(focalTweet)
            } else {
                Toast.makeText(this@DetailActivity, "无需翻译或翻译失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openQuotedTweet(quote: QuoteTweet) {
        val stub = TweetItem(
            id = quote.id,
            authorName = quote.authorName,
            authorHandle = quote.authorHandle,
            authorAvatarUrl = quote.authorAvatarUrl,
            isVerified = quote.isVerified,
            createdAtRelative = "",
            text = quote.text,
            translatedText = quote.translatedText,
            media = quote.media
        )
        startActivity(Intent(this, DetailActivity::class.java).putExtra(EXTRA_TWEET, stub))
    }

    private fun setupLeftPaneKeys() {
        val trackFocus = View.OnFocusChangeListener { v, hasFocus ->
            if (hasFocus) lastFocusedLeftView = v
        }
        listOf(
            b.btnFocalAuthor, b.layoutFocalContent, b.cardFocalQuote, b.cardSingleMedia,
            b.cardGridPhoto1, b.cardGridPhoto2, b.cardGridPhoto3, b.cardGridPhoto4,
            b.btnFocalLike, b.btnFocalBookmark, b.btnFocalMedia, b.btnFocalOriginal
        ).forEach { it.onFocusChangeListener = trackFocus }

        b.btnFocalAuthor.setOnClickListener {
            if (focalTweet.authorHandle.isNotBlank()) {
                ProfileActivity.start(
                    this,
                    handle = focalTweet.authorHandle,
                    name = focalTweet.authorName,
                    avatarUrl = focalTweet.authorAvatarUrl,
                    isVerified = focalTweet.isVerified
                )
            }
        }
        b.layoutFocalContent.setOnClickListener { openFocalMedia(0) }
        b.layoutFocalContent.setOnLongClickListener { handleFocalLongPressTranslate(); true }

        b.cardFocalQuote.setOnClickListener { focalTweet.quoted?.let { openQuotedTweet(it) } }
        b.cardFocalQuote.setOnLongClickListener { handleQuoteLongPressTranslate(); true }

        b.cardSingleMedia.setOnClickListener { openFocalMedia(0) }
        b.cardGridPhoto1.setOnClickListener { openFocalMedia(0) }
        b.cardGridPhoto2.setOnClickListener { openFocalMedia(1) }
        b.cardGridPhoto3.setOnClickListener { openFocalMedia(2) }
        b.cardGridPhoto4.setOnClickListener { openFocalMedia(3) }
        b.btnFocalMedia.setOnClickListener { openFocalMedia(0) }
        b.btnFocalLike.setOnClickListener { toggleFocalLike() }
        b.btnFocalBookmark.setOnClickListener { toggleFocalBookmark() }
        b.btnFocalOriginal.setOnClickListener {
            showFocalOriginal = !showFocalOriginal
            bindFocalTextAndTranslate(focalTweet)
        }

        fun focusFirstMediaOrActions() {
            when {
                b.layoutFocalMediaContainer.visibility == View.VISIBLE && b.layoutPhotoGrid.visibility == View.VISIBLE ->
                    b.cardGridPhoto1.requestFocus()
                b.layoutFocalMediaContainer.visibility == View.VISIBLE && b.cardSingleMedia.visibility == View.VISIBLE ->
                    b.cardSingleMedia.requestFocus()
                else -> b.btnFocalLike.requestFocus()
            }
        }

        fun focusAboveMedia() {
            if (b.cardFocalQuote.visibility == View.VISIBLE) b.cardFocalQuote.requestFocus()
            else b.layoutFocalContent.requestFocus()
        }

        fun focusLastMediaOrAbove() {
            when {
                b.layoutFocalMediaContainer.visibility == View.VISIBLE && b.layoutPhotoGrid.visibility == View.VISIBLE -> {
                    if (b.rowGridPhotosBottom.visibility == View.VISIBLE) b.cardGridPhoto3.requestFocus()
                    else b.cardGridPhoto1.requestFocus()
                }
                b.layoutFocalMediaContainer.visibility == View.VISIBLE && b.cardSingleMedia.visibility == View.VISIBLE ->
                    b.cardSingleMedia.requestFocus()
                b.cardFocalQuote.visibility == View.VISIBLE -> b.cardFocalQuote.requestFocus()
                else -> b.layoutFocalContent.requestFocus()
            }
        }

        // Stop 0: Focusable Author Avatar/Header -> OK opens Author Profile
        b.btnFocalAuthor.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { focusRightPane(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { b.btnBack.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { b.layoutFocalContent.requestFocus(); true }
                else -> false
            }
        }

        // Stop 1: Focal Post Text (smooth long-article stepping before leaving)
        b.layoutFocalContent.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { focusRightPane(); true }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (b.svFocalPost.scrollY > 12) {
                        b.svFocalPost.animateScrollBy(-(b.svFocalPost.height * 0.45f).toInt())
                        true
                    } else {
                        b.btnFocalAuthor.requestFocus()
                        true
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val contentBottom = b.layoutFocalContent.bottom
                    val visibleBottom = b.svFocalPost.scrollY + b.svFocalPost.height
                    if (contentBottom > visibleBottom - 24) {
                        b.svFocalPost.animateScrollBy((b.svFocalPost.height * 0.45f).toInt())
                        true
                    } else if (b.cardFocalQuote.visibility == View.VISIBLE) {
                        b.cardFocalQuote.requestFocus()
                        true
                    } else {
                        focusFirstMediaOrActions()
                        true
                    }
                }
                else -> false
            }
        }

        // Stop 1.5: Independently Focusable Quoted Tweet Card
        b.cardFocalQuote.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { focusRightPane(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { b.layoutFocalContent.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { focusFirstMediaOrActions(); true }
                else -> false
            }
        }

        // Stop 2a: Single Media
        b.cardSingleMedia.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { focusRightPane(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { focusAboveMedia(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { b.btnFocalLike.requestFocus(); true }
                else -> false
            }
        }

        // Stop 2b: Multi-Photo Grid
        b.cardGridPhoto1.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { b.cardGridPhoto2.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { focusAboveMedia(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (b.rowGridPhotosBottom.visibility == View.VISIBLE) b.cardGridPhoto3.requestFocus()
                    else b.btnFocalLike.requestFocus()
                    true
                }
                else -> false
            }
        }
        b.cardGridPhoto2.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { b.cardGridPhoto1.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { focusRightPane(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { focusAboveMedia(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    when {
                        b.cardGridPhoto4.visibility == View.VISIBLE -> b.cardGridPhoto4.requestFocus()
                        b.rowGridPhotosBottom.visibility == View.VISIBLE -> b.cardGridPhoto3.requestFocus()
                        else -> b.btnFocalLike.requestFocus()
                    }
                    true
                }
                else -> false
            }
        }
        b.cardGridPhoto3.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (b.cardGridPhoto4.visibility == View.VISIBLE) b.cardGridPhoto4.requestFocus()
                    else focusRightPane()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> { b.cardGridPhoto1.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { b.btnFocalLike.requestFocus(); true }
                else -> false
            }
        }
        b.cardGridPhoto4.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { b.cardGridPhoto3.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { focusRightPane(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { b.cardGridPhoto2.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { b.btnFocalLike.requestFocus(); true }
                else -> false
            }
        }

        // Stop 3: Action Bar
        val actionKey = View.OnKeyListener { view, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { focusLastMediaOrAbove(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val visibleButtons = listOf(
                        b.btnFocalLike, b.btnFocalBookmark, b.btnFocalMedia, b.btnFocalOriginal
                    ).filter { it.visibility == View.VISIBLE }
                    val idx = visibleButtons.indexOf(view)
                    if (idx >= 0 && idx < visibleButtons.lastIndex) {
                        visibleButtons[idx + 1].requestFocus()
                    } else {
                        focusRightPane()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    val visibleButtons = listOf(
                        b.btnFocalLike, b.btnFocalBookmark, b.btnFocalMedia, b.btnFocalOriginal
                    ).filter { it.visibility == View.VISIBLE }
                    val idx = visibleButtons.indexOf(view)
                    if (idx > 0) visibleButtons[idx - 1].requestFocus()
                    true
                }
                else -> false
            }
        }
        b.btnFocalLike.setOnKeyListener(actionKey)
        b.btnFocalBookmark.setOnKeyListener(actionKey)
        b.btnFocalMedia.setOnKeyListener(actionKey)
        b.btnFocalOriginal.setOnKeyListener(actionKey)
    }

    private fun focusRightPane() {
        if (repliesAdapter.currentItems().isEmpty()) return
        val first = b.rvDetail.findViewHolderForAdapterPosition(0)?.itemView
            ?.findViewById<View>(R.id.layoutTweetRoot)
        if (first != null) {
            first.requestFocus()
        } else {
            b.rvDetail.scrollToPosition(0)
            b.rvDetail.post {
                b.rvDetail.findViewHolderForAdapterPosition(0)?.itemView
                    ?.findViewById<View>(R.id.layoutTweetRoot)?.requestFocus()
            }
        }
    }

    private fun focusLeftPane() {
        val target = lastFocusedLeftView?.takeIf { it.visibility == View.VISIBLE } ?: b.layoutFocalContent
        target.requestFocus()
    }

    private fun openFocalMedia(photoIndex: Int) {
        when {
            focalTweet.primaryVideo != null -> {
                startActivity(
                    Intent(this, ShortVideoActivity::class.java).apply {
                        putExtra(ShortVideoActivity.EXTRA_VIDEOS, arrayListOf(focalTweet))
                        putExtra(ShortVideoActivity.EXTRA_START_INDEX, 0)
                    }
                )
            }
            focalTweet.photos.isNotEmpty() -> {
                startActivity(
                    Intent(this, ImageViewerActivity::class.java).apply {
                        putStringArrayListExtra(
                            ImageViewerActivity.EXTRA_URLS,
                            ArrayList(focalTweet.photos.map { it.mediaUrl })
                        )
                        putExtra(ImageViewerActivity.EXTRA_START_INDEX, photoIndex)
                    }
                )
            }
        }
    }

    private fun bindFocalPost(item: TweetItem) {
        if (!item.retweetedBy.isNullOrBlank()) {
            b.tvFocalRetweeted.visibility = View.VISIBLE
            b.tvFocalRetweeted.text = "${item.retweetedBy} 转发"
        } else {
            b.tvFocalRetweeted.visibility = View.GONE
        }

        if (item.authorAvatarUrl.isNotBlank() && b.ivFocalAvatar.tag != item.authorAvatarUrl) {
            b.ivFocalAvatar.tag = item.authorAvatarUrl
            Glide.with(this)
                .load(item.authorAvatarUrl)
                .apply(ProxyGlideRegistrar.lowMemOptions)
                .transform(CircleCrop())
                .override(96, 96)
                .placeholder(R.drawable.bg_avatar_placeholder)
                .into(b.ivFocalAvatar)
        } else if (item.authorAvatarUrl.isBlank()) {
            b.ivFocalAvatar.setImageResource(R.drawable.bg_avatar_placeholder)
        }

        b.tvFocalAuthor.text = item.authorName
        b.ivFocalVerified.visibility = if (item.isVerified) View.VISIBLE else View.GONE
        b.tvFocalHandle.text = if (item.authorHandle.isNotBlank()) "@${item.authorHandle}" else ""

        bindFocalTextAndTranslate(item)
        bindFocalQuote(item)

        // Media
        val photos = item.photos
        val video = item.primaryVideo
        val hasMedia = video != null || photos.isNotEmpty()
        if (hasMedia) {
            b.layoutFocalMediaContainer.visibility = View.VISIBLE
            if (video == null && photos.size >= 2) {
                b.cardSingleMedia.visibility = View.GONE
                b.layoutPhotoGrid.visibility = View.VISIBLE
                loadGridImage(b.ivGridPhoto1, photos[0].thumbnailUrl)
                loadGridImage(b.ivGridPhoto2, photos[1].thumbnailUrl)
                if (photos.size >= 3) {
                    b.rowGridPhotosBottom.visibility = View.VISIBLE
                    loadGridImage(b.ivGridPhoto3, photos[2].thumbnailUrl)
                    if (photos.size >= 4) {
                        b.cardGridPhoto4.visibility = View.VISIBLE
                        loadGridImage(b.ivGridPhoto4, photos[3].thumbnailUrl)
                        if (photos.size > 4) {
                            b.tvMorePhotosOverlay.visibility = View.VISIBLE
                            b.tvMorePhotosOverlay.text = "+${photos.size - 4}"
                        } else {
                            b.tvMorePhotosOverlay.visibility = View.GONE
                        }
                    } else {
                        b.cardGridPhoto4.visibility = View.GONE
                        b.tvMorePhotosOverlay.visibility = View.GONE
                    }
                } else {
                    b.rowGridPhotosBottom.visibility = View.GONE
                }
            } else {
                b.layoutPhotoGrid.visibility = View.GONE
                b.cardSingleMedia.visibility = View.VISIBLE
                val thumb = video?.thumbnailUrl ?: photos.firstOrNull()?.mediaUrl.orEmpty()
                if (b.ivFocalSingleMedia.tag != thumb) {
                    b.ivFocalSingleMedia.tag = thumb
                    Glide.with(this)
                        .load(thumb)
                        .apply(ProxyGlideRegistrar.lowMemOptions)
                        .override(1080, 720)
                        .fitCenter()
                        .into(b.ivFocalSingleMedia)
                }
                b.ivFocalPlayBadge.visibility = if (video != null) View.VISIBLE else View.GONE
                when {
                    video?.type == MediaType.GIF -> {
                        b.tvFocalMediaBadge.visibility = View.VISIBLE
                        b.tvFocalMediaBadge.text = "GIF"
                    }
                    video != null && video.durationMs > 0 -> {
                        b.tvFocalMediaBadge.visibility = View.VISIBLE
                        b.tvFocalMediaBadge.text = TweetAdapter.formatDuration(video.durationMs)
                    }
                    else -> b.tvFocalMediaBadge.visibility = View.GONE
                }
            }
        } else {
            b.layoutFocalMediaContainer.visibility = View.GONE
        }

        // Exact timestamp + view count
        val meta = SpannableStringBuilder()
        val timeStr = if (item.createdAtMs > 0L) TweetAdapter.formatExactTimestamp(item.createdAtMs) else item.createdAtRelative
        if (timeStr.isNotBlank()) meta.append(timeStr)
        if (item.viewCount > 0L) {
            if (meta.isNotEmpty()) meta.append("  ·  ")
            val s = meta.length
            meta.append(TweetAdapter.formatCountLong(item.viewCount))
            meta.setSpan(ForegroundColorSpan(ContextCompat.getColor(this, R.color.ink_pure)), s, meta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            meta.setSpan(StyleSpan(Typeface.BOLD), s, meta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            meta.append(" 查看")
        }
        b.tvFocalTimestamp.text = meta
        b.tvFocalTimestamp.visibility = if (meta.isNotEmpty()) View.VISIBLE else View.GONE

        bindFocalActionsAndMetrics(item)
    }

    private fun bindFocalQuote(item: TweetItem) {
        val quote = item.quoted
        if (quote == null) {
            b.cardFocalQuote.visibility = View.GONE
            return
        }
        b.cardFocalQuote.visibility = View.VISIBLE
        b.tvFocalQuoteAuthor.text = quote.authorName
        b.tvFocalQuoteHandle.text = if (quote.authorHandle.isNotBlank()) "@${quote.authorHandle}" else ""

        val app = XLineApp.instance
        val autoTrans = app.prefs.autoTranslate
        val cachedTrans = quote.translatedText ?: app.translator.cached("q_${quote.id}")
        val hasTrans = !cachedTrans.isNullOrBlank() && (autoTrans || !showQuoteOriginal)
        val displayQuoteText = if (hasTrans && !showQuoteOriginal) cachedTrans!! else quote.text
        b.tvFocalQuoteBody.text = displayQuoteText
        b.tvFocalQuoteBody.visibility = if (displayQuoteText.isNotBlank()) View.VISIBLE else View.GONE

        if (autoTrans && cachedTrans.isNullOrBlank() && !requestedQuoteTranslate &&
            quote.text.isNotBlank() && app.translator.needsTranslation(quote.text)
        ) {
            requestedQuoteTranslate = true
            lifecycleScope.launch {
                val zh = app.translator.translateToZh("q_${quote.id}", quote.text)
                if (!isFinishing && !zh.isNullOrBlank()) {
                    val q = focalTweet.quoted ?: return@launch
                    focalTweet = focalTweet.copy(quoted = q.copy(translatedText = zh))
                    bindFocalQuote(focalTweet)
                }
            }
        }

        if (quote.authorAvatarUrl.isNotBlank() && b.ivFocalQuoteAvatar.tag != quote.authorAvatarUrl) {
            b.ivFocalQuoteAvatar.tag = quote.authorAvatarUrl
            Glide.with(this)
                .load(quote.authorAvatarUrl)
                .apply(ProxyGlideRegistrar.lowMemOptions)
                .transform(CircleCrop())
                .override(44, 44)
                .into(b.ivFocalQuoteAvatar)
        }

        val qMedia = quote.media.firstOrNull()
        val qThumb = qMedia?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: quote.thumbnailUrl.orEmpty()
        if (qThumb.isNotBlank()) {
            b.cardFocalQuoteMedia.visibility = View.VISIBLE
            if (b.ivFocalQuoteMedia.tag != qThumb) {
                b.ivFocalQuoteMedia.tag = qThumb
                Glide.with(this)
                    .load(qThumb)
                    .apply(ProxyGlideRegistrar.lowMemOptions)
                    .override(640, 360)
                    .centerCrop()
                    .dontAnimate()
                    .into(b.ivFocalQuoteMedia)
            }
            val qIsVideo = qMedia != null && (qMedia.type == MediaType.VIDEO || qMedia.type == MediaType.GIF)
            b.ivFocalQuotePlayBadge.visibility = if (qIsVideo) View.VISIBLE else View.GONE
            val qPhotosCount = quote.media.count { it.type == MediaType.PHOTO }
            when {
                qMedia?.type == MediaType.GIF -> {
                    b.tvFocalQuoteMediaBadge.visibility = View.VISIBLE
                    b.tvFocalQuoteMediaBadge.text = "GIF"
                }
                qMedia?.type == MediaType.VIDEO && qMedia.durationMs > 0 -> {
                    b.tvFocalQuoteMediaBadge.visibility = View.VISIBLE
                    b.tvFocalQuoteMediaBadge.text = TweetAdapter.formatDuration(qMedia.durationMs)
                }
                qPhotosCount > 1 -> {
                    b.tvFocalQuoteMediaBadge.visibility = View.VISIBLE
                    b.tvFocalQuoteMediaBadge.text = "1/$qPhotosCount"
                }
                else -> b.tvFocalQuoteMediaBadge.visibility = View.GONE
            }
        } else {
            b.cardFocalQuoteMedia.visibility = View.GONE
        }
    }

    private fun loadGridImage(iv: ImageView, url: String) {
        if (iv.tag == url) return
        iv.tag = url
        Glide.with(this)
            .load(url)
            .apply(ProxyGlideRegistrar.lowMemOptions)
            .override(540, 380)
            .centerCrop()
            .into(iv)
    }

    private fun bindFocalTextAndTranslate(item: TweetItem) {
        val app = XLineApp.instance
        val autoTrans = app.prefs.autoTranslate
        val cachedTrans = item.translatedText ?: app.translator.cached(item.id)
        val hasTrans = !cachedTrans.isNullOrBlank() && (autoTrans || !showFocalOriginal)
        val displayText = if (hasTrans && !showFocalOriginal) cachedTrans!! else item.text

        if (displayText.isNotBlank()) {
            b.tvFocalBody.visibility = View.VISIBLE
            b.tvFocalBody.text = displayText
        } else {
            b.tvFocalBody.visibility = View.GONE
        }

        if (!cachedTrans.isNullOrBlank()) {
            b.btnFocalOriginal.visibility = View.VISIBLE
            b.tvFocalOriginalLabel.text = if (showFocalOriginal) "译文" else "原文"
        } else {
            b.btnFocalOriginal.visibility = View.GONE
            if (autoTrans && !requestedFocalTranslate && item.text.isNotBlank() && app.translator.needsTranslation(item.text)) {
                requestedFocalTranslate = true
                lifecycleScope.launch {
                    val zh = app.translator.translateToZh(item.id, item.text)
                    if (!isFinishing && !zh.isNullOrBlank()) {
                        focalTweet = focalTweet.copy(translatedText = zh)
                        bindFocalTextAndTranslate(focalTweet)
                    }
                }
            }
        }
    }

    private fun bindFocalActionsAndMetrics(item: TweetItem) {
        val pureWhite = ContextCompat.getColor(this, R.color.ink_pure)
        val metrics = SpannableStringBuilder()
        fun addMetric(count: Int, label: String) {
            if (count <= 0) return
            if (metrics.isNotEmpty()) metrics.append("    ")
            val s = metrics.length
            metrics.append(TweetAdapter.formatCount(count))
            metrics.setSpan(ForegroundColorSpan(pureWhite), s, metrics.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            metrics.setSpan(StyleSpan(Typeface.BOLD), s, metrics.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            metrics.append(" $label")
        }
        addMetric(item.retweetCount, "转发")
        addMetric(item.quoteCount, "引用")
        addMetric(item.likeCount, "喜欢")
        addMetric(item.bookmarkCount, "书签")

        if (metrics.isNotEmpty()) {
            b.layoutFocalMetrics.visibility = View.VISIBLE
            b.tvFocalMetrics.text = metrics
        } else {
            b.layoutFocalMetrics.visibility = View.GONE
        }

        b.ivFocalLike.setImageResource(if (item.liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        b.tvFocalLikeLabel.text = if (item.liked) "已喜欢" else "喜欢"
        b.tvFocalLikeLabel.setTextColor(
            ContextCompat.getColor(this, if (item.liked) R.color.heart else R.color.ink)
        )

        b.ivFocalBookmark.setImageResource(
            if (item.bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline
        )
        b.tvFocalBookmarkLabel.text = if (item.bookmarked) "已收藏" else "书签"
        b.tvFocalBookmarkLabel.setTextColor(
            ContextCompat.getColor(this, if (item.bookmarked) R.color.x_blue else R.color.ink)
        )

        when {
            item.primaryVideo != null -> {
                b.btnFocalMedia.visibility = View.VISIBLE
                b.btnFocalMedia.text = "播放视频"
            }
            item.photos.isNotEmpty() -> {
                b.btnFocalMedia.visibility = View.VISIBLE
                b.btnFocalMedia.text = "查看原图"
            }
            else -> b.btnFocalMedia.visibility = View.GONE
        }
    }

    private fun loadThread(initial: TweetItem) {
        threadJob?.cancel()
        b.progressDetail.visibility = View.VISIBLE
        b.layoutRepliesEmpty.visibility = View.GONE
        b.tvRepliesHeader.text = if (initial.replyCount > 0) "评论 · ${TweetAdapter.formatCount(initial.replyCount)}" else "评论"

        threadJob = lifecycleScope.launch {
            val res = XLineApp.instance.api.fetchTweetDetail(initial.id)
            b.progressDetail.visibility = View.GONE
            res.onSuccess { page ->
                val fetchedFocal = page.focalTweet ?: initial
                focalTweet = if (fetchedFocal.translatedText.isNullOrBlank() && !focalTweet.translatedText.isNullOrBlank()) {
                    fetchedFocal.copy(translatedText = focalTweet.translatedText)
                } else {
                    fetchedFocal
                }
                bindFocalPost(focalTweet)
                repliesAdapter.submitList(page.replies)
                b.tvRepliesHeader.text = when {
                    page.replies.isNotEmpty() -> "评论 · ${page.replies.size}"
                    else -> "评论"
                }
                b.layoutRepliesEmpty.visibility = if (page.replies.isEmpty()) View.VISIBLE else View.GONE
            }.onFailure {
                b.layoutRepliesEmpty.visibility = View.VISIBLE
                b.tvRepliesEmpty.text = it.message ?: "加载评论失败"
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            b.svFocalPost.animateScrollTo(0)
            b.rvDetail.scrollToPosition(0)
            Toast.makeText(this, "正在刷新...", Toast.LENGTH_SHORT).show()
            b.layoutFocalContent.requestFocus()
            loadThread(focalTweet)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun toggleFocalLike() {
        val old = focalTweet
        val nextLiked = !old.liked
        val nextCount = (old.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        focalTweet = old.copy(liked = nextLiked, likeCount = nextCount)
        bindFocalActionsAndMetrics(focalTweet)
        modified[focalTweet.id] = focalTweet

        lifecycleScope.launch {
            if (XLineApp.instance.api.setLiked(old.id, nextLiked).isFailure) {
                focalTweet = old
                bindFocalActionsAndMetrics(old)
                modified[old.id] = old
            }
        }
    }

    private fun toggleFocalBookmark() {
        val old = focalTweet
        val nextBookmarked = !old.bookmarked
        focalTweet = old.copy(bookmarked = nextBookmarked)
        bindFocalActionsAndMetrics(focalTweet)
        modified[focalTweet.id] = focalTweet

        lifecycleScope.launch {
            if (XLineApp.instance.api.setBookmarked(old.id, nextBookmarked).isFailure) {
                focalTweet = old
                bindFocalActionsAndMetrics(old)
                modified[old.id] = old
            }
        }
    }

    private fun toggleReplyLike(tweet: TweetItem, pos: Int) {
        val nextLiked = !tweet.liked
        val nextCount = (tweet.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        val updated = tweet.copy(liked = nextLiked, likeCount = nextCount)
        repliesAdapter.updateItem(pos, updated)
        modified[updated.id] = updated

        lifecycleScope.launch {
            if (XLineApp.instance.api.setLiked(tweet.id, nextLiked).isFailure) {
                repliesAdapter.updateItem(pos, tweet)
                modified[tweet.id] = tweet
            }
        }
    }

    private fun toggleReplyBookmark(tweet: TweetItem, pos: Int) {
        val nextBookmarked = !tweet.bookmarked
        val updated = tweet.copy(bookmarked = nextBookmarked)
        repliesAdapter.updateItem(pos, updated)
        modified[updated.id] = updated

        lifecycleScope.launch {
            if (XLineApp.instance.api.setBookmarked(tweet.id, nextBookmarked).isFailure) {
                repliesAdapter.updateItem(pos, tweet)
                modified[tweet.id] = tweet
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finishWithResult()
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
        const val EXTRA_TWEET = "tweet"
    }
}
