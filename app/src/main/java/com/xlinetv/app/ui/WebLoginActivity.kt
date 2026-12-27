package com.xlinetv.app.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import androidx.appcompat.app.AppCompatActivity
import com.xlinetv.app.data.PrefsStore
import com.xlinetv.app.data.ProxyMode
import com.xlinetv.app.databinding.ActivityWebLoginBinding
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import java.io.File

/**
 * Isolated-process (:webauth) official X.com login powered by Mozilla GeckoView (Firefox engine).
 * Works on Android 5.0+ TVs regardless of outdated system WebView.
 * Captures HttpOnly auth_token + ct0 via built-in WebExtension, then kills :webauth to free 100% RAM.
 */
class WebLoginActivity : AppCompatActivity() {

    private lateinit var b: ActivityWebLoginBinding
    private lateinit var runtime: GeckoRuntime
    private lateinit var session: GeckoSession

    private val handler = Handler(Looper.getMainLooper())
    private var cursorX = 640f
    private var cursorY = 360f
    private var cursorVx = 0f
    private var cursorVy = 0f
    private var heldUp = false
    private var heldDown = false
    private var heldLeft = false
    private var heldRight = false
    private var holdSeconds = 0f
    private var scrollAccum = 0f
    private var cursorLoopRunning = false
    private var lastFrameNanos = 0L
    private var canGoBack = false
    private var captured = false
    private var isBrowseMode = false
    private var currentUrl = ""

