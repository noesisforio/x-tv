package com.xlinetv.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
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
    private var repeatAccel = 0
    private var canGoBack = false
    private var captured = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityWebLoginBinding.inflate(layoutInflater)
        setContentView(b.root)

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
        runtime.storageController.clearData(StorageController.ClearFlags.COOKIES)
        installCookieBridgeExtension()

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
        }

        session.open(runtime)
        b.geckoViewLogin.setSession(session)
        session.loadUri("https://x.com/i/flow/login")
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
            if (event.action == KeyEvent.ACTION_DOWN) {
                repeatAccel = if (event.repeatCount > 0) (repeatAccel + 4).coerceAtMost(36) else 0
                val step = 26f + repeatAccel
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> moveCursor(0f, -step)
                    KeyEvent.KEYCODE_DPAD_DOWN -> moveCursor(0f, step)
                    KeyEvent.KEYCODE_DPAD_LEFT -> moveCursor(-step, 0f)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> moveCursor(step, 0f)
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                repeatAccel = 0
            }
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                tapAtCursor()
            }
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

    private fun moveCursor(dx: Float, dy: Float) {
        val w = b.webLoginRoot.width.coerceAtLeast(1).toFloat()
        val h = b.webLoginRoot.height.coerceAtLeast(1).toFloat()
        val nextY = cursorY + dy
        if (nextY > h - 56f && dy > 0) {
            scrollGecko(140f)
        } else if (nextY < 56f && dy < 0) {
            scrollGecko(-140f)
        }
        cursorX = (cursorX + dx).coerceIn(12f, w - 12f)
        cursorY = nextY.coerceIn(12f, h - 12f)
        updateCursorPosition()
    }

    private fun scrollGecko(deltaY: Float) {
        val now = SystemClock.uptimeMillis()
        val startY = b.webLoginRoot.height * 0.5f
        val endY = startY - deltaY
        val cx = b.webLoginRoot.width * 0.5f
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, startY, 0)
        val move = MotionEvent.obtain(now, now + 20L, MotionEvent.ACTION_MOVE, cx, endY, 0)
        val up = MotionEvent.obtain(now, now + 40L, MotionEvent.ACTION_UP, cx, endY, 0)
        b.geckoViewLogin.dispatchTouchEvent(down)
        b.geckoViewLogin.dispatchTouchEvent(move)
        b.geckoViewLogin.dispatchTouchEvent(up)
        down.recycle()
        move.recycle()
        up.recycle()
    }

    private fun updateCursorPosition() {
        b.tvCursor.translationX = cursorX - 12f
        b.tvCursor.translationY = cursorY - 12f
    }

    private fun tapAtCursor() {
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
        val up = MotionEvent.obtain(now, now + 45L, MotionEvent.ACTION_UP, cursorX, cursorY, 0)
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

    override fun onDestroy() {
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
    }
}
