package com.xlinetv.app.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.FeedTab
import com.xlinetv.app.data.UserProfile
import com.xlinetv.app.databinding.ActivityMainBinding
import com.xlinetv.app.media.ProxyGlideRegistrar
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var currentTab: FeedTab = FeedTab.FOR_YOU

    private data class NavRow(
        val root: View,
        val icon: ImageView?,
        @DrawableRes val outlineRes: Int = 0,
        @DrawableRes val filledRes: Int = 0
    )

    private lateinit var navRows: Map<FeedTab, NavRow>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!XLineApp.instance.prefs.isLoggedIn) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        navRows = mapOf(
            FeedTab.FOR_YOU to NavRow(b.navForYou, b.ivNavHome, R.drawable.ic_nav_home, R.drawable.ic_nav_home_filled),
            FeedTab.FOLLOWING to NavRow(b.navFollowing, b.ivNavFollowing, R.drawable.ic_nav_following, R.drawable.ic_nav_following_filled),
            FeedTab.SEARCH to NavRow(b.navSearch, b.ivNavSearch, R.drawable.ic_nav_search, R.drawable.ic_nav_search_filled),
            FeedTab.BOOKMARKS to NavRow(b.navBookmarks, b.ivNavBookmarks, R.drawable.ic_nav_bookmark, R.drawable.ic_nav_bookmark_filled),
            FeedTab.PROFILE to NavRow(b.navProfile, null)
        )

        b.navForYou.setOnClickListener { selectTab(FeedTab.FOR_YOU, focusContent = true) }
        b.navFollowing.setOnClickListener { selectTab(FeedTab.FOLLOWING, focusContent = true) }
        b.navSearch.setOnClickListener { selectTab(FeedTab.SEARCH, focusContent = true) }
        b.navBookmarks.setOnClickListener { selectTab(FeedTab.BOOKMARKS, focusContent = true) }
        b.navProfile.setOnClickListener { selectTab(FeedTab.PROFILE, focusContent = true) }

        // Lock leftRail whenever focus lives inside feed/profile content so UP/DOWN can NEVER escape to left sidebar!
        b.root.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus != null &&
                currentTab != FeedTab.SETTINGS &&
                b.leftRail.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS &&
                isDescendantOf(newFocus, b.contentContainer)
            ) {
                b.leftRail.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        }

        selectTab(FeedTab.FOR_YOU, focusContent = false)
        b.navForYou.requestFocus()
        loadSidebarViewer()
    }

    private fun loadSidebarViewer() {
        lifecycleScope.launch {
            XLineApp.instance.api.fetchViewerProfile().onSuccess { user ->
                if (!isFinishing) refreshSidebarAccount(user)
            }
        }
    }

    fun refreshSidebarAccount(user: UserProfile) {
        if (user.avatarUrl.isNotBlank()) {
            Glide.with(this)
                .load(user.avatarUrl)
                .apply(ProxyGlideRegistrar.lowMemOptions)
                .transform(CircleCrop())
                .override(80, 80)
                .into(b.ivSidebarAvatar)
        }
    }

    fun selectTab(tab: FeedTab, focusContent: Boolean = false) {
        currentTab = tab
        updateRailState(tab)
        if (tab == FeedTab.SETTINGS) {
            b.leftRail.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        val fragment = when (tab) {
            FeedTab.SEARCH -> SearchFragment()
            FeedTab.PROFILE -> ProfileFragment()
            FeedTab.SETTINGS -> SettingsFragment()
            else -> FeedFragment.newInstance(tab)
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.contentContainer, fragment, tab.name)
            .commit()
    }

    fun focusActiveRailItem() {
        b.leftRail.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        val key = if (currentTab == FeedTab.SETTINGS) FeedTab.PROFILE else currentTab
        navRows[key]?.root?.requestFocus()
    }

    fun openLoginScreen() {
        val intent = Intent(this, LoginActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        startActivity(intent)
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            when (val active = supportFragmentManager.findFragmentById(R.id.contentContainer)) {
                is FeedFragment -> {
                    active.refreshAndScrollToTop()
                    return true
                }
                is ProfileFragment -> {
                    active.refreshAndScrollToTop()
                    return true
                }
                is SearchFragment -> {
                    active.refreshSearch()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val active = supportFragmentManager.findFragmentById(R.id.contentContainer)
        if (active is SearchFragment && active.handleBack()) {
            return
        }
        when {
            currentTab == FeedTab.SETTINGS -> {
                selectTab(FeedTab.PROFILE, focusContent = true)
            }
            currentFocus != null && isDescendantOf(currentFocus!!, b.contentContainer) -> {
                focusActiveRailItem()
            }
            currentTab != FeedTab.FOR_YOU -> {
                selectTab(FeedTab.FOR_YOU, focusContent = false)
                b.navForYou.requestFocus()
            }
            else -> super.onBackPressed()
        }
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var p = child.parent
        while (p is View) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }

    private fun updateRailState(active: FeedTab) {
        val activeKey = if (active == FeedTab.SETTINGS) FeedTab.PROFILE else active
        val pureWhite = ContextCompat.getColor(this, R.color.ink_pure)
        val mutedInk = ContextCompat.getColor(this, R.color.ink2)
        navRows.forEach { (tab, row) ->
            val selected = tab == activeKey
            row.root.isSelected = selected
            row.icon?.let { iv ->
                if (row.outlineRes != 0 && row.filledRes != 0) {
                    iv.setImageResource(if (selected) row.filledRes else row.outlineRes)
                }
                ImageViewCompat.setImageTintList(
                    iv,
                    ColorStateList.valueOf(if (selected) pureWhite else mutedInk)
                )
            }
        }
    }
}
