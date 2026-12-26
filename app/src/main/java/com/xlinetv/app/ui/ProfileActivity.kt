package com.xlinetv.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity
import com.xlinetv.app.R
import com.xlinetv.app.data.UserProfile
import com.xlinetv.app.databinding.ActivityProfileBinding

/**
 * Full-screen user profile screen launched when clicking any author's avatar
 * from ShortVideoActivity or DetailActivity.
 * Reuses the exact same unified ProfileFragment (帖子 / 回复 / 转贴 / 视频⇄图片).
 */
class ProfileActivity : AppCompatActivity() {

    private lateinit var b: ActivityProfileBinding
    private var headerTitleVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityProfileBinding.inflate(layoutInflater)
        setContentView(b.root)

        val handle = intent.getStringExtra(EXTRA_HANDLE).orEmpty().trimStart('@')
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { handle }
        val avatarUrl = intent.getStringExtra(EXTRA_AVATAR).orEmpty()
        val isVerified = intent.getBooleanExtra(EXTRA_VERIFIED, false)

        if (handle.isBlank()) {
            finish()
            return
        }

        b.tvProfileActivityTitle.text = name
        b.tvProfileActivityTitle.alpha = 0f
        b.btnProfileBack.setOnClickListener { finish() }
        b.btnProfileBack.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                (supportFragmentManager.findFragmentById(R.id.profileFragmentContainer) as? ProfileFragment)
                    ?.focusActiveTab()
                true
            } else {
                false
            }
        }

        if (savedInstanceState == null) {
            val stub = UserProfile(
                restId = "",
                name = name,
                handle = handle,
                avatarUrl = avatarUrl,
                isVerified = isVerified
            )
            supportFragmentManager.beginTransaction()
                .replace(R.id.profileFragmentContainer, ProfileFragment.newInstance(stub))
                .commit()
        }
    }

    fun focusBackButton() {
        b.btnProfileBack.requestFocus()
    }

    fun updateHeaderTitle(title: String) {
        if (title.isNotBlank()) b.tvProfileActivityTitle.text = title
    }

    fun setHeaderTitleVisible(visible: Boolean) {
        if (headerTitleVisible == visible) return
        headerTitleVisible = visible
        b.tvProfileActivityTitle.animate().cancel()
        b.tvProfileActivityTitle.animate()
            .alpha(if (visible) 1f else 0f)
            .setDuration(180L)
            .start()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            (supportFragmentManager.findFragmentById(R.id.profileFragmentContainer) as? ProfileFragment)
                ?.refreshAndScrollToTop()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val EXTRA_HANDLE = "handle"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_AVATAR = "avatar"
        private const val EXTRA_VERIFIED = "verified"

        fun start(
            context: Context,
            handle: String,
            name: String = "",
            avatarUrl: String = "",
            isVerified: Boolean = false
        ) {
            val clean = handle.trim().trimStart('@')
            if (clean.isBlank()) return
            context.startActivity(
                Intent(context, ProfileActivity::class.java).apply {
                    putExtra(EXTRA_HANDLE, clean)
                    putExtra(EXTRA_NAME, name)
                    putExtra(EXTRA_AVATAR, avatarUrl)
                    putExtra(EXTRA_VERIFIED, isVerified)
                }
            )
        }
    }
}
