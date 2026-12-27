package com.xlinetv.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.FeedTab
import com.xlinetv.app.databinding.FragmentSettingsBinding
import com.xlinetv.app.media.ProxyGlideRegistrar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Clean v2rayTV-style vertical TV Settings screen (pure UP/DOWN + OK, zero proxy clutter).
 */
class SettingsFragment : Fragment() {

    private var _b: FragmentSettingsBinding? = null
    private val b get() = _b!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentSettingsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindInitialState()
        wireRows()
        b.btnSettingsBack.setOnClickListener {
            (activity as? MainActivity)?.selectTab(FeedTab.PROFILE, focusContent = true)
        }
        b.rowAutoTranslate.requestFocus()
    }

    private fun bindInitialState() {
        val app = XLineApp.instance
        val prefs = app.prefs
        val user = app.api.cachedViewer
        b.tvSettingsUserName.text = user?.name ?: "已登录账号"
        b.tvSettingsUserHandle.text = if (!user?.handle.isNullOrBlank()) "@${user?.handle}" else ""
        if (!user?.avatarUrl.isNullOrBlank()) {
            Glide.with(this)
                .load(user?.avatarUrl)
                .apply(ProxyGlideRegistrar.lowMemOptions)
                .transform(CircleCrop())
                .override(88, 88)
                .into(b.ivSettingsAvatar)
        }

        updateTranslateUi(prefs.autoTranslate)
        updateAutoplayUi(prefs.videoAutoPlayNext)
        updateVideoCapUi(prefs.videoMaxHeight)
        updateBrowserUi(prefs.useBuiltInBrowser)
    }

    private fun wireRows() {
        val prefs = XLineApp.instance.prefs

        b.rowLogout.setOnClickListener {
            prefs.clearAuth()
            (activity as? MainActivity)?.openLoginScreen()
        }

        b.rowAutoTranslate.setOnClickListener {
            val next = !prefs.autoTranslate
            prefs.autoTranslate = next
            updateTranslateUi(next)
        }

        b.rowAutoPlay.setOnClickListener {
            val next = !prefs.videoAutoPlayNext
            prefs.videoAutoPlayNext = next
            updateAutoplayUi(next)
        }

        b.rowVideoCap.setOnClickListener {
            val next = when (prefs.videoMaxHeight) {
                720 -> 1080
                1080 -> 0
                else -> 720
            }
            prefs.videoMaxHeight = next
            updateVideoCapUi(next)
        }

        b.rowBuiltInBrowser.setOnClickListener {
            val next = !prefs.useBuiltInBrowser
            prefs.useBuiltInBrowser = next
            updateBrowserUi(next)
        }

        b.rowRefreshSchema.setOnClickListener {
            b.tvSchemaStatus.text = "正在拉取 X 最新接口..."
            viewLifecycleOwner.lifecycleScope.launch {
                val r = XLineApp.instance.api.refreshSchema()
                if (_b == null) return@launch
                b.tvSchemaStatus.text = if (r.error == null) {
                    "已更新 ${r.queryCount} 个接口"
                } else {
                    "更新失败 · ${r.error}"
                }
            }
        }

        b.rowClearCache.setOnClickListener {
            Glide.get(requireContext()).clearMemory()
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                Glide.get(requireContext()).clearDiskCache()
                withContext(Dispatchers.Main) {
                    if (_b != null) {
                        b.tvCacheStatus.text = "缓存已清理完成"
                        Toast.makeText(requireContext(), "缓存已清理", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun updateTranslateUi(enabled: Boolean) {
        b.tvTranslateValue.text = if (enabled) "已开启" else "已关闭"
        b.tvTranslateValue.setTextColor(
            ContextCompat.getColor(requireContext(), if (enabled) R.color.x_blue else R.color.ink2)
        )
    }

    private fun updateAutoplayUi(enabled: Boolean) {
        b.tvAutoPlayValue.text = if (enabled) "已开启" else "已关闭"
        b.tvAutoPlayValue.setTextColor(
            ContextCompat.getColor(requireContext(), if (enabled) R.color.x_blue else R.color.ink2)
        )
    }

    private fun updateVideoCapUi(cap: Int) {
        b.tvVideoCapValue.text = when {
            cap <= 0 -> "原画"
            cap <= 720 -> "720p"
            else -> "1080p"
        }
    }

    private fun updateBrowserUi(useBuiltIn: Boolean) {
        b.tvBrowserValue.text = if (useBuiltIn) "内置浏览器" else "系统浏览器"
        b.tvBrowserValue.setTextColor(
            ContextCompat.getColor(requireContext(), if (useBuiltIn) R.color.x_blue else R.color.ink2)
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }
}
