package com.xlinetv.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.FeedTab
import com.xlinetv.app.data.TweetItem
import com.xlinetv.app.databinding.FragmentFeedBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class FeedFragment : Fragment() {

    private var _b: FragmentFeedBinding? = null
    private val b get() = _b!!

    private lateinit var tab: FeedTab
    private lateinit var adapter: TweetAdapter

    private var bottomCursor: String? = null
    private var isLoading = false
    private var feedJob: Job? = null
    private var consecutiveEmptyAppends = 0
    private var lastFocusedFeedPos = 0

    private val syncLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        @Suppress("UNCHECKED_CAST", "DEPRECATION")
        val updated = result.data?.getSerializableExtra(EXTRA_UPDATED_TWEETS) as? ArrayList<TweetItem>
            ?: return@registerForActivityResult
        updated.forEach { u ->
            adapter.updateById(u.id) { old ->
                old.copy(liked = u.liked, likeCount = u.likeCount, bookmarked = u.bookmarked)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tabName = arguments?.getString(ARG_TAB) ?: FeedTab.FOR_YOU.name
        tab = FeedTab.valueOf(tabName)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentFeedBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        b.tvHeaderTitle.text = when (tab) {
            FeedTab.FOR_YOU -> getString(R.string.tab_for_you)
            FeedTab.FOLLOWING -> getString(R.string.tab_following)
            FeedTab.BOOKMARKS -> getString(R.string.tab_bookmarks)
            else -> getString(R.string.tab_for_you)
        }

        b.btnRefresh.setOnClickListener { refreshAndScrollToTop() }
        b.btnRefresh.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && _b != null) {
                b.headerBar.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        }
        b.btnRefresh.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val targetHolder = b.rvFeed.findViewHolderForAdapterPosition(lastFocusedFeedPos)
                        ?: b.rvFeed.findViewHolderForAdapterPosition(0)
                    targetHolder?.itemView?.findViewById<View>(R.id.layoutTweetRoot)?.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT -> true
                else -> false
            }
        }

        b.rvFeed.onReachTopUp = { focusRefreshButton() }

        adapter = TweetAdapter(
            isWaterfallMode = true,
            onOpenTweet = { tweet, _ -> openTweet(tweet) },
            onOpenReplies = { tweet -> openDetail(tweet) },
            onToggleLike = { tweet, pos -> toggleLike(tweet, pos) },
            onToggleBookmark = { tweet, pos -> toggleBookmark(tweet, pos) },
            onFocusRail = { (activity as? MainActivity)?.focusActiveRailItem() },
            onFocusHeaderRefresh = { focusRefreshButton() },
            onRequestTranslate = { tweet -> requestAutoTranslate(tweet) },
            onRequestTranslateQuote = { tweet -> requestAutoTranslateQuote(tweet) },
            onLongPressTranslate = { tweet -> handleLongPressTranslate(tweet) },
            onLoadMore = { loadFeed(append = true) },
            onItemFocused = { pos ->
                lastFocusedFeedPos = pos
                if (!isLoading && bottomCursor != null && pos >= adapter.currentItems().size - 4) {
                    loadFeed(append = true)
                }
            }
        )

        b.rvFeed.layoutManager = TvStaggeredGridLayoutManager(requireContext(), 2)
        b.rvFeed.adapter = adapter
        b.rvFeed.itemAnimator = null
        b.rvFeed.setItemViewCacheSize(4)

        b.btnStateAction.setOnClickListener {
            if (!XLineApp.instance.prefs.isLoggedIn) {
                (activity as? MainActivity)?.openLoginScreen()
            } else {
                loadFeed(append = false)
            }
        }

        loadFeed(append = false)
    }

    private fun focusRefreshButton(): View {
        b.headerBar.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        b.btnRefresh.requestFocus()
        return b.btnRefresh
    }

    fun refreshAndScrollToTop() {
        if (_b == null) return
        b.rvFeed.stopScroll()
        b.rvFeed.scrollToPosition(0)
        Toast.makeText(requireContext(), "正在刷新...", Toast.LENGTH_SHORT).show()
        loadFeed(append = false)
    }

    private fun loadFeed(append: Boolean) {
        val app = XLineApp.instance
        if (!app.prefs.isLoggedIn) {
            showState(getString(R.string.status_need_login), getString(R.string.action_login_qr))
            return
        }
        if (append && (isLoading || bottomCursor.isNullOrBlank())) return
        if (!append) {
            feedJob?.cancel()
            bottomCursor = null
            consecutiveEmptyAppends = 0
            b.layoutState.visibility = View.GONE
            b.progressCenter.visibility = View.VISIBLE
            adapter.setLoadMoreState(hasMore = false, loading = false)
        } else {
            adapter.setLoadMoreState(hasMore = true, loading = true)
        }
        isLoading = true

        val usedCursor = if (append) bottomCursor else null
        val seenIds = if (append) adapter.currentItems().map { it.id } else emptyList()
        feedJob = viewLifecycleOwner.lifecycleScope.launch {
            val res = app.api.fetchTimeline(tab, usedCursor, seenIds)
            if (_b == null) return@launch
            isLoading = false
            b.progressCenter.visibility = View.GONE

            res.onSuccess { page ->
                bottomCursor = page.bottomCursor
                val hasMore = !bottomCursor.isNullOrBlank()
                if (append) {
                    val added = adapter.appendItems(page.items)
                    if (added == 0 && hasMore && bottomCursor != usedCursor && consecutiveEmptyAppends < 2) {
                        consecutiveEmptyAppends++
                        loadFeed(append = true)
                    } else {
                        consecutiveEmptyAppends = 0
                        adapter.setLoadMoreState(hasMore = hasMore, loading = false)
                    }
                } else {
                    adapter.submitList(page.items)
                    adapter.setLoadMoreState(hasMore = hasMore && page.items.isNotEmpty(), loading = false)
                    if (page.items.isEmpty()) {
                        showState(getString(R.string.status_empty), getString(R.string.action_refresh))
                    } else {
                        b.layoutState.visibility = View.GONE
                        b.rvFeed.scrollToPosition(0)
                        b.rvFeed.post {
                            b.rvFeed.findViewHolderForAdapterPosition(0)?.itemView
                                ?.findViewById<View>(R.id.layoutTweetRoot)?.requestFocus()
                        }
                    }
                }
            }.onFailure { err ->
                adapter.setLoadMoreState(hasMore = !bottomCursor.isNullOrBlank(), loading = false)
                val msg = err.message ?: "加载失败"
                if (adapter.currentItems().isEmpty()) {
                    showState(msg, getString(R.string.action_retry))
                } else {
                    Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showState(title: String, buttonText: String) {
        b.layoutState.visibility = View.VISIBLE
        b.tvStateTitle.text = title
        b.btnStateAction.text = buttonText
        b.btnStateAction.requestFocus()
    }

    private fun openTweet(tweet: TweetItem) {
        when {
            tweet.primaryVideo != null -> {
                val videoQueue = if (tab == FeedTab.BOOKMARKS) {
                    arrayListOf(tweet)
                } else {
                    ArrayList(adapter.currentItems().filter { it.primaryVideo != null })
                }
                val startIdx = videoQueue.indexOfFirst { it.id == tweet.id }.coerceAtLeast(0)
                val intent = Intent(requireContext(), ShortVideoActivity::class.java).apply {
                    putExtra(ShortVideoActivity.EXTRA_VIDEOS, videoQueue)
                    putExtra(ShortVideoActivity.EXTRA_START_INDEX, startIdx)
                    putExtra(ShortVideoActivity.EXTRA_CURSOR, if (tab == FeedTab.BOOKMARKS) null else bottomCursor)
                }
                syncLauncher.launch(intent)
            }
            else -> openDetail(tweet)
        }
    }

    private fun openDetail(tweet: TweetItem) {
        val intent = Intent(requireContext(), DetailActivity::class.java).apply {
            putExtra(DetailActivity.EXTRA_TWEET, tweet)
        }
        syncLauncher.launch(intent)
    }

    private fun requestAutoTranslate(tweet: TweetItem) {
        val app = XLineApp.instance
        if (!app.prefs.autoTranslate || !tweet.translatedText.isNullOrBlank()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val zh = app.translator.translateToZh(tweet.id, tweet.text)
            if (_b != null && !zh.isNullOrBlank()) {
                adapter.updateTranslationById(tweet.id, zh)
            }
        }
    }

    private fun requestAutoTranslateQuote(tweet: TweetItem) {
        val quote = tweet.quoted ?: return
        val app = XLineApp.instance
        if (!app.prefs.autoTranslate || !quote.translatedText.isNullOrBlank()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val zh = app.translator.translateToZh("q_${quote.id}", quote.text)
            if (_b != null && !zh.isNullOrBlank()) {
                adapter.updateQuoteTranslationById(tweet.id, zh)
            }
        }
    }

    private fun handleLongPressTranslate(tweet: TweetItem) {
        val app = XLineApp.instance
        val cached = tweet.translatedText ?: app.translator.cached(tweet.id)
        if (!cached.isNullOrBlank()) {
            val nowOriginal = adapter.toggleOriginalById(tweet.id)
            Toast.makeText(requireContext(), if (nowOriginal) "已显示原文" else "已显示译文", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(requireContext(), "正在翻译...", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val zh = app.translator.translateToZh(tweet.id, tweet.text, force = true)
            if (_b == null) return@launch
            if (!zh.isNullOrBlank()) {
                adapter.updateTranslationById(tweet.id, zh, forceShowTranslated = true)
            } else {
                Toast.makeText(requireContext(), "无需翻译或翻译失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleLike(tweet: TweetItem, position: Int) {
        val nextLiked = !tweet.liked
        val nextCount = (tweet.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        adapter.updateItem(position, tweet.copy(liked = nextLiked, likeCount = nextCount))

        viewLifecycleOwner.lifecycleScope.launch {
            val res = XLineApp.instance.api.setLiked(tweet.id, nextLiked)
            if (res.isFailure && _b != null) {
                adapter.updateItem(position, tweet)
                Toast.makeText(requireContext(), res.exceptionOrNull()?.message ?: "操作失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleBookmark(tweet: TweetItem, position: Int) {
        val nextBookmarked = !tweet.bookmarked
        adapter.updateItem(position, tweet.copy(bookmarked = nextBookmarked))

        viewLifecycleOwner.lifecycleScope.launch {
            val res = XLineApp.instance.api.setBookmarked(tweet.id, nextBookmarked)
            if (res.isFailure && _b != null) {
                adapter.updateItem(position, tweet)
                Toast.makeText(requireContext(), res.exceptionOrNull()?.message ?: "操作失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }

    companion object {
        private const val ARG_TAB = "tab"
        const val EXTRA_UPDATED_TWEETS = "updated_tweets"

        fun newInstance(tab: FeedTab): FeedFragment = FeedFragment().apply {
            arguments = Bundle().apply { putString(ARG_TAB, tab.name) }
        }
    }
}
