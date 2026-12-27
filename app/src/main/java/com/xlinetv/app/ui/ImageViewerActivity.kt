package com.xlinetv.app.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import com.bumptech.glide.Glide
import com.xlinetv.app.databinding.ActivityImageBinding
import com.xlinetv.app.media.ProxyGlideRegistrar

class ImageViewerActivity : AppCompatActivity() {

    private lateinit var b: ActivityImageBinding
    private var urls: List<String> = emptyList()
    private var index = 0
    private val slideInterpolator = DecelerateInterpolator(1.6f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityImageBinding.inflate(layoutInflater)
        setContentView(b.root)

        urls = intent.getStringArrayListExtra(EXTRA_URLS).orEmpty()
        if (urls.isEmpty()) {
            finish()
            return
        }
        index = intent.getIntExtra(EXTRA_START_INDEX, 0).coerceIn(0, urls.lastIndex)
        b.imageRoot.requestFocus()
        render(slideDir = 0)
    }

    /**
     * @param slideDir 0 = initial load, +1 = DPAD_RIGHT (next photo), -1 = DPAD_LEFT (previous photo)
     */
    private fun render(slideDir: Int) {
        val url = urls[index]
        val dm = resources.displayMetrics
        val targetW = dm.widthPixels.coerceAtMost(1280)
        val targetH = dm.heightPixels.coerceAtMost(720)

        if (slideDir != 0) {
            val screenW = b.imageRoot.width.coerceAtLeast(1280).toFloat()
            val prevDrawable = b.ivFullImage.drawable?.constantState?.newDrawable(resources)?.mutate()
                ?: b.ivFullImage.drawable
            if (prevDrawable != null) {
                b.ivOutgoingImage.animate().cancel()
                b.ivOutgoingImage.setImageDrawable(prevDrawable)
                b.ivOutgoingImage.visibility = View.VISIBLE
                b.ivOutgoingImage.alpha = 1f
                b.ivOutgoingImage.translationX = 0f
                b.ivOutgoingImage.animate()
                    .translationX(-slideDir * screenW)
                    .alpha(0.25f)
                    .setDuration(420L)
                    .setInterpolator(slideInterpolator)
                    .withEndAction {
                        b.ivOutgoingImage.visibility = View.GONE
                        b.ivOutgoingImage.setImageDrawable(null)
                    }
                    .start()
            }

            b.ivFullImage.animate().cancel()
            b.ivFullImage.translationX = slideDir * screenW
            b.ivFullImage.alpha = 0.65f
            b.ivFullImage.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(460L)
                .setInterpolator(slideInterpolator)
                .start()
        }

        Glide.with(this)
            .load(url)
            .apply(ProxyGlideRegistrar.lowMemOptions)
            .override(targetW, targetH)
            .fitCenter()
            .into(b.ivFullImage)

        // Preload adjacent photos so vertical swiping is instant and stutter-free
        urls.getOrNull(index + 1)?.let { nextUrl ->
            Glide.with(this).load(nextUrl).apply(ProxyGlideRegistrar.lowMemOptions).preload(targetW, targetH)
        }
        urls.getOrNull(index - 1)?.let { prevUrl ->
            Glide.with(this).load(prevUrl).apply(ProxyGlideRegistrar.lowMemOptions).preload(targetW, targetH)
        }

        if (urls.size > 1) {
            b.tvImageCounter.visibility = View.VISIBLE
            b.tvImageCounter.text = "${index + 1}/${urls.size}"
        } else {
            b.tvImageCounter.visibility = View.GONE
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (index < urls.lastIndex) {
                        index++
                        render(slideDir = 1)
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (index > 0) {
                        index--
                        render(slideDir = -1)
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK -> {
                    finish()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        const val EXTRA_URLS = "urls"
        const val EXTRA_START_INDEX = "start_index"
    }
}