    private val cursorFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!cursorLoopRunning || isFinishing) {
                cursorLoopRunning = false
                return
            }
            val dt = if (lastFrameNanos == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            }
            lastFrameNanos = frameTimeNanos

            val dirX = (if (heldRight) 1f else 0f) - (if (heldLeft) 1f else 0f)
            val dirY = (if (heldDown) 1f else 0f) - (if (heldUp) 1f else 0f)
            val hasInput = dirX != 0f || dirY != 0f

            if (hasInput) {
                holdSeconds = (holdSeconds + dt).coerceAtMost(1.8f)
                val t = (holdSeconds / 1.8f).coerceIn(0f, 1f)
                // Progressive acceleration: starts gentle (220 px/s) for fine clicks, accelerates steadily up to 1900 px/s
                val curve = t.toDouble().pow(1.45).toFloat()
                val maxSpeed = 220f + 1680f * curve
                val mag = hypot(dirX.toDouble(), dirY.toDouble()).toFloat().coerceAtLeast(1f)
                val targetVx = (dirX / mag) * maxSpeed
                val targetVy = (dirY / mag) * maxSpeed
                val accelLerp = 1f - exp(-20f * dt)
                cursorVx += (targetVx - cursorVx) * accelLerp
                cursorVy += (targetVy - cursorVy) * accelLerp
            } else {
                holdSeconds = 0f
                // Silky inertial glide that settles cleanly in ~120ms
                val damping = exp(-24f * dt)
                cursorVx *= damping
                cursorVy *= damping
                if (abs(cursorVx) < 4f) cursorVx = 0f
                if (abs(cursorVy) < 4f) cursorVy = 0f
            }

            val w = b.webLoginRoot.width.coerceAtLeast(1).toFloat()
            val h = b.webLoginRoot.height.coerceAtLeast(1).toFloat()
            val nextX = cursorX + cursorVx * dt
            val nextY = cursorY + cursorVy * dt

            // Native 60fps APZ wheel scroll when pushing against top/bottom edge
            val scrollEdgeBottom = h - 48f
            val scrollEdgeTop = 16f
            if (heldDown && nextY >= scrollEdgeBottom) {
                dispatchSmoothWheelScroll(-1f, dt)
            } else if (heldUp && nextY <= scrollEdgeTop) {
                dispatchSmoothWheelScroll(1f, dt)
            } else {
                scrollAccum = 0f
            }

            cursorX = nextX.coerceIn(10f, w - 10f)
            cursorY = nextY.coerceIn(10f, h - 10f)
            updateCursorPosition()

            if (hasInput || cursorVx != 0f || cursorVy != 0f) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                cursorLoopRunning = false
                lastFrameNanos = 0L
            }
        }
    }

    private fun ensureCursorLoop() {
        if (!cursorLoopRunning && !isFinishing) {
            cursorLoopRunning = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(cursorFrameCallback)
        }
    }

    private fun stopCursorLoop() {
        heldUp = false
        heldDown = false
        heldLeft = false
        heldRight = false
        cursorVx = 0f
        cursorVy = 0f
        holdSeconds = 0f
        scrollAccum = 0f
        if (cursorLoopRunning) {
            cursorLoopRunning = false
            Choreographer.getInstance().removeFrameCallback(cursorFrameCallback)
        }
        lastFrameNanos = 0L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityWebLoginBinding.inflate(layoutInflater)
        setContentView(b.root)

        val browseUrl = intent.getStringExtra(EXTRA_BROWSE_URL)?.trim().orEmpty()
        isBrowseMode = browseUrl.isNotBlank()
        currentUrl = if (isBrowseMode) browseUrl else "https://x.com/i/flow/login"

        if (isBrowseMode) {
            b.layoutBrowserBar.visibility = View.VISIBLE
            b.browserBarDivider.visibility = View.VISIBLE
            b.tvBrowserUrl.text = currentUrl
            b.btnBrowserBack.setOnClickListener {
                if (canGoBack) session.goBack() else finish()
            }
            b.btnBrowserCopy.setOnClickListener { copyCurrentUrl() }
            b.btnBrowserExternal.setOnClickListener { openCurrentInExternalBrowser() }
        }

        val dm = resources.displayMetrics
        cursorX = dm.widthPixels * 0.5f
        cursorY = dm.heightPixels * 0.45f
        updateCursorPosition()
        observeKeyboardInset()

        val rtBuilder = GeckoRuntimeSettings.Builder()
            .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_DARK)
            .javaScriptEnabled(true)
            .consoleOutput(false)
            .aboutConfigEnabled(false)

        writeProxyConfigIfNeeded()?.let { cfgFile ->
            rtBuilder.configFilePath(cfgFile.absolutePath)
        }

        runtime = GeckoRuntime.create(this, rtBuilder.build())
        if (!isBrowseMode) {
            runtime.storageController.clearData(StorageController.ClearFlags.COOKIES)
            installCookieBridgeExtension()
        }

        val sessionSettings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build()

        session = GeckoSession(sessionSettings)
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                b.progressWebLogin.progress = progress
                b.progressWebLogin.visibility = if (progress >= 100) View.GONE else View.VISIBLE
            }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                this@WebLoginActivity.canGoBack = canGoBack
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    if (isBrowseMode) b.tvBrowserUrl.text = url
                }
            }
        }

        session.open(runtime)
        b.geckoViewLogin.setSession(session)
        session.loadUri(currentUrl)
    }

    private fun installCookieBridgeExtension() {
        val messageDelegate = object : WebExtension.MessageDelegate {
            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender
            ): GeckoResult<Any>? {
                if (captured || isFinishing) return null
                val json = message as? JSONObject ?: return null
                val auth = json.optString("auth_token").trim()
                val ct0 = json.optString("ct0").trim()
                if (auth.isNotBlank() && ct0.isNotBlank()) {
                    captured = true
                    runOnUiThread {
                        setResult(
                            Activity.RESULT_OK,
                            Intent()
                                .putExtra(EXTRA_AUTH_TOKEN, auth)
                                .putExtra(EXTRA_CT0, ct0)
                        )
                        finish()
                    }
                }
                return null
            }
        }

        runtime.webExtensionController
            .ensureBuiltIn("resource://android/assets/cookie_bridge/", "xline-auth-bridge@xlinetv.app")
            .accept(
                { ext ->
                    ext?.setMessageDelegate(messageDelegate, "xlineAuth")
                },
                { _ -> }
            )
    }

    private fun writeProxyConfigIfNeeded(): File? {
        val cfg = PrefsStore(this).proxyConfig
        if (!cfg.isActive) return null
        return try {
            val file = File(cacheDir, "geckoview-config.yaml")
            val prefsYaml = when (cfg.mode) {
                ProxyMode.HTTP -> """
                    prefs:
                      network.proxy.type: 1
                      network.proxy.http: "${cfg.host}"
                      network.proxy.http_port: ${cfg.port}
                      network.proxy.ssl: "${cfg.host}"
                      network.proxy.ssl_port: ${cfg.port}
                      network.proxy.share_proxy_settings: true
                """.trimIndent()
                ProxyMode.SOCKS5 -> """
                    prefs:
                      network.proxy.type: 1
                      network.proxy.socks: "${cfg.host}"
                      network.proxy.socks_port: ${cfg.port}
                      network.proxy.socks_version: 5
                      network.proxy.socks_remote_dns: true
                """.trimIndent()
                ProxyMode.DIRECT -> return null
            }
            file.writeText(prefsYaml, Charsets.UTF_8)
            file
        } catch (_: Exception) {
            null
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val isDpadDir = keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT

        if (isDpadDir) {
            val down = event.action == KeyEvent.ACTION_DOWN
            val up = event.action == KeyEvent.ACTION_UP
            if (down || up) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> heldUp = down
                    KeyEvent.KEYCODE_DPAD_DOWN -> heldDown = down
                    KeyEvent.KEYCODE_DPAD_LEFT -> heldLeft = down
                    KeyEvent.KEYCODE_DPAD_RIGHT -> heldRight = down
                }
                if (down) ensureCursorLoop()
            }
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                tapAtCursor()
            }
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN && isBrowseMode) {
            copyCurrentUrl()
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
            if (canGoBack) {
                session.goBack()
            } else {
                finish()
            }
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    private fun dispatchSmoothWheelScroll(direction: Float, dt: Float) {
        // Native mouse-wheel AXIS_VSCROLL triggers GeckoView's 60fps APZ smooth compositor scroll
        val holdRatio = (holdSeconds / 1.8f).coerceIn(0f, 1f)
        val ticksPerSecond = 16f + 32f * holdRatio
        scrollAccum += direction * ticksPerSecond * dt
        if (abs(scrollAccum) < 0.25f) return
        val vScroll = scrollAccum
        scrollAccum = 0f

        val now = SystemClock.uptimeMillis()
        val loc = IntArray(2)
        b.geckoViewLogin.getLocationInWindow(loc)
        val px = (cursorX - loc[0]).coerceIn(8f, (b.geckoViewLogin.width - 8).coerceAtLeast(8).toFloat())
        val py = (b.geckoViewLogin.height * 0.5f).coerceAtLeast(8f)

        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = px
            y = py
            setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
        })
        val ev = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL,
            1, props, coords,
            0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_MOUSE, 0
        )
        b.geckoViewLogin.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    private fun updateCursorPosition() {
        b.tvCursor.translationX = cursorX - 12f
        b.tvCursor.translationY = cursorY - 12f
    }

    private fun copyCurrentUrl() {
        val urlToCopy = currentUrl.trim()
        if (urlToCopy.isNotBlank()) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("url", urlToCopy))
            Toast.makeText(this, "已复制链接", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openCurrentInExternalBrowser() {
        val url = currentUrl.trim()
        if (url.isBlank()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "电视未安装外部浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun tapAtCursor() {
        val now = SystemClock.uptimeMillis()
        if (isBrowseMode && b.layoutBrowserBar.visibility == View.VISIBLE && cursorY < b.layoutBrowserBar.height) {
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
            val up = MotionEvent.obtain(now, now + 45L, MotionEvent.ACTION_UP, cursorX, cursorY, 0)
            b.layoutBrowserBar.dispatchTouchEvent(down)
            b.layoutBrowserBar.dispatchTouchEvent(up)
            down.recycle()
            up.recycle()
            return
        }
        val loc = IntArray(2)
        b.geckoViewLogin.getLocationInWindow(loc)
        val localX = cursorX - loc[0]
        val localY = cursorY - loc[1]
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, localX, localY, 0)
        val up = MotionEvent.obtain(now, now + 45L, MotionEvent.ACTION_UP, localX, localY, 0)
        b.geckoViewLogin.dispatchTouchEvent(down)
        b.geckoViewLogin.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private var lastImeVisible = false
    private val imeLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        val visibleRect = Rect()
        b.webLoginRoot.getWindowVisibleDisplayFrame(visibleRect)
        val rootHeight = b.webLoginRoot.rootView.height
        val rawInset = (rootHeight - visibleRect.bottom).coerceAtLeast(0)
        val imeVisible = rawInset > rootHeight * 0.18f
        if (imeVisible != lastImeVisible) {
            lastImeVisible = imeVisible
            // adjustResize already resizes GeckoView above the keyboard; only toggle cursor visibility
            b.tvCursor.visibility = if (imeVisible) View.GONE else View.VISIBLE
        }
    }

    private fun observeKeyboardInset() {
        b.webLoginRoot.viewTreeObserver.addOnGlobalLayoutListener(imeLayoutListener)
    }

    override fun onPause() {
        stopCursorLoop()
        super.onPause()
    }

    override fun onDestroy() {
        stopCursorLoop()
        b.webLoginRoot.viewTreeObserver.removeOnGlobalLayoutListener(imeLayoutListener)
        try {
            b.geckoViewLogin.releaseSession()
            session.close()
            runtime.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
        // Kill isolated :webauth process right after result IPC finishes so RAM returns to 0 MB
        handler.postDelayed({ Process.killProcess(Process.myPid()) }, 500L)
    }

    companion object {
        const val EXTRA_AUTH_TOKEN = "auth_token"
        const val EXTRA_CT0 = "ct0"
        const val EXTRA_BROWSE_URL = "browse_url"
    }
}
