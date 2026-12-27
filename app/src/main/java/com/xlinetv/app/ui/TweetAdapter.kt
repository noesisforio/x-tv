package com.xlinetv.app.ui

import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bumptech.glide.request.RequestOptions
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.MediaType
import com.xlinetv.app.data.ProfileTab
import com.xlinetv.app.data.TweetItem
import com.xlinetv.app.data.UserProfile
import com.xlinetv.app.databinding.ItemLoadMoreBinding
import com.xlinetv.app.databinding.ItemProfileHeaderBinding
import com.xlinetv.app.databinding.ItemTweetBinding
import com.xlinetv.app.databinding.ItemTweetWaterfallBinding
import com.xlinetv.app.databinding.ItemVideoCommentHeaderBinding
import com.xlinetv.app.media.ProxyGlideRegistrar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TweetAdapter(
    private val forceSpineForReplies: Boolean = false,
    private val isDetailMode: Boolean = false,
    private val hasProfileHeader: Boolean = false,
    private val isOwnProfile: Boolean = true,
    private val hasVideoPostHeader: Boolean = false,
    private val isWaterfallMode: Boolean = false,
    private val isReplyPane: Boolean = false,
    private val onOpenTweet: (TweetItem, Int) -> Unit,
    private val onOpenReplies: (TweetItem) -> Unit,
    private val onToggleLike: (TweetItem, Int) -> Unit,
    private val onToggleBookmark: (TweetItem, Int) -> Unit,
    private val onFocusRail: () -> Unit,
    private val onFocusHeaderRefresh: (() -> Unit)? = null,
    private val onRequestTranslate: (TweetItem) -> Unit = {},
    private val onRequestTranslateQuote: (TweetItem) -> Unit = {},
    private val onLongPressTranslate: (TweetItem) -> Unit = {},
    private val onLoadMore: () -> Unit = {},
    private val onProfileOpenSettings: () -> Unit = {},
    private val onProfileToggleFollow: () -> Unit = {},
    private val onProfileFocusBack: () -> Unit = {},
    private val onProfileSelectTab: (ProfileTab) -> Unit = {},
    private val onItemFocused: (Int) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = ArrayList<TweetItem>()
    private val requestedTranslations = HashSet<String>()
    private val requestedQuoteTranslations = HashSet<String>()
    private val showingOriginalIds = HashSet<String>()
    private val forceTranslatedIds = HashSet<String>()
    private var recyclerView: RecyclerView? = null

    private var headerProfile: UserProfile? = null
    private var headerTab: ProfileTab = ProfileTab.POSTS
    private var headerMediaTab: ProfileTab = ProfileTab.MEDIA_VIDEOS

    private var videoHeaderTweet: TweetItem? = null
    private var videoHeaderRepliesCount: Int = 0
    private var videoHeaderRepliesLoaded: Boolean = false
    private var videoHeaderShowOriginal: Boolean = false

    private var showLoadMoreFooter: Boolean = false
    private var hasMoreItems: Boolean = true
    private var isLoadingMore: Boolean = false
    private var isRecyclerScrolling: Boolean = false
    private var isFastScrolling: Boolean = false
    private val pendingTextPositions = LinkedHashSet<Int>()

    private val scrollStateListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
            isRecyclerScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
            if (!isRecyclerScrolling && !isFastScrolling) {
                flushPendingAfterScroll(rv)
            }
        }
    }

    private fun flushPendingAfterScroll(rv: RecyclerView) {
        if (pendingTextPositions.isNotEmpty()) {
            val toFlush = pendingTextPositions.toList()
            pendingTextPositions.clear()
            rv.post {
                toFlush.forEach { pos ->
                    if (pos in 0 until itemCount) {
                        notifyItemChanged(pos, PAYLOAD_TEXT)
                    }
                }
            }
        }
        // Kick off deferred auto-translations for currently visible cards once scrolling stops
        val app = XLineApp.instance
        if (app.prefs.autoTranslate) {
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i) ?: continue
                val pos = rv.getChildAdapterPosition(child)
                val tweetIdx = pos - headerOffset
                val item = items.getOrNull(tweetIdx) ?: continue
                if (item.translatedText.isNullOrBlank() &&
                    app.translator.cached(item.id).isNullOrBlank() &&
                    item.text.isNotBlank() &&
                    app.translator.needsTranslation(item.text) &&
                    requestedTranslations.add(item.id)
                ) {
                    onRequestTranslate(item)
                }
                val q = item.quoted
                if (q != null &&
                    q.translatedText.isNullOrBlank() &&
                    app.translator.cached("q_${q.id}").isNullOrBlank() &&
                    q.text.isNotBlank() &&
                    app.translator.needsTranslation(q.text) &&
                    requestedQuoteTranslations.add(q.id)
                ) {
                    onRequestTranslateQuote(item)
                }
            }
        }
    }

    init {
        setHasStableIds(true)
    }

    private val headerOffset: Int
        get() = if (hasProfileHeader || hasVideoPostHeader) 1 else 0

    override fun onAttachedToRecyclerView(rv: RecyclerView) {
        super.onAttachedToRecyclerView(rv)
        recyclerView = rv
        rv.addOnScrollListener(scrollStateListener)
        rv.setHasFixedSize(true)
        rv.setItemViewCacheSize(if (isWaterfallMode) 8 else 6)
        rv.recycledViewPool.setMaxRecycledViews(VIEW_TYPE_TWEET, if (isWaterfallMode) 16 else 12)
        if (isWaterfallMode) {
            (rv as? TvFeedRecyclerView)?.onFastScrollChanged = { fast ->
                isFastScrolling = fast
                try {
                    val reqMgr = Glide.with(rv)
                    if (fast) {
                        reqMgr.pauseRequests()
                    } else {
                        reqMgr.resumeRequests()
                        flushPendingAfterScroll(rv)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onDetachedFromRecyclerView(rv: RecyclerView) {
        rv.removeOnScrollListener(scrollStateListener)
        (rv as? TvFeedRecyclerView)?.onFastScrollChanged = null
        try {
            Glide.with(rv).resumeRequests()
        } catch (_: Exception) {
        }
        super.onDetachedFromRecyclerView(rv)
        recyclerView = null
        isRecyclerScrolling = false
        isFastScrolling = false
        pendingTextPositions.clear()
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        if (holder is ProfileHeaderVH || holder is LoadMoreVH) {
            (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        when (holder) {
            is TweetVH -> holder.recycleMedia()
            is WaterfallTweetVH -> holder.recycleMedia()
        }
    }

    fun setProfileHeader(user: UserProfile?, tab: ProfileTab, mediaSubTab: ProfileTab) {
        headerProfile = user
        headerTab = tab
        headerMediaTab = mediaSubTab
        if (hasProfileHeader) notifyItemChanged(0, PAYLOAD_PROFILE_HEADER)
    }

    fun setVideoPostHeader(tweet: TweetItem, repliesCount: Int, loaded: Boolean) {
        if (videoHeaderTweet?.id != tweet.id) videoHeaderShowOriginal = false
        videoHeaderTweet = tweet
        videoHeaderRepliesCount = repliesCount
        videoHeaderRepliesLoaded = loaded
        if (hasVideoPostHeader) notifyItemChanged(0, PAYLOAD_VIDEO_HEADER)
    }

    fun setLoadMoreState(hasMore: Boolean, loading: Boolean, showFooter: Boolean = true) {
        val oldFooter = showLoadMoreFooter
        val oldHasMore = hasMoreItems
        val oldLoading = isLoadingMore
        val newFooter = showFooter && items.isNotEmpty()
        showLoadMoreFooter = newFooter
        hasMoreItems = hasMore
        isLoadingMore = loading
        val footerPos = headerOffset + items.size
        when {
            !oldFooter && newFooter -> notifyItemInserted(footerPos)
            oldFooter && !newFooter -> notifyItemRemoved(footerPos)
            oldFooter && newFooter && (oldLoading != loading || oldHasMore != hasMore) ->
                notifyItemChanged(footerPos, PAYLOAD_LOAD_MORE)
        }
    }

    fun submitList(newItems: List<TweetItem>) {
        if (hasProfileHeader || hasVideoPostHeader) {
            val oldTweetCount = items.size
            val hadFooter = showLoadMoreFooter
            items.clear()
            items.addAll(newItems)
            if (oldTweetCount > 0) notifyItemRangeRemoved(headerOffset, oldTweetCount)
            if (newItems.isNotEmpty()) notifyItemRangeInserted(headerOffset, newItems.size)
            if (hadFooter && newItems.isEmpty()) {
                showLoadMoreFooter = false
                notifyItemRemoved(headerOffset)
            }
        } else {
            items.clear()
            items.addAll(newItems)
            if (newItems.isEmpty()) showLoadMoreFooter = false
            notifyDataSetChanged()
        }
    }

    fun appendItems(more: List<TweetItem>): Int {
        if (more.isEmpty()) return 0
        val existingIds = items.mapTo(HashSet()) { it.id }
        val unique = more.filter { existingIds.add(it.id) }
        if (unique.isEmpty()) return 0
        val insertPos = headerOffset + items.size
        items.addAll(unique)
        notifyItemRangeInserted(insertPos, unique.size)
        return unique.size
    }

    fun currentItems(): List<TweetItem> = items

    fun updateItem(tweetIndex: Int, updated: TweetItem) {
        if (tweetIndex in items.indices) {
            items[tweetIndex] = updated
            notifyItemChanged(tweetIndex + headerOffset, PAYLOAD_ACTIONS)
        }
    }

    fun updateById(tweetId: String, transform: (TweetItem) -> TweetItem) {
        val idx = items.indexOfFirst { it.id == tweetId }
        if (idx >= 0) {
            items[idx] = transform(items[idx])
            notifyItemChanged(idx + headerOffset, PAYLOAD_ACTIONS)
        }
    }

    fun removeItemById(tweetId: String): Boolean {
        val idx = items.indexOfFirst { it.id == tweetId }
        if (idx < 0) return false
        items.removeAt(idx)
        notifyItemRemoved(idx + headerOffset)
        return true
    }

    fun updateTranslationById(tweetId: String, translatedText: String, forceShowTranslated: Boolean = false) {
        if (forceShowTranslated) {
            showingOriginalIds.remove(tweetId)
            forceTranslatedIds.add(tweetId)
        }
        val idx = items.indexOfFirst { it.id == tweetId }
        if (idx >= 0) {
            items[idx] = items[idx].copy(translatedText = translatedText)
            val adapterPos = idx + headerOffset
            if (isRecyclerScrolling && !forceShowTranslated) {
                pendingTextPositions.add(adapterPos)
            } else {
                notifyItemChanged(adapterPos, PAYLOAD_TEXT)
            }
        }
        if (hasVideoPostHeader && videoHeaderTweet?.id == tweetId) {
            videoHeaderTweet = videoHeaderTweet?.copy(translatedText = translatedText)
            if (forceShowTranslated) videoHeaderShowOriginal = false
            notifyItemChanged(0, PAYLOAD_VIDEO_HEADER)
        }
    }

    fun updateQuoteTranslationById(tweetId: String, translatedQuoteText: String) {
        val idx = items.indexOfFirst { it.id == tweetId }
        if (idx >= 0) {
            val q = items[idx].quoted ?: return
            items[idx] = items[idx].copy(quoted = q.copy(translatedText = translatedQuoteText))
            val adapterPos = idx + headerOffset
            if (isRecyclerScrolling) {
                pendingTextPositions.add(adapterPos)
            } else {
                notifyItemChanged(adapterPos, PAYLOAD_TEXT)
            }
        }
    }

    /** Returns true if now showing original text, false if showing Chinese translation. */
    fun toggleOriginalById(tweetId: String): Boolean {
        if (hasVideoPostHeader && videoHeaderTweet?.id == tweetId) {
            videoHeaderShowOriginal = !videoHeaderShowOriginal
            notifyItemChanged(0, PAYLOAD_VIDEO_HEADER)
            return videoHeaderShowOriginal
        }
        val nowOriginal = if (showingOriginalIds.contains(tweetId)) {
            showingOriginalIds.remove(tweetId)
            forceTranslatedIds.add(tweetId)
            false
        } else {
            showingOriginalIds.add(tweetId)
            true
        }
        val idx = items.indexOfFirst { it.id == tweetId }
        if (idx >= 0) notifyItemChanged(idx + headerOffset, PAYLOAD_TEXT)
        return nowOriginal
    }

    override fun getItemCount(): Int = headerOffset + items.size + (if (showLoadMoreFooter) 1 else 0)

    override fun getItemId(position: Int): Long = when (getItemViewType(position)) {
        VIEW_TYPE_PROFILE_HEADER -> -1L
        VIEW_TYPE_VIDEO_HEADER -> -2L
        VIEW_TYPE_LOAD_MORE -> -3L
        else -> {
            val tweetIdx = position - headerOffset
            val id = items.getOrNull(tweetIdx)?.id
            id?.toLongOrNull() ?: (id?.hashCode()?.toLong() ?: position.toLong())
        }
    }

    override fun getItemViewType(position: Int): Int = when {
        hasProfileHeader && position == 0 -> VIEW_TYPE_PROFILE_HEADER
        hasVideoPostHeader && position == 0 -> VIEW_TYPE_VIDEO_HEADER
        showLoadMoreFooter && position == itemCount - 1 -> VIEW_TYPE_LOAD_MORE
        else -> VIEW_TYPE_TWEET
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_PROFILE_HEADER -> ProfileHeaderVH(ItemProfileHeaderBinding.inflate(inflater, parent, false))
            VIEW_TYPE_VIDEO_HEADER -> VideoHeaderVH(ItemVideoCommentHeaderBinding.inflate(inflater, parent, false))
            VIEW_TYPE_LOAD_MORE -> LoadMoreVH(ItemLoadMoreBinding.inflate(inflater, parent, false))
            else -> if (isWaterfallMode) {
                WaterfallTweetVH(ItemTweetWaterfallBinding.inflate(inflater, parent, false))
            } else {
                TweetVH(ItemTweetBinding.inflate(inflater, parent, false))
            }
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        if (holder is ProfileHeaderVH && payloads.contains(PAYLOAD_PROFILE_HEADER)) {
            holder.bind(headerProfile, headerTab, headerMediaTab)
            return
        }
        if (holder is VideoHeaderVH && payloads.contains(PAYLOAD_VIDEO_HEADER)) {
            videoHeaderTweet?.let { holder.bind(it) }
            return
        }
        if (holder is LoadMoreVH && payloads.contains(PAYLOAD_LOAD_MORE)) {
            holder.bind(hasMoreItems, isLoadingMore)
            return
        }
        if (holder is WaterfallTweetVH) {
            val tweetIdx = position - headerOffset
            if (tweetIdx !in items.indices) return
            val item = items[tweetIdx]
            if (payloads.contains(PAYLOAD_TEXT)) holder.bindTextAndTranslate(item)
            if (payloads.contains(PAYLOAD_ACTIONS)) holder.bindActions(item)
            return
        }
        if (holder is TweetVH) {
            val tweetIdx = position - headerOffset
            if (tweetIdx !in items.indices) return
            val item = items[tweetIdx]
            if (payloads.contains(PAYLOAD_TEXT)) holder.bindTextAndTranslate(item)
            if (payloads.contains(PAYLOAD_ACTIONS)) holder.bindActions(item)
            return
        }
        onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is ProfileHeaderVH -> holder.bind(headerProfile, headerTab, headerMediaTab)
            is VideoHeaderVH -> videoHeaderTweet?.let { holder.bind(it) }
            is LoadMoreVH -> holder.bind(hasMoreItems, isLoadingMore)
            is WaterfallTweetVH -> {
                val tweetIdx = position - headerOffset
                if (tweetIdx !in items.indices) return
                holder.bind(items[tweetIdx])
            }
            is TweetVH -> {
                val tweetIdx = position - headerOffset
                if (tweetIdx !in items.indices) return
                val item = items[tweetIdx]
                val showSpine = item.connectedReply != null || (forceSpineForReplies && tweetIdx < items.lastIndex)
                holder.bind(item, showSpine)
            }
        }
    }

    inner class LoadMoreVH(private val b: ItemLoadMoreBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(hasMore: Boolean, loading: Boolean) {
            b.progressLoadMore.visibility = if (loading) View.VISIBLE else View.GONE
            b.tvLoadMore.text = when {
                loading -> "正在加载更多..."
                hasMore -> "加载更多"
                else -> "没有更多了"
            }
            b.tvLoadMore.setTextColor(
                ContextCompat.getColor(
                    b.root.context,
                    if (hasMore || loading) R.color.ink2 else R.color.ink3
                )
            )
            b.btnLoadMore.setOnClickListener { if (hasMoreItems && !isLoadingMore) onLoadMore() }
            b.btnLoadMore.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && hasMoreItems && !isLoadingMore) onLoadMore()
            }
            b.btnLoadMore.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { onFocusRail(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> true // Stay cleanly inside feed!
                    else -> false
                }
            }
        }
    }

    inner class VideoHeaderVH(private val b: ItemVideoCommentHeaderBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(tweet: TweetItem) {
            val ctx = b.root.context
            b.tvVidHeadAuthor.text = tweet.authorName
            val timeStr = if (tweet.createdAtMs > 0L) formatExactTimestamp(tweet.createdAtMs) else tweet.createdAtRelative
            val meta = listOfNotNull(
                tweet.authorHandle.takeIf { it.isNotBlank() }?.let { "@$it" },
                timeStr.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            b.tvVidHeadMeta.text = meta

            if (tweet.authorAvatarUrl.isNotBlank() && b.ivVidHeadAvatar.tag != tweet.authorAvatarUrl) {
                b.ivVidHeadAvatar.tag = tweet.authorAvatarUrl
                Glide.with(ctx)
                    .load(tweet.authorAvatarUrl)
                    .apply(ProxyGlideRegistrar.lowMemOptions)
                    .transform(CircleCrop())
                    .override(80, 80)
                    .dontAnimate()
                    .placeholder(R.drawable.bg_avatar_placeholder)
                    .into(b.ivVidHeadAvatar)
            }

            val app = XLineApp.instance
            val autoTrans = app.prefs.autoTranslate
            val cachedTrans = tweet.translatedText ?: app.translator.cached(tweet.id)
            val hasTrans = !cachedTrans.isNullOrBlank() && (autoTrans || forceTranslatedIds.contains(tweet.id))
            val displayText = if (hasTrans && !videoHeaderShowOriginal) cachedTrans!! else tweet.text
            b.tvVidHeadBody.text = displayText
            b.tvVidHeadBody.visibility = if (displayText.isNotBlank()) View.VISIBLE else View.GONE

            if (hasTrans) {
                b.btnVidHeadOriginal.visibility = View.VISIBLE
                b.btnVidHeadOriginal.text = app.translator.currentLanguageLabel(
                    tweetId = tweet.id,
                    originalText = tweet.text,
                    sourceHint = tweet.translationSource,
                    showingOriginal = videoHeaderShowOriginal
                )
                b.btnVidHeadOriginal.setOnClickListener {
                    videoHeaderShowOriginal = !videoHeaderShowOriginal
                    notifyItemChanged(0, PAYLOAD_VIDEO_HEADER)
                }
            } else {
                b.btnVidHeadOriginal.visibility = View.GONE
            }

            val statsParts = ArrayList<String>()
            if (tweet.likeCount > 0) statsParts.add("${formatCount(tweet.likeCount)} 喜欢")
            if (tweet.retweetCount > 0) statsParts.add("${formatCount(tweet.retweetCount)} 转发")
            if (tweet.bookmarkCount > 0) statsParts.add("${formatCount(tweet.bookmarkCount)} 书签")
            if (statsParts.isNotEmpty()) {
                b.tvVidHeadStats.visibility = View.VISIBLE
                b.tvVidHeadStats.text = statsParts.joinToString("  ·  ")
            } else {
                b.tvVidHeadStats.visibility = View.GONE
            }

            b.tvVidHeadRepliesLabel.text = when {
                videoHeaderRepliesCount > 0 -> "评论 · $videoHeaderRepliesCount"
                videoHeaderRepliesLoaded -> "评论"
                else -> "评论"
            }

            // Bind focusable links from the video post (open in built-in/external browser + copy)
            val links = ArrayList<com.xlinetv.app.data.TweetLink>()
            val seenUrls = HashSet<String>()
            for (l in tweet.links) {
                val u = l.url.trim()
                if (u.startsWith("http") && seenUrls.add(u)) links.add(l)
            }
            if (links.isEmpty() && tweet.text.contains("http")) {
                val regex = Regex("https?://[^\\s\\u3000\"'<>\\)\\]]+")
                regex.findAll(tweet.text).forEach { m ->
                    val u = m.value.trimEnd('.', ',', ';', '!', '?')
                    if (seenUrls.add(u)) {
                        val disp = u.removePrefix("https://").removePrefix("http://").removePrefix("www.")
                        links.add(com.xlinetv.app.data.TweetLink(url = u, displayUrl = disp))
                    }
                }
            }

            fun openLink(url: String) {
                val clean = url.trim()
                if (clean.isBlank()) return
                if (XLineApp.instance.prefs.useBuiltInBrowser) {
                    ctx.startActivity(
                        android.content.Intent(ctx, WebLoginActivity::class.java)
                            .putExtra(WebLoginActivity.EXTRA_BROWSE_URL, clean)
                    )
                } else {
                    try {
                        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(clean)))
                    } catch (_: Exception) {
                        android.widget.Toast.makeText(ctx, "未检测到外部浏览器，已改用内置浏览器", android.widget.Toast.LENGTH_SHORT).show()
                        ctx.startActivity(
                            android.content.Intent(ctx, WebLoginActivity::class.java)
                                .putExtra(WebLoginActivity.EXTRA_BROWSE_URL, clean)
                        )
                    }
                }
            }

            fun copyLink(url: String) {
                val clean = url.trim()
                if (clean.isBlank()) return
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("url", clean))
                android.widget.Toast.makeText(ctx, "已复制链接", android.widget.Toast.LENGTH_SHORT).show()
            }

            val linkRows = ArrayList<Pair<View, View>>()
            if (links.isEmpty()) {
                b.layoutVidHeadLinks.visibility = View.GONE
                b.layoutVidHeadLinks.removeAllViews()
                b.layoutVidHeadLinks.tag = null
            } else {
                b.layoutVidHeadLinks.visibility = View.VISIBLE
                val sig = links.joinToString("|") { it.url }
                if (b.layoutVidHeadLinks.tag != sig || b.layoutVidHeadLinks.childCount != links.size) {
                    b.layoutVidHeadLinks.tag = sig
                    b.layoutVidHeadLinks.removeAllViews()
                    val inflater = LayoutInflater.from(ctx)
                    links.forEach { link ->
                        val row = inflater.inflate(R.layout.item_detail_link, b.layoutVidHeadLinks, false)
                        val btnOpen = row.findViewById<View>(R.id.btnLinkOpen)
                        val btnCopy = row.findViewById<View>(R.id.btnLinkCopy)
                        val tvLabel = row.findViewById<android.widget.TextView>(R.id.tvLinkLabel)
                        tvLabel.text = link.displayUrl.ifBlank { link.url }
                        btnOpen.setOnClickListener { openLink(link.url) }
                        btnOpen.setOnLongClickListener { copyLink(link.url); true }
                        btnCopy.setOnClickListener { copyLink(link.url) }
                        b.layoutVidHeadLinks.addView(row)
                    }
                }
                for (i in 0 until b.layoutVidHeadLinks.childCount) {
                    val row = b.layoutVidHeadLinks.getChildAt(i)
                    val btnOpen = row.findViewById<View>(R.id.btnLinkOpen)
                    val btnCopy = row.findViewById<View>(R.id.btnLinkCopy)
                    if (btnOpen != null && btnCopy != null) linkRows.add(btnOpen to btnCopy)
                }
                linkRows.forEachIndexed { idx, (btnOpen, btnCopy) ->
                    btnOpen.setOnKeyListener { _, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> { onFocusRail(); true }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> { btnCopy.requestFocus(); true }
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                if (idx > 0) linkRows[idx - 1].first.requestFocus()
                                else b.layoutVideoHeaderContent.requestFocus()
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (idx < linkRows.lastIndex) linkRows[idx + 1].first.requestFocus()
                                else if (items.isNotEmpty()) focusAdapterPosition(1)
                                true
                            }
                            else -> false
                        }
                    }
                    btnCopy.setOnKeyListener { _, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> { btnOpen.requestFocus(); true }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> true
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                if (idx > 0) linkRows[idx - 1].second.requestFocus()
                                else b.layoutVideoHeaderContent.requestFocus()
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (idx < linkRows.lastIndex) linkRows[idx + 1].second.requestFocus()
                                else if (items.isNotEmpty()) focusAdapterPosition(1)
                                true
                            }
                            else -> false
                        }
                    }
                }
            }

            b.layoutVideoHeaderContent.setOnLongClickListener {
                onLongPressTranslate(tweet)
                true
            }
            b.layoutVideoHeaderContent.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { onFocusRail(); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (b.btnVidHeadOriginal.visibility == View.VISIBLE) b.btnVidHeadOriginal.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        when {
                            linkRows.isNotEmpty() -> linkRows[0].first.requestFocus()
                            items.isNotEmpty() -> focusAdapterPosition(1)
                        }
                        true
                    }
                    else -> false
                }
            }
            b.btnVidHeadOriginal.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { b.layoutVideoHeaderContent.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        when {
                            linkRows.isNotEmpty() -> linkRows[0].first.requestFocus()
                            items.isNotEmpty() -> focusAdapterPosition(1)
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    inner class ProfileHeaderVH(private val b: ItemProfileHeaderBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(user: UserProfile?, activeTab: ProfileTab, mediaSubTab: ProfileTab) {
            val ctx = b.root.context
            b.tvProfileName.text = user?.name ?: "加载中..."
            b.ivProfileVerified.visibility = if (user?.isVerified == true) View.VISIBLE else View.GONE
            b.tvProfileHandle.text = if (!user?.handle.isNullOrBlank()) "@${user?.handle}" else ""
            b.btnProfileSettings.visibility = if (isOwnProfile) View.VISIBLE else View.GONE
            b.btnProfileFollow.visibility = if (!isOwnProfile && user != null) View.VISIBLE else View.GONE
            if (!isOwnProfile && user != null) {
                val following = user.isFollowing
                b.btnProfileFollow.text = if (following) "正在关注" else "关注"
                b.btnProfileFollow.setBackgroundResource(
                    if (following) R.drawable.bg_button_outline else R.drawable.bg_button_primary
                )
                b.btnProfileFollow.setTextColor(
                    ContextCompat.getColor(ctx, if (following) R.color.ink_pure else R.color.bg)
                )
            }

            if (user != null) {
                val f1 = formatCount(user.followingCount).ifEmpty { "0" }
                val f2 = formatCount(user.followersCount).ifEmpty { "0" }
                val pureWhite = ContextCompat.getColor(ctx, R.color.ink_pure)
                val sb = android.text.SpannableStringBuilder()
                fun appendStat(num: String, label: String) {
                    val start = sb.length
                    sb.append(num)
                    sb.setSpan(android.text.style.ForegroundColorSpan(pureWhite), start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.append(" ").append(label)
                }
                appendStat(f1, "正在关注")
                sb.append("    ")
                appendStat(f2, "关注者")
                b.tvProfileStats.text = sb
                if (user.bio.isNotBlank()) {
                    b.tvProfileBio.visibility = View.VISIBLE
                    b.tvProfileBio.text = user.bio
                } else {
                    b.tvProfileBio.visibility = View.GONE
                }
                if (user.avatarUrl.isNotBlank() && b.ivProfileAvatar.tag != user.avatarUrl) {
                    b.ivProfileAvatar.tag = user.avatarUrl
                    Glide.with(ctx)
                        .load(user.avatarUrl)
                        .apply(ProxyGlideRegistrar.lowMemOptions)
                        .transform(CircleCrop())
                        .override(144, 144)
                        .dontAnimate()
                        .into(b.ivProfileAvatar)
                }
            }

            val active = ContextCompat.getColor(ctx, R.color.ink_pure)
            val muted = ContextCompat.getColor(ctx, R.color.ink2)

            val postsOn = activeTab == ProfileTab.POSTS
            val repliesOn = activeTab == ProfileTab.REPLIES
            val repostsOn = activeTab == ProfileTab.REPOSTS
            val mediaOn = activeTab == ProfileTab.MEDIA_VIDEOS || activeTab == ProfileTab.MEDIA_PHOTOS
            val showingPhotos = if (mediaOn) activeTab == ProfileTab.MEDIA_PHOTOS else mediaSubTab == ProfileTab.MEDIA_PHOTOS

            fun styleTab(
                tv: android.widget.TextView,
                iv: android.widget.ImageView,
                ind: View,
                selected: Boolean
            ) {
                val color = if (selected) active else muted
                tv.setTextColor(color)
                tv.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                ImageViewCompat.setImageTintList(iv, ColorStateList.valueOf(color))
                ind.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            }

            styleTab(b.tvTabPosts, b.ivTabPosts, b.indPosts, postsOn)
            styleTab(b.tvTabReplies, b.ivTabReplies, b.indReplies, repliesOn)
            styleTab(b.tvTabReposts, b.ivTabReposts, b.indReposts, repostsOn)

            b.ivTabMedia.setImageResource(
                if (showingPhotos) R.drawable.ic_profile_photos else R.drawable.ic_nav_video
            )
            b.tvTabMedia.text = if (showingPhotos) "图片" else "视频"
            styleTab(b.tvTabMedia, b.ivTabMedia, b.indMedia, mediaOn)
            ImageViewCompat.setImageTintList(
                b.ivTabMediaSwap,
                ColorStateList.valueOf(if (mediaOn) active else muted)
            )

            b.btnProfileSettings.setOnClickListener { onProfileOpenSettings() }
            b.btnProfileFollow.setOnClickListener { onProfileToggleFollow() }
            b.tabProfilePosts.setOnClickListener { onProfileSelectTab(ProfileTab.POSTS) }
            b.tabProfileReplies.setOnClickListener { onProfileSelectTab(ProfileTab.REPLIES) }
            b.tabProfileReposts.setOnClickListener { onProfileSelectTab(ProfileTab.REPOSTS) }
            b.tabProfileMedia.setOnClickListener {
                val next = when (activeTab) {
                    ProfileTab.MEDIA_VIDEOS -> ProfileTab.MEDIA_PHOTOS
                    ProfileTab.MEDIA_PHOTOS -> ProfileTab.MEDIA_VIDEOS
                    else -> mediaSubTab
                }
                onProfileSelectTab(next)
            }

            fun handleTabUp(): Boolean {
                when {
                    isOwnProfile -> b.btnProfileSettings.requestFocus()
                    b.btnProfileFollow.visibility == View.VISIBLE -> b.btnProfileFollow.requestFocus()
                    else -> onProfileFocusBack()
                }
                return true
            }

            b.btnProfileSettings.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { onFocusRail(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { focusActiveHeaderTab(); true }
                    else -> false
                }
            }
            b.btnProfileFollow.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> { onProfileFocusBack(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { focusActiveHeaderTab(); true }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    else -> false
                }
            }
            b.tabProfilePosts.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { onFocusRail(); true }
                    KeyEvent.KEYCODE_DPAD_UP -> handleTabUp()
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { b.tabProfileReplies.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { if (items.isNotEmpty()) focusAdapterPosition(1); true }
                    else -> false
                }
            }
            b.tabProfileReplies.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { b.tabProfilePosts.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_UP -> handleTabUp()
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { b.tabProfileReposts.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { if (items.isNotEmpty()) focusAdapterPosition(1); true }
                    else -> false
                }
            }
            b.tabProfileReposts.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { b.tabProfileReplies.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_UP -> handleTabUp()
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { b.tabProfileMedia.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { if (items.isNotEmpty()) focusAdapterPosition(1); true }
                    else -> false
                }
            }
            b.tabProfileMedia.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { b.tabProfileReposts.requestFocus(); true }
                    KeyEvent.KEYCODE_DPAD_UP -> handleTabUp()
                    KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    KeyEvent.KEYCODE_DPAD_DOWN -> { if (items.isNotEmpty()) focusAdapterPosition(1); true }
                    else -> false
                }
            }
        }

        fun focusActiveHeaderTab() {
            val target = when (headerTab) {
                ProfileTab.POSTS -> b.tabProfilePosts
                ProfileTab.REPLIES -> b.tabProfileReplies
                ProfileTab.REPOSTS -> b.tabProfileReposts
                ProfileTab.MEDIA_VIDEOS, ProfileTab.MEDIA_PHOTOS -> b.tabProfileMedia
            }
            target.requestFocus()
        }
    }

    /** Ultra-flat, zero-allocation ViewHolder dedicated to 2-column waterfall feeds (locked 60fps on Android TV). */
    inner class WaterfallTweetVH(private val b: ItemTweetWaterfallBinding) : RecyclerView.ViewHolder(b.root) {

        init {
            val mediaRadiusPx = 10f * b.root.resources.displayMetrics.density
            val roundOutline = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, mediaRadiusPx)
                }
            }
            b.ivMediaThumb.outlineProvider = roundOutline
            b.ivMediaThumb.clipToOutline = true
            b.ivQuoteMedia.outlineProvider = roundOutline
            b.ivQuoteMedia.clipToOutline = true

            b.layoutTweetRoot.setOnFocusChangeListener { _, hasFocus ->
                val tweetIdx = bindingAdapterPosition - headerOffset
                if (hasFocus && tweetIdx in items.indices) onItemFocused(tweetIdx)
            }
            b.layoutTweetRoot.setOnClickListener {
                val tweetIdx = bindingAdapterPosition - headerOffset
                if (tweetIdx in items.indices) onOpenTweet(items[tweetIdx], tweetIdx)
            }
            b.layoutTweetRoot.setOnLongClickListener {
                val tweetIdx = bindingAdapterPosition - headerOffset
                if (tweetIdx in items.indices) onLongPressTranslate(items[tweetIdx])
                true
            }
            b.layoutTweetRoot.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val adapterPos = bindingAdapterPosition
                val lp = itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams
                val spanIdx = lp?.spanIndex ?: 0
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (spanIdx == 0) {
                            onFocusRail()
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if ((spanIdx == 1 || items.size <= 1) && onFocusHeaderRefresh != null) {
                            onFocusHeaderRefresh.invoke()
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val rv = recyclerView
                        !showLoadMoreFooter && adapterPos >= itemCount - 1 && rv?.canScrollVertically(1) == false
                    }
                    else -> false
                }
            }
        }

        fun bind(item: TweetItem) {
            val ctx = b.root.context
            val density = ctx.resources.displayMetrics.density
            val rvH = recyclerView?.height ?: 0
            val maxCardH = if (rvH > 0) {
                (rvH - (18 * density).toInt()).coerceAtLeast((280 * density).toInt())
            } else {
                (ctx.resources.displayMetrics.heightPixels - (120 * density).toInt())
                    .coerceAtLeast((320 * density).toInt())
            }
            b.layoutTweetRoot.maxHeightPx = maxCardH

            val availDp = (maxCardH / density).toInt()
            val hasMedia = item.media.firstOrNull()?.thumbnailUrl?.isNotBlank() == true
            val quote = item.quoted
            val hasQuote = quote != null
            val hasQuoteMedia = quote != null && (
                quote.media.firstOrNull()?.thumbnailUrl?.isNotBlank() == true ||
                    !quote.thumbnailUrl.isNullOrBlank()
                )

            // Adapt media heights so the entire card (author + text + media + quote + actions) ALWAYS fits cleanly in viewport
            val mediaHdp = when {
                hasMedia && hasQuoteMedia -> if (availDp < 480) 110 else 128
                hasMedia && hasQuote -> if (availDp < 480) 124 else 142
                else -> if (availDp < 480) 142 else 160
            }
            val quoteMediaHdp = when {
                hasMedia && hasQuoteMedia -> if (availDp < 480) 92 else 108
                else -> if (availDp < 480) 118 else 134
            }
            val mediaHpx = (mediaHdp * density).toInt()
            if (b.cardMedia.layoutParams.height != mediaHpx) {
                b.cardMedia.layoutParams = b.cardMedia.layoutParams.apply { height = mediaHpx }
            }
            val qMediaHpx = (quoteMediaHdp * density).toInt()
            if (b.cardQuoteMedia.layoutParams.height != qMediaHpx) {
                b.cardQuoteMedia.layoutParams = b.cardQuoteMedia.layoutParams.apply { height = qMediaHpx }
            }

            if (!item.retweetedBy.isNullOrBlank()) {
                b.tvRetweeted.visibility = View.VISIBLE
                b.tvRetweeted.text = "${item.retweetedBy} 转发"
            } else {
                b.tvRetweeted.visibility = View.GONE
            }

            if (item.authorAvatarUrl.isNotBlank()) {
                if (b.ivAvatar.tag != item.authorAvatarUrl) {
                    b.ivAvatar.tag = item.authorAvatarUrl
                    Glide.with(ctx)
                        .load(item.authorAvatarUrl)
                        .apply(AVATAR_OPTIONS)
                        .into(b.ivAvatar)
                }
            } else {
                b.ivAvatar.tag = null
                Glide.with(ctx).clear(b.ivAvatar)
                b.ivAvatar.setImageResource(R.drawable.bg_avatar_placeholder)
            }

            b.tvAuthor.text = item.authorName
            b.ivVerified.visibility = if (item.isVerified) View.VISIBLE else View.GONE
            if (item.authorHandle.isNotBlank()) {
                b.tvHandle.visibility = View.VISIBLE
                b.tvHandle.text = "@${item.authorHandle}"
            } else {
                b.tvHandle.visibility = View.GONE
            }
            if (item.createdAtRelative.isNotBlank()) {
                b.tvTime.visibility = View.VISIBLE
                b.tvTime.text = "· ${item.createdAtRelative}"
            } else {
                b.tvTime.visibility = View.GONE
            }

            bindTextAndTranslate(item)

            val firstMedia = item.media.firstOrNull()
            if (firstMedia != null && firstMedia.thumbnailUrl.isNotBlank()) {
                b.cardMedia.visibility = View.VISIBLE
                if (b.ivMediaThumb.tag != firstMedia.thumbnailUrl) {
                    b.ivMediaThumb.tag = firstMedia.thumbnailUrl
                    Glide.with(ctx)
                        .load(firstMedia.thumbnailUrl)
                        .apply(WATERFALL_MEDIA_OPTIONS)
                        .into(b.ivMediaThumb)
                }

                val isVideo = firstMedia.type == MediaType.VIDEO || firstMedia.type == MediaType.GIF
                b.ivPlayBadge.visibility = if (isVideo) View.VISIBLE else View.GONE

                when {
                    firstMedia.type == MediaType.GIF -> {
                        b.tvMediaBadge.visibility = View.VISIBLE
                        b.tvMediaBadge.text = "GIF"
                    }
                    firstMedia.type == MediaType.VIDEO && firstMedia.durationMs > 0 -> {
                        b.tvMediaBadge.visibility = View.VISIBLE
                        b.tvMediaBadge.text = formatDuration(firstMedia.durationMs)
                    }
                    item.photos.size > 1 -> {
                        b.tvMediaBadge.visibility = View.VISIBLE
                        b.tvMediaBadge.text = "1/${item.photos.size}"
                    }
                    else -> b.tvMediaBadge.visibility = View.GONE
                }
            } else {
                b.cardMedia.visibility = View.GONE
                b.ivMediaThumb.tag = null
                Glide.with(ctx).clear(b.ivMediaThumb)
            }

            bindActions(item)
        }

        fun bindTextAndTranslate(item: TweetItem) {
            val ctx = b.root.context
            val app = XLineApp.instance
            val autoTrans = app.prefs.autoTranslate
            val cachedTrans = item.translatedText ?: app.translator.cached(item.id)
            val hasTrans = !cachedTrans.isNullOrBlank() && (autoTrans || forceTranslatedIds.contains(item.id))
            val showOriginal = showingOriginalIds.contains(item.id)
            val displayText = if (hasTrans && !showOriginal) cachedTrans!! else item.text

            val density = ctx.resources.displayMetrics.density
            val availDp = if (b.layoutTweetRoot.maxHeightPx > 0) {
                (b.layoutTweetRoot.maxHeightPx / density).toInt()
            } else 460
            val hasMedia = item.media.firstOrNull()?.thumbnailUrl?.isNotBlank() == true
            val quote = item.quoted
            val hasQuote = quote != null
            val hasQuoteMedia = quote != null && (
                quote.media.firstOrNull()?.thumbnailUrl?.isNotBlank() == true ||
                    !quote.thumbnailUrl.isNullOrBlank()
                )
            val bodyMaxLines = when {
                hasMedia && hasQuote -> 2
                hasMedia || hasQuoteMedia -> if (availDp < 480) 3 else 4
                hasQuote -> if (availDp < 480) 4 else 5
                else -> if (availDp < 480) 6 else 8
            }
            val quoteMaxLines = when {
                hasMedia && hasQuoteMedia -> 1
                hasMedia || hasQuoteMedia -> 2
                else -> 3
            }

            if (displayText.isNotBlank()) {
                b.tvBody.visibility = View.VISIBLE
                b.tvBody.maxLines = bodyMaxLines
                b.tvBody.text = displayText
                val charsPerLine = 26
                val likelyTruncated = displayText.length > bodyMaxLines * charsPerLine ||
                    displayText.count { it == '\n' } >= bodyMaxLines
                b.tvShowMore.visibility = if (likelyTruncated) View.VISIBLE else View.GONE
            } else {
                b.tvBody.visibility = View.GONE
                b.tvShowMore.visibility = View.GONE
            }

            if (!isFastScrolling && !hasTrans && autoTrans && item.text.isNotBlank() &&
                app.translator.needsTranslation(item.text) && requestedTranslations.add(item.id)
            ) {
                onRequestTranslate(item)
            }

            if (quote != null) {
                b.cardQuote.visibility = View.VISIBLE
                b.tvQuoteAuthor.text = quote.authorName
                val cachedQuoteTrans = quote.translatedText ?: app.translator.cached("q_${quote.id}")
                val quoteText = if (autoTrans && !showOriginal && !cachedQuoteTrans.isNullOrBlank()) {
                    cachedQuoteTrans
                } else {
                    quote.text
                }
                b.tvQuoteBody.maxLines = quoteMaxLines
                b.tvQuoteBody.text = quoteText
                b.tvQuoteBody.visibility = if (quoteText.isNotBlank()) View.VISIBLE else View.GONE
                if (!isFastScrolling && autoTrans && cachedQuoteTrans.isNullOrBlank() &&
                    quote.text.isNotBlank() && app.translator.needsTranslation(quote.text) &&
                    requestedQuoteTranslations.add(quote.id)
                ) {
                    onRequestTranslateQuote(item)
                }
                if (quote.authorAvatarUrl.isNotBlank() && b.ivQuoteAvatar.tag != quote.authorAvatarUrl) {
                    b.ivQuoteAvatar.tag = quote.authorAvatarUrl
                    Glide.with(ctx)
                        .load(quote.authorAvatarUrl)
                        .apply(QUOTE_AVATAR_OPTIONS)
                        .into(b.ivQuoteAvatar)
                }

                val qMedia = quote.media.firstOrNull()
                val qThumb = qMedia?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: quote.thumbnailUrl.orEmpty()
                if (qThumb.isNotBlank()) {
                    b.cardQuoteMedia.visibility = View.VISIBLE
                    if (b.ivQuoteMedia.tag != qThumb) {
                        b.ivQuoteMedia.tag = qThumb
                        Glide.with(ctx)
                            .load(qThumb)
                            .apply(WATERFALL_MEDIA_OPTIONS)
                            .into(b.ivQuoteMedia)
                    }
                    val qIsVideo = qMedia != null && (qMedia.type == MediaType.VIDEO || qMedia.type == MediaType.GIF)
                    b.ivQuotePlayBadge.visibility = if (qIsVideo) View.VISIBLE else View.GONE
                    val qPhotosCount = quote.media.count { it.type == MediaType.PHOTO }
                    when {
                        qMedia?.type == MediaType.GIF -> {
                            b.tvQuoteMediaBadge.visibility = View.VISIBLE
                            b.tvQuoteMediaBadge.text = "GIF"
                        }
                        qMedia?.type == MediaType.VIDEO && qMedia.durationMs > 0 -> {
                            b.tvQuoteMediaBadge.visibility = View.VISIBLE
                            b.tvQuoteMediaBadge.text = formatDuration(qMedia.durationMs)
                        }
                        qPhotosCount > 1 -> {
                            b.tvQuoteMediaBadge.visibility = View.VISIBLE
                            b.tvQuoteMediaBadge.text = "1/$qPhotosCount"
                        }
                        else -> b.tvQuoteMediaBadge.visibility = View.GONE
                    }
                } else {
                    b.cardQuoteMedia.visibility = View.GONE
                    b.ivQuoteMedia.tag = null
                    Glide.with(ctx).clear(b.ivQuoteMedia)
                }
            } else {
                b.cardQuote.visibility = View.GONE
                b.cardQuoteMedia.visibility = View.GONE
                b.ivQuoteMedia.tag = null
                Glide.with(ctx).clear(b.ivQuoteMedia)
            }
        }

        fun bindActions(item: TweetItem) {
            val ctx = b.root.context
            b.tvReplyCount.text = formatCount(item.replyCount)

            val hasReposts = item.retweetCount > 0
            b.ivRepost.visibility = if (hasReposts) View.VISIBLE else View.GONE
            b.tvRepostCount.visibility = if (hasReposts) View.VISIBLE else View.GONE
            if (hasReposts) b.tvRepostCount.text = formatCount(item.retweetCount)

            b.ivLike.setImageResource(if (item.liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
            b.tvLikeCount.text = formatCount(item.likeCount)
            b.tvLikeCount.setTextColor(
                ContextCompat.getColor(ctx, if (item.liked) R.color.heart else R.color.ink2)
            )

            b.ivBookmark.setImageResource(
                if (item.bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline
            )
        }

        fun recycleMedia() {
            val ctx = b.root.context
            b.ivMediaThumb.tag = null
            b.ivQuoteMedia.tag = null
            Glide.with(ctx).clear(b.ivMediaThumb)
            Glide.with(ctx).clear(b.ivQuoteMedia)
        }
    }

    inner class TweetVH(private val b: ItemTweetBinding) : RecyclerView.ViewHolder(b.root) {

        init {
            val radiusPx = 10f * b.root.resources.displayMetrics.density
            val roundOutline = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            b.ivMediaThumb.outlineProvider = roundOutline
            b.ivMediaThumb.clipToOutline = true
            b.ivQuoteMedia.outlineProvider = roundOutline
            b.ivQuoteMedia.clipToOutline = true

            val density = b.root.resources.displayMetrics.density
            b.cardMedia.layoutParams = b.cardMedia.layoutParams.apply {
                height = ((when {
                    isReplyPane -> 168
                    isDetailMode -> 300
                    isWaterfallMode -> 162
                    else -> 210
                }) * density).toInt()
            }

            if (isWaterfallMode) {
                b.layoutTweetRoot.setBackgroundResource(R.drawable.bg_waterfall_card)
                val lp = b.layoutTweetRoot.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    val m = (4 * density).toInt()
                    lp.setMargins(m, m, m, m)
                    b.layoutTweetRoot.layoutParams = lp
                }
                val padH = (12 * density).toInt()
                val padV = (9 * density).toInt()
                b.layoutTweetRoot.setPadding(padH, padV, padH, padV)
                b.viewBottomDivider.visibility = View.GONE

                val avSize = (34 * density).toInt()
                b.ivAvatar.layoutParams = b.ivAvatar.layoutParams.apply {
                    width = avSize
                    height = avSize
                }
                (b.ivAvatar.parent as? View)?.layoutParams =
                    (b.ivAvatar.parent as? View)?.layoutParams?.apply { width = avSize }
                b.tvAuthor.textSize = 15f
                b.tvAuthor.maxWidth = (155 * density).toInt()
                b.tvHandle.textSize = 13f
                b.tvTime.textSize = 13f
                b.tvBody.textSize = 15f
                b.tvBody.setLineSpacing(2f * density, 1f)
                b.tvQuoteBody.textSize = 13.5f
                b.tvQuoteAuthor.textSize = 13.5f
                (b.layoutActions.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin = (5 * density).toInt()
                val actH = (26 * density).toInt()
                listOf(b.btnReply, b.layoutRepost, b.btnLike, b.btnBookmark).forEach { v ->
                    v.layoutParams = v.layoutParams.apply { height = actH }
                }
                b.btnReply.isFocusable = false
                b.btnLike.isFocusable = false
                b.btnBookmark.isFocusable = false
                b.btnToggleOriginal.isFocusable = false
            } else if (isReplyPane) {
                val padH = (12 * density).toInt()
                val padV = (10 * density).toInt()
                b.layoutTweetRoot.setPadding(padH, padV, padH, padV)
                val avSize = (36 * density).toInt()
                b.ivAvatar.layoutParams = b.ivAvatar.layoutParams.apply {
                    width = avSize
                    height = avSize
                }
                (b.ivAvatar.parent as? View)?.layoutParams =
                    (b.ivAvatar.parent as? View)?.layoutParams?.apply { width = avSize }
                b.tvAuthor.textSize = 15f
                b.tvAuthor.maxWidth = (145 * density).toInt()
                b.tvHandle.textSize = 13f
                b.tvTime.textSize = 13f
                b.tvBody.textSize = 15.5f
                b.tvBody.setLineSpacing(3f * density, 1f)
            }

            // Attach all listeners ONCE per ViewHolder (zero allocations during rapid scroll!)
            b.layoutTweetRoot.setOnFocusChangeListener { _, hasFocus ->
                val adapterPos = bindingAdapterPosition
                val tweetIdx = adapterPos - headerOffset
                if (hasFocus && tweetIdx in items.indices) onItemFocused(tweetIdx)
            }
            b.layoutTweetRoot.setOnClickListener {
                val tweetIdx = bindingAdapterPosition - headerOffset
                if (tweetIdx in items.indices) onOpenTweet(items[tweetIdx], tweetIdx)
            }
            b.layoutTweetRoot.setOnLongClickListener {
                val tweetIdx = bindingAdapterPosition - headerOffset
                if (tweetIdx in items.indices) onLongPressTranslate(items[tweetIdx])
                true
            }
            b.layoutTweetRoot.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val adapterPos = bindingAdapterPosition
                if (isWaterfallMode) {
                    val lp = itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams
                    val spanIdx = lp?.spanIndex ?: 0
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (spanIdx == 0) {
                                onFocusRail()
                                return@setOnKeyListener true
                            }
                            return@setOnKeyListener false
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if ((spanIdx == 1 || items.size <= 1) && onFocusHeaderRefresh != null) {
                                onFocusHeaderRefresh.invoke()
                                return@setOnKeyListener true
                            }
                            return@setOnKeyListener false
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> return@setOnKeyListener false
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            val rv = recyclerView
                            if (!showLoadMoreFooter && adapterPos >= itemCount - 1 && rv?.canScrollVertically(1) == false) {
                                return@setOnKeyListener true
                            }
                            return@setOnKeyListener false
                        }
                    }
                    return@setOnKeyListener false
                }
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        b.btnReply.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        onFocusRail()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (isDetailMode && canScrollFocusedUp()) return@setOnKeyListener true
                        if (adapterPos > 0) focusAdapterPosition(adapterPos - 1)
                        else { onFocusHeaderRefresh?.invoke(); true }
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (isDetailMode && canScrollFocusedDown()) return@setOnKeyListener true
                        if (adapterPos < itemCount - 1) focusAdapterPosition(adapterPos + 1) else true
                    }
                    else -> false
                }
            }

            if (!isWaterfallMode) {
                b.btnLike.setOnClickListener {
                    val tweetIdx = bindingAdapterPosition - headerOffset
                    if (tweetIdx in items.indices) onToggleLike(items[tweetIdx], tweetIdx)
                }
                b.btnReply.setOnClickListener {
                    val tweetIdx = bindingAdapterPosition - headerOffset
                    if (tweetIdx in items.indices) onOpenReplies(items[tweetIdx])
                }
                b.btnBookmark.setOnClickListener {
                    val tweetIdx = bindingAdapterPosition - headerOffset
                    if (tweetIdx in items.indices) onToggleBookmark(items[tweetIdx], tweetIdx)
                }
                b.btnToggleOriginal.setOnClickListener {
                    val pos = bindingAdapterPosition
                    val tweetIdx = pos - headerOffset
                    val currentId = items.getOrNull(tweetIdx)?.id ?: return@setOnClickListener
                    if (showingOriginalIds.contains(currentId)) showingOriginalIds.remove(currentId)
                    else showingOriginalIds.add(currentId)
                    if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos, PAYLOAD_TEXT)
                }

                val actionKeyListener = View.OnKeyListener { view, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
                    val adapterPos = bindingAdapterPosition
                    when (keyCode) {
                        KeyEvent.KEYCODE_BACK -> {
                            b.layoutTweetRoot.requestFocus()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (view.id == R.id.btnReply) {
                                b.layoutTweetRoot.requestFocus()
                                true
                            } else false
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            if (adapterPos > 0) focusAdapterPosition(adapterPos - 1)
                            else { onFocusHeaderRefresh?.invoke(); true }
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (adapterPos < itemCount - 1) focusAdapterPosition(adapterPos + 1) else true
                        }
                        else -> false
                    }
                }
                b.btnLike.setOnKeyListener(actionKeyListener)
                b.btnReply.setOnKeyListener(actionKeyListener)
                b.btnBookmark.setOnKeyListener(actionKeyListener)
                b.btnToggleOriginal.setOnKeyListener(actionKeyListener)
            }
        }

        fun bind(item: TweetItem, showSpine: Boolean) {
            val ctx = b.root.context

            if (!item.retweetedBy.isNullOrBlank()) {
                b.tvRetweeted.visibility = View.VISIBLE
                b.tvRetweeted.text = "${item.retweetedBy} 转发"
            } else {
                b.tvRetweeted.visibility = View.GONE
            }

            if (item.authorAvatarUrl.isNotBlank()) {
                if (b.ivAvatar.tag != item.authorAvatarUrl) {
                    b.ivAvatar.tag = item.authorAvatarUrl
                    Glide.with(ctx)
                        .load(item.authorAvatarUrl)
                        .apply(AVATAR_OPTIONS)
                        .into(b.ivAvatar)
                }
            } else {
                b.ivAvatar.tag = null
                Glide.with(ctx).clear(b.ivAvatar)
                b.ivAvatar.setImageResource(R.drawable.bg_avatar_placeholder)
            }

            val connectedDown = showSpine || item.hasThreadBelow
            val connectedUp = item.isThreadChild
            b.viewSpineTop.visibility = if (connectedUp) View.VISIBLE else View.GONE
            b.viewSpine.visibility = if (connectedDown) View.VISIBLE else View.GONE

            if (!isWaterfallMode) {
                val density = b.root.resources.displayMetrics.density
                val padH = (16 * density).toInt()
                // Zero top/bottom padding & margin on connected edges so viewSpine touches viewSpineTop seamlessly!
                val padTop = if (connectedUp) 0 else (12 * density).toInt()
                val padBot = if (connectedDown) 0 else (12 * density).toInt()
                b.layoutTweetRoot.setPadding(padH, padTop, padH, padBot)
                b.layoutBodyColumn.setPadding(
                    0,
                    if (connectedUp) (12 * density).toInt() else 0,
                    0,
                    if (connectedDown) (12 * density).toInt() else 0
                )
                val lp = b.layoutTweetRoot.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    val mH = (4 * density).toInt()
                    val mTop = if (connectedUp) 0 else (4 * density).toInt()
                    val mBot = if (connectedDown) 0 else (4 * density).toInt()
                    if (lp.topMargin != mTop || lp.bottomMargin != mBot) {
                        lp.setMargins(mH, mTop, mH, mBot)
                        b.layoutTweetRoot.layoutParams = lp
                    }
                }
                b.viewBottomDivider.visibility = if (connectedDown) View.GONE else View.VISIBLE
            }

            b.tvAuthor.text = item.authorName
            b.ivVerified.visibility = if (item.isVerified) View.VISIBLE else View.GONE
            b.tvAuthorBadge.visibility = if (item.isFocalAuthorReply) View.VISIBLE else View.GONE
            if (item.authorHandle.isNotBlank()) {
                b.tvHandle.visibility = View.VISIBLE
                b.tvHandle.text = "@${item.authorHandle}"
            } else {
                b.tvHandle.visibility = View.GONE
            }
            if (item.createdAtRelative.isNotBlank()) {
                b.tvTime.visibility = View.VISIBLE
                b.tvTime.text = "· ${item.createdAtRelative}"
            } else {
                b.tvTime.visibility = View.GONE
            }

            bindTextAndTranslate(item)

            // Media attachment card
            val firstMedia = item.media.firstOrNull()
            if (firstMedia != null && firstMedia.thumbnailUrl.isNotBlank()) {
                b.cardMedia.visibility = View.VISIBLE
                if (b.ivMediaThumb.tag != firstMedia.thumbnailUrl) {
                    b.ivMediaThumb.tag = firstMedia.thumbnailUrl
                    Glide.with(ctx)
                        .load(firstMedia.thumbnailUrl)
                        .apply(DETAIL_MEDIA_OPTIONS)
                        .into(b.ivMediaThumb)
                }

                val isVideo = firstMedia.type == MediaType.VIDEO || firstMedia.type == MediaType.GIF
                b.ivPlayBadge.visibility = if (isVideo) View.VISIBLE else View.GONE

                when {
                    firstMedia.type == MediaType.GIF -> {
                        b.tvMediaBadge.visibility = View.VISIBLE
                        b.tvMediaBadge.text = "GIF"
                    }
                    firstMedia.type == MediaType.VIDEO && firstMedia.durationMs > 0 -> {
                        b.tvMediaBadge.visibility = View.VISIBLE
                        b.tvMediaBadge.text = formatDuration(firstMedia.durationMs)
                    }
                    item.photos.size > 1 -> {
                        b.tvMediaBadge.visibility = View.VISIBLE
                        b.tvMediaBadge.text = "1/${item.photos.size}"
                    }
                    else -> b.tvMediaBadge.visibility = View.GONE
                }
            } else {
                b.cardMedia.visibility = View.GONE
                b.ivMediaThumb.tag = null
                Glide.with(ctx).clear(b.ivMediaThumb)
            }

            bindActions(item)

            val reply = item.connectedReply
            if (reply != null) {
                b.layoutConnectedReply.visibility = View.VISIBLE
                b.tvReplyAuthor.text = reply.authorName
                b.tvReplyTime.text = reply.createdAtRelative
                b.tvReplyBody.text = reply.text
                if (reply.authorAvatarUrl.isNotBlank() && b.ivReplyAvatar.tag != reply.authorAvatarUrl) {
                    b.ivReplyAvatar.tag = reply.authorAvatarUrl
                    Glide.with(ctx)
                        .load(reply.authorAvatarUrl)
                        .apply(REPLY_AVATAR_OPTIONS)
                        .into(b.ivReplyAvatar)
                }
            } else {
                b.layoutConnectedReply.visibility = View.GONE
            }
        }

        fun bindTextAndTranslate(item: TweetItem) {
            val ctx = b.root.context
            val app = XLineApp.instance
            val autoTrans = app.prefs.autoTranslate
            val cachedTrans = item.translatedText ?: app.translator.cached(item.id)
            val hasTrans = !cachedTrans.isNullOrBlank() && (autoTrans || forceTranslatedIds.contains(item.id))
            val showOriginal = showingOriginalIds.contains(item.id)
            val displayText = if (hasTrans && !showOriginal) cachedTrans!! else item.text

            if (displayText.isNotBlank()) {
                b.tvBody.visibility = View.VISIBLE
                val maxTextLines = when {
                    isDetailMode || isReplyPane -> Int.MAX_VALUE
                    isWaterfallMode -> 8
                    else -> 5
                }
                b.tvBody.maxLines = maxTextLines
                b.tvBody.text = displayText
                val likelyTruncated = !isDetailMode && !isReplyPane &&
                    (displayText.length > (if (isWaterfallMode) 210 else 160) ||
                        displayText.count { it == '\n' } >= maxTextLines)
                b.tvShowMore.visibility = if (likelyTruncated) View.VISIBLE else View.GONE
            } else {
                b.tvBody.visibility = View.GONE
                b.tvShowMore.visibility = View.GONE
            }

            if (hasTrans && !isWaterfallMode) {
                b.btnToggleOriginal.visibility = View.VISIBLE
                b.btnToggleOriginal.text = app.translator.currentLanguageLabel(
                    tweetId = item.id,
                    originalText = item.text,
                    sourceHint = item.translationSource,
                    showingOriginal = showOriginal
                )
            } else {
                b.btnToggleOriginal.visibility = View.GONE
                if (!hasTrans && autoTrans && item.text.isNotBlank() && app.translator.needsTranslation(item.text)) {
                    if (requestedTranslations.add(item.id)) {
                        onRequestTranslate(item)
                    }
                }
            }

            // Quote card (with automatic translation!)
            val quote = item.quoted
            if (quote != null) {
                b.cardQuote.visibility = View.VISIBLE
                b.tvQuoteAuthor.text = quote.authorName
                val cachedQuoteTrans = quote.translatedText ?: app.translator.cached("q_${quote.id}")
                val quoteDisplay = if (autoTrans && !showOriginal && !cachedQuoteTrans.isNullOrBlank()) {
                    cachedQuoteTrans
                } else {
                    quote.text
                }
                b.tvQuoteBody.text = quoteDisplay
                b.tvQuoteBody.visibility = if (quoteDisplay.isNotBlank()) View.VISIBLE else View.GONE
                if (autoTrans && cachedQuoteTrans.isNullOrBlank() &&
                    quote.text.isNotBlank() && app.translator.needsTranslation(quote.text)
                ) {
                    if (requestedQuoteTranslations.add(quote.id)) {
                        onRequestTranslateQuote(item)
                    }
                }
                if (quote.authorAvatarUrl.isNotBlank() && b.ivQuoteAvatar.tag != quote.authorAvatarUrl) {
                    b.ivQuoteAvatar.tag = quote.authorAvatarUrl
                    Glide.with(ctx)
                        .load(quote.authorAvatarUrl)
                        .apply(QUOTE_AVATAR_OPTIONS)
                        .into(b.ivQuoteAvatar)
                }

                val qMedia = quote.media.firstOrNull()
                val qThumb = qMedia?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: quote.thumbnailUrl.orEmpty()
                if (qThumb.isNotBlank()) {
                    b.cardQuoteMedia.visibility = View.VISIBLE
                    if (b.ivQuoteMedia.tag != qThumb) {
                        b.ivQuoteMedia.tag = qThumb
                        Glide.with(ctx)
                            .load(qThumb)
                            .apply(WATERFALL_MEDIA_OPTIONS)
                            .into(b.ivQuoteMedia)
                    }
                    val qIsVideo = qMedia != null && (qMedia.type == MediaType.VIDEO || qMedia.type == MediaType.GIF)
                    b.ivQuotePlayBadge.visibility = if (qIsVideo) View.VISIBLE else View.GONE
                    val qPhotosCount = quote.media.count { it.type == MediaType.PHOTO }
                    when {
                        qMedia?.type == MediaType.GIF -> {
                            b.tvQuoteMediaBadge.visibility = View.VISIBLE
                            b.tvQuoteMediaBadge.text = "GIF"
                        }
                        qMedia?.type == MediaType.VIDEO && qMedia.durationMs > 0 -> {
                            b.tvQuoteMediaBadge.visibility = View.VISIBLE
                            b.tvQuoteMediaBadge.text = formatDuration(qMedia.durationMs)
                        }
                        qPhotosCount > 1 -> {
                            b.tvQuoteMediaBadge.visibility = View.VISIBLE
                            b.tvQuoteMediaBadge.text = "1/$qPhotosCount"
                        }
                        else -> b.tvQuoteMediaBadge.visibility = View.GONE
                    }
                } else {
                    b.cardQuoteMedia.visibility = View.GONE
                    b.ivQuoteMedia.tag = null
                    Glide.with(ctx).clear(b.ivQuoteMedia)
                }
            } else {
                b.cardQuote.visibility = View.GONE
                b.cardQuoteMedia.visibility = View.GONE
                b.ivQuoteMedia.tag = null
                Glide.with(ctx).clear(b.ivQuoteMedia)
            }
        }

        fun bindActions(item: TweetItem) {
            val ctx = b.root.context
            b.ivLike.setImageResource(if (item.liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
            b.tvLikeCount.text = formatCount(item.likeCount)
            b.tvLikeCount.visibility = if (item.likeCount > 0) View.VISIBLE else View.GONE
            b.tvLikeCount.setTextColor(
                ContextCompat.getColor(ctx, if (item.liked) R.color.heart else R.color.ink2)
            )

            b.tvReplyCount.text = formatCount(item.replyCount)
            b.tvReplyCount.visibility = if (item.replyCount > 0) View.VISIBLE else View.GONE

            if (item.retweetCount > 0) {
                b.layoutRepost.visibility = View.VISIBLE
                b.tvRepostCount.text = formatCount(item.retweetCount)
            } else {
                b.layoutRepost.visibility = View.GONE
            }

            b.ivBookmark.setImageResource(
                if (item.bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline
            )
        }

        fun recycleMedia() {
            val ctx = b.root.context
            b.ivMediaThumb.tag = null
            b.ivQuoteMedia.tag = null
            Glide.with(ctx).clear(b.ivMediaThumb)
            Glide.with(ctx).clear(b.ivQuoteMedia)
        }

        private fun canScrollFocusedDown(): Boolean {
            val rv = recyclerView ?: return false
            if (itemView.bottom > rv.height + 24) {
                rv.smoothScrollBy(0, (rv.height * 0.45f).toInt())
                return true
            }
            return false
        }

        private fun canScrollFocusedUp(): Boolean {
            val rv = recyclerView ?: return false
            if (itemView.top < -24) {
                rv.smoothScrollBy(0, -(rv.height * 0.45f).toInt())
                return true
            }
            return false
        }
    }

    private fun focusAdapterPosition(targetPos: Int): Boolean {
        val rv = recyclerView ?: return false
        if (targetPos !in 0 until itemCount) return false
        val holder = rv.findViewHolderForAdapterPosition(targetPos)
        return when (holder) {
            is WaterfallTweetVH -> {
                holder.itemView.requestFocus()
                true
            }
            is TweetVH -> {
                holder.itemView.findViewById<View>(R.id.layoutTweetRoot)?.requestFocus()
                true
            }
            is VideoHeaderVH -> {
                holder.itemView.findViewById<View>(R.id.layoutVideoHeaderContent)?.requestFocus()
                true
            }
            is ProfileHeaderVH -> {
                holder.focusActiveHeaderTab()
                true
            }
            is LoadMoreVH -> {
                holder.itemView.findViewById<View>(R.id.btnLoadMore)?.requestFocus()
                true
            }
            else -> {
                rv.scrollToPosition(targetPos)
                rv.post {
                    when (val h = rv.findViewHolderForAdapterPosition(targetPos)) {
                        is WaterfallTweetVH -> h.itemView.requestFocus()
                        is TweetVH -> h.itemView.findViewById<View>(R.id.layoutTweetRoot)?.requestFocus()
                        is VideoHeaderVH -> h.itemView.findViewById<View>(R.id.layoutVideoHeaderContent)?.requestFocus()
                        is ProfileHeaderVH -> h.focusActiveHeaderTab()
                        is LoadMoreVH -> h.itemView.findViewById<View>(R.id.btnLoadMore)?.requestFocus()
                    }
                }
                true
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_PROFILE_HEADER = 0
        private const val VIEW_TYPE_TWEET = 1
        private const val VIEW_TYPE_VIDEO_HEADER = 2
        private const val VIEW_TYPE_LOAD_MORE = 3

        private const val PAYLOAD_PROFILE_HEADER = "profile_header"
        private const val PAYLOAD_VIDEO_HEADER = "video_header"
        private const val PAYLOAD_LOAD_MORE = "load_more"
        private const val PAYLOAD_TEXT = "text"
        private const val PAYLOAD_ACTIONS = "actions"

        private val AVATAR_OPTIONS: RequestOptions = ProxyGlideRegistrar.lowMemOptions
            .clone()
            .transform(CircleCrop())
            .override(80, 80)
            .dontAnimate()
            .placeholder(R.drawable.bg_avatar_placeholder)
            .error(R.drawable.bg_avatar_placeholder)

        private val REPLY_AVATAR_OPTIONS: RequestOptions = ProxyGlideRegistrar.lowMemOptions
            .clone()
            .transform(CircleCrop())
            .override(68, 68)
            .dontAnimate()

        private val QUOTE_AVATAR_OPTIONS: RequestOptions = ProxyGlideRegistrar.lowMemOptions
            .clone()
            .transform(CircleCrop())
            .override(40, 40)
            .dontAnimate()

        private val WATERFALL_MEDIA_OPTIONS: RequestOptions = ProxyGlideRegistrar.lowMemOptions
            .clone()
            .override(420, 236)
            .centerCrop()
            .dontAnimate()

        private val DETAIL_MEDIA_OPTIONS: RequestOptions = ProxyGlideRegistrar.lowMemOptions
            .clone()
            .override(640, 360)
            .centerCrop()
            .dontAnimate()

        fun formatCount(n: Int): String = when {
            n <= 0 -> ""
            n >= 10_000 -> String.format("%.1fw", n / 10_000f)
            n >= 1_000 -> String.format("%.1fk", n / 1_000f)
            else -> n.toString()
        }

        fun formatCountLong(n: Long): String = when {
            n <= 0L -> ""
            n >= 10_000L -> String.format("%.1f万", n / 10_000.0)
            else -> n.toString()
        }

        fun formatExactTimestamp(ms: Long): String = try {
            SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA).format(Date(ms))
        } catch (_: Exception) {
            ""
        }

        fun formatDuration(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val m = totalSec / 60
            val s = totalSec % 60
            return String.format("%d:%02d", m, s)
        }
    }
}
