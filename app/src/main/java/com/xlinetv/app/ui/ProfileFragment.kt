package com.xlinetv.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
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
import com.xlinetv.app.data.ProfileTab
import com.xlinetv.app.data.TweetItem
import com.xlinetv.app.data.UserProfile
import com.xlinetv.app.databinding.FragmentProfileBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Unified Profile Fragment for both the logged-in viewer and any other X user.
 * Unified 4 tabs (with left Material Rounded icons):
 * 帖子 | 回复 | 转贴 | 视频 ⇄ 图片 (clicking active Media tab toggles Videos / Photos!)
 */
class ProfileFragment : Fragment() {

    private var _b: FragmentProfileBinding? = null
    private val b get() = _b!!

    private lateinit var adapter: TweetAdapter
    private var targetStub: UserProfile? = null
    private var profile: UserProfile? = null
    private var currentTab: ProfileTab = ProfileTab.POSTS
    private var lastMediaSubTab: ProfileTab = ProfileTab.MEDIA_VIDEOS
    private var bottomCursor: String? = null
    private var isLoading = false
    private var initialFocusDone = false
    private var feedJob: Job? = null

    private val isOwnProfile: Boolean
        get() = targetStub == null

    private val syncLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        @Suppress("UNCHECKED_CAST", "DEPRECATION")
        val updated = result.data?.getSerializableExtra(FeedFragment.EXTRA_UPDATED_TWEETS) as? ArrayList<TweetItem>
            ?: return@registerForActivityResult
        updated.forEach { u ->
            adapter.updateById(u.id) { old ->
                old.copy(liked = u.liked, likeCount = u.likeCount, bookmarked = u.bookmarked)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        targetStub = arguments?.getSerializable(ARG_USER_STUB) as? UserProfile
        profile = targetStub
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentProfileBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = TweetAdapter(
            hasProfileHeader = true,
            isOwnProfile = isOwnProfile,
            isWaterfallMode = true,
            onOpenTweet = { tweet, _ -> openTweet(tweet) },
            onOpenReplies = { tweet -> openDetail(tweet) },
            onToggleLike = { tweet, pos -> toggleLike(tweet, pos) },
            onToggleBookmark = { tweet, pos -> toggleBookmark(tweet, pos) },
            onFocusRail = {
                if (isOwnProfile) {
                    (activity as? MainActivity)?.focusActiveRailItem()
                }
            },
            onRequestTranslate = { tweet -> requestAutoTranslate(tweet) },
            onRequestTranslateQuote = { tweet -> requestAutoTranslateQuote(tweet) },
            onLongPressTranslate = { tweet -> handleLongPressTranslate(tweet) },
            onLoadMore = { loadProfileFeed(append = true) },
            onProfileOpenSettings = {
                (activity as? MainActivity)?.selectTab(FeedTab.SETTINGS, focusContent = true)
            },
            onProfileToggleFollow = { toggleFollowProfile() },
            onProfileFocusBack = {
                (activity as? ProfileActivity)?.focusBackButton()
            },
            onProfileSelectTab = { nextTab ->
                if (currentTab != nextTab) {
                    currentTab = nextTab
                    if (nextTab == ProfileTab.MEDIA_VIDEOS || nextTab == ProfileTab.MEDIA_PHOTOS) {
                        lastMediaSubTab = nextTab
                    }
                    adapter.setProfileHeader(profile, currentTab, lastMediaSubTab)
                    loadProfileFeed(append = false)
                }
            },
            onItemFocused = { pos ->
                if (!isLoading && bottomCursor != null && pos >= adapter.currentItems().size - 4) {
                    loadProfileFeed(append = true)
                }
            }
        )

        adapter.setProfileHeader(profile, currentTab, lastMediaSubTab)

        b.rvProfileFeed.layoutManager = TvStaggeredGridLayoutManager(requireContext(), 2)
        b.rvProfileFeed.adapter = adapter
        b.rvProfileFeed.itemAnimator = null
        b.rvProfileFeed.setItemViewCacheSize(4)
        b.rvProfileFeed.onReachTopUp = {
            if (!isOwnProfile) {
                (activity as? ProfileActivity)?.focusBackButton()
            }
            null
        }

        // Only show author name in ProfileActivity top bar once the user scrolls down past the top header!
        if (!isOwnProfile) {
            b.rvProfileFeed.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                    val scrolledAway = !b.rvProfileFeed.isAtVeryTop()
                    (activity as? ProfileActivity)?.setHeaderTitleVisible(scrolledAway)
                }
            })
        }

        b.rvProfileFeed.addOnChildAttachStateChangeListener(
            object : androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(child: View) {
                    if (initialFocusDone) return
                    val tabPosts = child.findViewById<View>(R.id.tabProfilePosts) ?: return
                    initialFocusDone = true
                    tabPosts.post { if (_b != null) tabPosts.requestFocus() }
                }
                override fun onChildViewDetachedFromWindow(child: View) = Unit
            }
        )

        loadProfileHeaderAndFeed()
    }

    private fun toggleFollowProfile() {
        val current = profile ?: return
        if (isOwnProfile) return
        val nextFollowing = !current.isFollowing
        val nextFollowers = (current.followersCount + if (nextFollowing) 1 else -1).coerceAtLeast(0)
        val updated = current.copy(isFollowing = nextFollowing, followersCount = nextFollowers)
        profile = updated
        adapter.setProfileHeader(updated, currentTab, lastMediaSubTab)

        viewLifecycleOwner.lifecycleScope.launch {
            val res = XLineApp.instance.api.setFollowing(
                screenName = current.handle,
                userId = current.restId,
                follow = nextFollowing
            )
            if (_b == null) return@launch
            if (res.isSuccess) {
                Toast.makeText(
                    requireContext(),
                    if (nextFollowing) "已关注 @${current.handle}" else "已取消关注 @${current.handle}",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                profile = current
                adapter.setProfileHeader(current, currentTab, lastMediaSubTab)
                Toast.makeText(
                    requireContext(),
                    res.exceptionOrNull()?.message ?: "操作失败",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun focusActiveTab() {
        if (_b == null) return
        val holder = b.rvProfileFeed.findViewHolderForAdapterPosition(0) as? TweetAdapter.ProfileHeaderVH
        if (holder != null) {
            holder.focusActiveHeaderTab()
        } else {
            b.rvProfileFeed.scrollToPosition(0)
            b.rvProfileFeed.post {
                (b.rvProfileFeed.findViewHolderForAdapterPosition(0) as? TweetAdapter.ProfileHeaderVH)
                    ?.focusActiveHeaderTab()
            }
        }
    }

    private fun loadProfileHeaderAndFeed() {
        b.progressProfile.visibility = View.VISIBLE
        b.tvProfileEmpty.visibility = View.GONE

        val stub = targetStub
        if (stub != null) {
            // Load posts immediately using stub handle while enriching full bio/counts in parallel!
            loadProfileFeed(append = false)
            viewLifecycleOwner.lifecycleScope.launch {
                val res = XLineApp.instance.api.fetchUserProfileByHandle(stub.handle)
                if (_b == null) return@launch
                res.onSuccess { full ->
                    profile = full
                    adapter.setProfileHeader(full, currentTab, lastMediaSubTab)
                    (activity as? ProfileActivity)?.updateHeaderTitle(full.name)
                }
            }
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val res = XLineApp.instance.api.fetchViewerProfile(forceRefresh = false)
            if (_b == null) return@launch
            res.onSuccess { user ->
                profile = user
                adapter.setProfileHeader(user, currentTab, lastMediaSubTab)
                (activity as? MainActivity)?.refreshSidebarAccount(user)
                loadProfileFeed(append = false)
            }.onFailure { err ->
                b.progressProfile.visibility = View.GONE
                b.tvProfileEmpty.visibility = View.VISIBLE
                b.tvProfileEmpty.text = err.message ?: "无法加载个人资料"
            }
        }
    }

    fun refreshAndScrollToTop() {
        if (_b == null) return
        b.rvProfileFeed.stopScroll()
        b.rvProfileFeed.scrollToPosition(0)
        Toast.makeText(requireContext(), "正在刷新...", Toast.LENGTH_SHORT).show()
        if (profile == null) {
            loadProfileHeaderAndFeed()
        } else {
            loadProfileFeed(append = false)
            b.rvProfileFeed.post { focusActiveTab() }
        }
    }

    private fun loadProfileFeed(append: Boolean) {
        val handle = profile?.handle?.takeIf { it.isNotBlank() } ?: return
        if (append && (isLoading || bottomCursor.isNullOrBlank())) return
        if (!append) {
            feedJob?.cancel()
            bottomCursor = null
            b.progressProfile.visibility = View.VISIBLE
            b.tvProfileEmpty.visibility = View.GONE
            adapter.setLoadMoreState(hasMore = false, loading = false, showFooter = false)
        } else {
            adapter.setLoadMoreState(hasMore = true, loading = true)
        }
        isLoading = true
        val targetTab = currentTab

        feedJob = viewLifecycleOwner.lifecycleScope.launch {
            val res = XLineApp.instance.api.fetchUserTabTimeline(
                screenName = handle,
                tab = targetTab,
                cursor = if (append) bottomCursor else null
            )
            if (_b == null || targetTab != currentTab) return@launch
            isLoading = false
            b.progressProfile.visibility = View.GONE

            res.onSuccess { page ->
                bottomCursor = page.bottomCursor
                val hasMore = !bottomCursor.isNullOrBlank()
                if (append) {
                    val added = adapter.appendItems(page.items)
                    val stillHasMore = hasMore && added > 0
                    if (!stillHasMore) bottomCursor = null
                    adapter.setLoadMoreState(hasMore = stillHasMore, loading = false)
                } else {
                    adapter.submitList(page.items)
                    adapter.setLoadMoreState(hasMore = hasMore, loading = false, showFooter = page.items.isNotEmpty())
                    b.tvProfileEmpty.visibility = if (page.items.isEmpty()) View.VISIBLE else View.GONE
                    b.tvProfileEmpty.text = getString(R.string.status_empty)
                }
            }.onFailure { err ->
                adapter.setLoadMoreState(hasMore = !bottomCursor.isNullOrBlank(), loading = false)
                if (adapter.currentItems().isEmpty()) {
                    b.tvProfileEmpty.visibility = View.VISIBLE
                    b.tvProfileEmpty.text = err.message ?: "加载失败"
                } else {
                    Toast.makeText(requireContext(), err.message ?: "加载失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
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

    private fun openTweet(tweet: TweetItem) {
        when {
            tweet.primaryVideo != null -> {
                val videoQueue = ArrayList(adapter.currentItems().filter { it.primaryVideo != null })
                val finalQueue = if (videoQueue.isNotEmpty()) videoQueue else arrayListOf(tweet)
                val startIdx = finalQueue.indexOfFirst { it.id == tweet.id }.coerceAtLeast(0)
                val intent = Intent(requireContext(), ShortVideoActivity::class.java).apply {
                    putExtra(ShortVideoActivity.EXTRA_VIDEOS, finalQueue)
                    putExtra(ShortVideoActivity.EXTRA_START_INDEX, startIdx)
                }
                syncLauncher.launch(intent)
            }
            else -> openDetail(tweet)
        }
    }

    private fun openDetail(tweet: TweetItem) {
        syncLauncher.launch(
            Intent(requireContext(), DetailActivity::class.java).putExtra(DetailActivity.EXTRA_TWEET, tweet)
        )
    }

    private fun toggleLike(tweet: TweetItem, pos: Int) {
        val nextLiked = !tweet.liked
        val nextCount = (tweet.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        adapter.updateItem(pos, tweet.copy(liked = nextLiked, likeCount = nextCount))
        viewLifecycleOwner.lifecycleScope.launch {
            if (XLineApp.instance.api.setLiked(tweet.id, nextLiked).isFailure && _b != null) {
                adapter.updateItem(pos, tweet)
            }
        }
    }

    private fun toggleBookmark(tweet: TweetItem, pos: Int) {
        val nextBookmarked = !tweet.bookmarked
        adapter.updateItem(pos, tweet.copy(bookmarked = nextBookmarked))
        viewLifecycleOwner.lifecycleScope.launch {
            if (XLineApp.instance.api.setBookmarked(tweet.id, nextBookmarked).isFailure && _b != null) {
                adapter.updateItem(pos, tweet)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }

    companion object {
        private const val ARG_USER_STUB = "user_stub"

        fun newInstance(userStub: UserProfile? = null): ProfileFragment = ProfileFragment().apply {
            if (userStub != null) {
                arguments = Bundle().apply { putSerializable(ARG_USER_STUB, userStub) }
            }
        }
    }
}
