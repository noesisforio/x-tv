package com.xlinetv.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.LanSearchServer
import com.xlinetv.app.data.SearchProduct
import com.xlinetv.app.data.TweetItem
import com.xlinetv.app.databinding.FragmentSearchBinding
import com.xlinetv.app.databinding.ItemRecentSearchBinding
import com.xlinetv.app.media.QrCodeUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TV-native Search screen:
 * - Clean search input bar at top
 * - Zero trending/hot searches: only a persistent "最近搜索" list below
 * - 2-column waterfall search results with Top / Latest / Media tabs + pagination
 */
class SearchFragment : Fragment() {

    private var _b: FragmentSearchBinding? = null
    private val b get() = _b!!

    private lateinit var resultsAdapter: TweetAdapter
    private lateinit var recentAdapter: RecentSearchAdapter

    private var activeQuery: String = ""
    private var currentProduct: SearchProduct = SearchProduct.TOP
    private var showingResults: Boolean = false
    private var bottomCursor: String? = null
    private var isLoading: Boolean = false
    private var searchJob: Job? = null
    private var lanSearchServer: LanSearchServer? = null
    private var lastFocusedResultPos: Int = 0

    private val syncLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        @Suppress("UNCHECKED_CAST", "DEPRECATION")
        val updated = result.data?.getSerializableExtra(FeedFragment.EXTRA_UPDATED_TWEETS) as? ArrayList<TweetItem>
            ?: return@registerForActivityResult
        updated.forEach { u ->
            resultsAdapter.updateById(u.id) { old ->
                old.copy(liked = u.liked, likeCount = u.likeCount, bookmarked = u.bookmarked)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentSearchBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupRecentList()
        setupResultsList()
        setupSearchBar()
        setupSearchTabs()

        refreshRecentList()
        updateTabStyles()
        startQrSearchServer()
        b.etSearchQuery.post { if (_b != null) b.etSearchQuery.requestFocus() }
    }

    private fun startQrSearchServer() {
        val server = LanSearchServer(
            recentProvider = { XLineApp.instance.prefs.getRecentSearches() },
            onQueryReceived = { query ->
                if (_b == null) return@LanSearchServer
                b.etSearchQuery.setText(query)
                b.etSearchQuery.setSelection(query.length)
                hideKeyboard()
                executeSearch(query, currentProduct)
            }
        )
        lanSearchServer = server
        viewLifecycleOwner.lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) { server.start(viewLifecycleOwner.lifecycleScope) }
            val qrBmp = withContext(Dispatchers.Default) { QrCodeUtil.generate(url, 320) }
            if (_b == null) return@launch
            b.tvSearchQrUrl.text = url
            if (qrBmp != null) b.ivSearchQr.setImageBitmap(qrBmp)
        }
    }

    private fun setupSearchBar() {
        b.etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (_b == null) return
                val hasText = !s.isNullOrBlank()
                b.btnClearQuery.visibility = if (hasText) View.VISIBLE else View.GONE
            }
        })

        b.etSearchQuery.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                submitCurrentQuery()
                true
            } else false
        }

        b.etSearchQuery.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    val sel = b.etSearchQuery.selectionStart
                    if (sel <= 0 || b.etSearchQuery.text.isNullOrEmpty()) {
                        hideKeyboard()
                        (activity as? MainActivity)?.focusActiveRailItem()
                        true
                    } else false
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val textLen = b.etSearchQuery.text?.length ?: 0
                    val sel = b.etSearchQuery.selectionEnd
                    if (sel >= textLen) {
                        hideKeyboard()
                        if (b.btnClearQuery.visibility == View.VISIBLE) b.btnClearQuery.requestFocus()
                        else b.btnDoSearch.requestFocus()
                        true
                    } else false
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    hideKeyboard()
                    focusBelowSearchBar()
                    true
                }
                else -> false
            }
        }

        b.btnClearQuery.setOnClickListener {
            b.etSearchQuery.setText("")
            showRecentPanel()
            b.etSearchQuery.requestFocus()
        }
        b.btnClearQuery.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { b.etSearchQuery.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { b.btnDoSearch.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { focusBelowSearchBar(); true }
                else -> false
            }
        }

        b.btnDoSearch.setOnClickListener { submitCurrentQuery() }
        b.btnDoSearch.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (b.btnClearQuery.visibility == View.VISIBLE) b.btnClearQuery.requestFocus()
                    else b.etSearchQuery.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> { focusBelowSearchBar(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                else -> false
            }
        }
    }

    private fun setupRecentList() {
        recentAdapter = RecentSearchAdapter(
            onSelect = { query ->
                b.etSearchQuery.setText(query)
                b.etSearchQuery.setSelection(query.length)
                executeSearch(query, currentProduct)
            },
            onRemove = { query ->
                XLineApp.instance.prefs.removeRecentSearch(query)
                refreshRecentList()
                Toast.makeText(requireContext(), "已删除搜索记录", Toast.LENGTH_SHORT).show()
            },
            onFocusRail = { (activity as? MainActivity)?.focusActiveRailItem() },
            onFocusTop = { b.etSearchQuery.requestFocus() },
            onFocusClear = {
                if (b.btnClearHistory.visibility == View.VISIBLE) b.btnClearHistory.requestFocus()
            }
        )
        b.rvRecentSearches.layoutManager = LinearLayoutManager(requireContext())
        b.rvRecentSearches.adapter = recentAdapter
        b.rvRecentSearches.itemAnimator = null

        b.btnClearHistory.setOnClickListener {
            XLineApp.instance.prefs.clearRecentSearches()
            refreshRecentList()
            b.etSearchQuery.requestFocus()
        }
        b.btnClearHistory.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { b.btnDoSearch.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (recentAdapter.itemCount > 0) {
                        b.rvRecentSearches.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                    } else {
                        (activity as? MainActivity)?.focusActiveRailItem()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (recentAdapter.itemCount > 0) {
                        b.rvRecentSearches.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun setupSearchTabs() {
        b.tabSearchTop.setOnClickListener { switchProduct(SearchProduct.TOP) }
        b.tabSearchLatest.setOnClickListener { switchProduct(SearchProduct.LATEST) }
        b.tabSearchMedia.setOnClickListener { switchProduct(SearchProduct.MEDIA) }

        b.tabSearchTop.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { (activity as? MainActivity)?.focusActiveRailItem(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { b.tabSearchLatest.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { b.etSearchQuery.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { focusSearchResults(); true }
                else -> false
            }
        }
        b.tabSearchLatest.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { b.tabSearchTop.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { b.tabSearchMedia.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_UP -> { b.etSearchQuery.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { focusSearchResults(); true }
                else -> false
            }
        }
        b.tabSearchMedia.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { b.tabSearchLatest.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_UP -> { b.btnDoSearch.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { focusSearchResults(); true }
                else -> false
            }
        }
    }

    private fun setTopControlsLocked(locked: Boolean) {
        if (_b == null) return
        val mode = if (locked) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (b.searchTopBar.descendantFocusability != mode) b.searchTopBar.descendantFocusability = mode
        if (b.searchTabBar.descendantFocusability != mode) b.searchTabBar.descendantFocusability = mode
    }

    private fun setupResultsList() {
        resultsAdapter = TweetAdapter(
            isWaterfallMode = true,
            onOpenTweet = { tweet, _ -> openTweet(tweet) },
            onOpenReplies = { tweet -> openDetail(tweet) },
            onToggleLike = { tweet, pos -> toggleLike(tweet, pos) },
            onToggleBookmark = { tweet, pos -> toggleBookmark(tweet, pos) },
            onFocusRail = { (activity as? MainActivity)?.focusActiveRailItem() },
            onRequestTranslate = { tweet -> requestAutoTranslate(tweet) },
            onRequestTranslateQuote = { tweet -> requestAutoTranslateQuote(tweet) },
            onLongPressTranslate = { tweet -> handleSearchCardLongPress(tweet) },
            onLoadMore = { loadResults(append = true) },
            onItemFocused = { pos ->
                lastFocusedResultPos = pos
                setTopControlsLocked(true)
                if (!isLoading && bottomCursor != null && pos >= resultsAdapter.currentItems().size - 4) {
                    loadResults(append = true)
                }
            }
        )

        b.rvSearchResults.layoutManager = TvStaggeredGridLayoutManager(requireContext(), 2)
        b.rvSearchResults.adapter = resultsAdapter
        b.rvSearchResults.itemAnimator = null
        b.rvSearchResults.onReachTopUp = {
            setTopControlsLocked(false)
            val tab = activeTabView()
            tab.requestFocus()
            tab
        }
    }

    private fun submitCurrentQuery() {
        val q = b.etSearchQuery.text?.toString()?.trim().orEmpty()
        if (q.isBlank()) {
            showRecentPanel()
            return
        }
        hideKeyboard()
        executeSearch(q, currentProduct)
    }

    private fun executeSearch(query: String, product: SearchProduct) {
        activeQuery = query.trim()
        currentProduct = product
        XLineApp.instance.prefs.addRecentSearch(activeQuery)
        refreshRecentList()
        showingResults = true
        b.layoutRecentPanel.visibility = View.GONE
        b.layoutResultsPanel.visibility = View.VISIBLE
        updateTabStyles()
        loadResults(append = false)
    }

    private fun switchProduct(product: SearchProduct) {
        if (currentProduct == product && showingResults) return
        currentProduct = product
        updateTabStyles()
        if (activeQuery.isNotBlank()) {
            loadResults(append = false)
        }
    }

    private fun loadResults(append: Boolean) {
        if (activeQuery.isBlank()) return
        if (append && (isLoading || bottomCursor.isNullOrBlank())) return
        if (!append) {
            searchJob?.cancel()
            bottomCursor = null
            lastFocusedResultPos = 0
            setTopControlsLocked(false)
            b.tvSearchEmpty.visibility = View.GONE
            b.progressSearch.visibility = View.VISIBLE
            resultsAdapter.setLoadMoreState(hasMore = false, loading = false, showFooter = false)
        } else {
            resultsAdapter.setLoadMoreState(hasMore = true, loading = true)
        }
        isLoading = true
        val querySnap = activeQuery
        val productSnap = currentProduct
        val cursorSnap = if (append) bottomCursor else null

        searchJob = viewLifecycleOwner.lifecycleScope.launch {
            val res = XLineApp.instance.api.searchTweets(querySnap, productSnap, cursorSnap)
            if (_b == null || querySnap != activeQuery || productSnap != currentProduct) return@launch
            isLoading = false
            b.progressSearch.visibility = View.GONE

            res.onSuccess { page ->
                bottomCursor = page.bottomCursor
                val hasMore = !bottomCursor.isNullOrBlank()
                if (append) {
                    val added = resultsAdapter.appendItems(page.items)
                    val stillHasMore = hasMore && added > 0
                    if (!stillHasMore) bottomCursor = null
                    resultsAdapter.setLoadMoreState(hasMore = stillHasMore, loading = false)
                } else {
                    resultsAdapter.submitList(page.items)
                    resultsAdapter.setLoadMoreState(hasMore = hasMore, loading = false, showFooter = page.items.isNotEmpty())
                    b.tvSearchEmpty.visibility = if (page.items.isEmpty()) View.VISIBLE else View.GONE
                    b.tvSearchEmpty.text = "未找到相关内容"
                    if (page.items.isNotEmpty()) {
                        b.rvSearchResults.scrollToPosition(0)
                        b.rvSearchResults.post { if (_b != null) focusSearchResults(preferTop = true) }
                    } else {
                        setTopControlsLocked(false)
                    }
                }
            }.onFailure { err ->
                resultsAdapter.setLoadMoreState(hasMore = !bottomCursor.isNullOrBlank(), loading = false)
                val msg = err.message ?: "搜索失败"
                if (resultsAdapter.currentItems().isEmpty()) {
                    setTopControlsLocked(false)
                    b.tvSearchEmpty.visibility = View.VISIBLE
                    b.tvSearchEmpty.text = msg
                } else {
                    Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun refreshSearch() {
        if (_b == null || !showingResults || activeQuery.isBlank()) return
        b.rvSearchResults.stopScroll()
        b.rvSearchResults.scrollToPosition(0)
        setTopControlsLocked(false)
        activeTabView().requestFocus()
        Toast.makeText(requireContext(), "正在刷新...", Toast.LENGTH_SHORT).show()
        loadResults(append = false)
    }

    /** Returns true if Back returned from Results -> Recent Searches instead of exiting to rail. */
    fun handleBack(): Boolean {
        if (_b != null && showingResults) {
            showRecentPanel()
            b.etSearchQuery.requestFocus()
            return true
        }
        return false
    }

    private fun showRecentPanel() {
        showingResults = false
        setTopControlsLocked(false)
        searchJob?.cancel()
        isLoading = false
        b.progressSearch.visibility = View.GONE
        b.layoutResultsPanel.visibility = View.GONE
        b.layoutRecentPanel.visibility = View.VISIBLE
        refreshRecentList()
    }

    private fun refreshRecentList() {
        val list = XLineApp.instance.prefs.getRecentSearches()
        recentAdapter.submit(list)
        b.layoutRecentEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        b.btnClearHistory.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun focusBelowSearchBar() {
        setTopControlsLocked(false)
        if (showingResults) {
            activeTabView().requestFocus()
        } else if (recentAdapter.itemCount > 0) {
            b.rvRecentSearches.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
        }
    }

    private fun focusSearchResults(preferTop: Boolean = false) {
        if (resultsAdapter.currentItems().isEmpty()) return
        val targetView = (if (!preferTop) {
            b.rvSearchResults.findViewHolderForAdapterPosition(lastFocusedResultPos)?.itemView
        } else null)
            ?: b.rvSearchResults.findViewHolderForAdapterPosition(0)?.itemView
            ?: b.rvSearchResults.getChildAt(0)

        if (targetView != null) {
            val focusTarget = targetView.findViewById<View>(R.id.layoutTweetRoot) ?: targetView
            focusTarget.requestFocus()
        } else {
            b.rvSearchResults.scrollToPosition(0)
            b.rvSearchResults.post {
                if (_b == null) return@post
                val v = b.rvSearchResults.findViewHolderForAdapterPosition(0)?.itemView
                    ?: b.rvSearchResults.getChildAt(0)
                (v?.findViewById<View>(R.id.layoutTweetRoot) ?: v)?.requestFocus()
            }
        }
    }

    private fun activeTabView(): View = when (currentProduct) {
        SearchProduct.TOP -> b.tabSearchTop
        SearchProduct.LATEST -> b.tabSearchLatest
        SearchProduct.MEDIA -> b.tabSearchMedia
    }

    private fun updateTabStyles() {
        val ctx = context ?: return
        val active = ContextCompat.getColor(ctx, R.color.ink_pure)
        val muted = ContextCompat.getColor(ctx, R.color.ink2)

        fun applyTab(tv: android.widget.TextView, ind: View, selected: Boolean) {
            tv.setTextColor(if (selected) active else muted)
            tv.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            ind.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        }

        applyTab(b.tvSearchTop, b.indSearchTop, currentProduct == SearchProduct.TOP)
        applyTab(b.tvSearchLatest, b.indSearchLatest, currentProduct == SearchProduct.LATEST)
        applyTab(b.tvSearchMedia, b.indSearchMedia, currentProduct == SearchProduct.MEDIA)
    }

    private fun hideKeyboard() {
        val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(b.etSearchQuery.windowToken, 0)
    }

    private fun openTweet(tweet: TweetItem) {
        when {
            tweet.primaryVideo != null -> {
                val videoQueue = ArrayList(resultsAdapter.currentItems().filter { it.primaryVideo != null })
                val finalQueue = if (videoQueue.isNotEmpty()) videoQueue else arrayListOf(tweet)
                val startIdx = finalQueue.indexOfFirst { it.id == tweet.id }.coerceAtLeast(0)
                syncLauncher.launch(
                    Intent(requireContext(), ShortVideoActivity::class.java).apply {
                        putExtra(ShortVideoActivity.EXTRA_VIDEOS, finalQueue)
                        putExtra(ShortVideoActivity.EXTRA_START_INDEX, startIdx)
                    }
                )
            }
            else -> openDetail(tweet)
        }
    }

    private fun openDetail(tweet: TweetItem) {
        syncLauncher.launch(
            Intent(requireContext(), DetailActivity::class.java).putExtra(DetailActivity.EXTRA_TWEET, tweet)
        )
    }

    private fun requestAutoTranslate(tweet: TweetItem) {
        val app = XLineApp.instance
        if (!app.prefs.autoTranslate || !tweet.translatedText.isNullOrBlank()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val zh = app.translator.translateToZh(tweet.id, tweet.text)
            if (_b != null && !zh.isNullOrBlank()) resultsAdapter.updateTranslationById(tweet.id, zh)
        }
    }

    private fun requestAutoTranslateQuote(tweet: TweetItem) {
        val quote = tweet.quoted ?: return
        val app = XLineApp.instance
        if (!app.prefs.autoTranslate || !quote.translatedText.isNullOrBlank()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val zh = app.translator.translateToZh("q_${quote.id}", quote.text)
            if (_b != null && !zh.isNullOrBlank()) resultsAdapter.updateQuoteTranslationById(tweet.id, zh)
        }
    }

    private fun handleSearchCardLongPress(tweet: TweetItem) {
        val handleLabel = if (tweet.authorHandle.isNotBlank()) "@${tweet.authorHandle}" else tweet.authorName
        TweetMenuDialog.show(
            context = requireContext(),
            primaryIconRes = R.drawable.ic_menu_not_interested,
            primaryLabel = "该帖子没有帮助",
            headerLabel = handleLabel,
            primaryDesc = "从当前搜索结果中隐藏此条内容",
            onPrimaryClick = {
                resultsAdapter.removeItemById(tweet.id)
                Toast.makeText(requireContext(), "已标记该帖子没有帮助", Toast.LENGTH_SHORT).show()
            },
            onTranslateClick = { handleLongPressTranslate(tweet) }
        )
    }

    private fun handleLongPressTranslate(tweet: TweetItem) {
        val app = XLineApp.instance
        val cached = tweet.translatedText ?: app.translator.cached(tweet.id)
        if (!cached.isNullOrBlank()) {
            val nowOriginal = resultsAdapter.toggleOriginalById(tweet.id)
            Toast.makeText(requireContext(), if (nowOriginal) "已显示原文" else "已显示译文", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(requireContext(), "正在翻译...", Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val zh = app.translator.translateToZh(tweet.id, tweet.text, force = true)
            if (_b == null) return@launch
            if (!zh.isNullOrBlank()) {
                resultsAdapter.updateTranslationById(tweet.id, zh, forceShowTranslated = true)
            } else {
                Toast.makeText(requireContext(), "无需翻译或翻译失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleLike(tweet: TweetItem, position: Int) {
        val nextLiked = !tweet.liked
        val nextCount = (tweet.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        resultsAdapter.updateItem(position, tweet.copy(liked = nextLiked, likeCount = nextCount))
        viewLifecycleOwner.lifecycleScope.launch {
            if (XLineApp.instance.api.setLiked(tweet.id, nextLiked).isFailure && _b != null) {
                resultsAdapter.updateItem(position, tweet)
            }
        }
    }

    private fun toggleBookmark(tweet: TweetItem, position: Int) {
        val nextBookmarked = !tweet.bookmarked
        resultsAdapter.updateItem(position, tweet.copy(bookmarked = nextBookmarked))
        viewLifecycleOwner.lifecycleScope.launch {
            if (XLineApp.instance.api.setBookmarked(tweet.id, nextBookmarked).isFailure && _b != null) {
                resultsAdapter.updateItem(position, tweet)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        lanSearchServer?.stop()
        lanSearchServer = null
        searchJob?.cancel()
        _b = null
    }

    private class RecentSearchAdapter(
        private val onSelect: (String) -> Unit,
        private val onRemove: (String) -> Unit,
        private val onFocusRail: () -> Unit,
        private val onFocusTop: () -> Unit,
        private val onFocusClear: () -> Unit
    ) : RecyclerView.Adapter<RecentSearchAdapter.VH>() {

        private val queries = ArrayList<String>()

        fun submit(list: List<String>) {
            queries.clear()
            queries.addAll(list)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = queries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemRecentSearchBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(queries[position], position)
        }

        inner class VH(private val b: ItemRecentSearchBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(query: String, position: Int) {
                b.tvRecentQuery.text = query
                b.rowRecentSearch.setOnClickListener { onSelect(query) }
                b.rowRecentSearch.setOnLongClickListener {
                    onRemove(query)
                    true
                }
                b.rowRecentSearch.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> { onFocusRail(); true }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            if (position == 0) {
                                onFocusTop()
                                true
                            } else false
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { onFocusClear(); true }
                        KeyEvent.KEYCODE_DPAD_DOWN -> position >= queries.lastIndex
                        else -> false
                    }
                }
            }
        }
    }
}
