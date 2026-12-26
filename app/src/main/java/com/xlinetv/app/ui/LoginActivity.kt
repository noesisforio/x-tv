package com.xlinetv.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.xlinetv.app.R
import com.xlinetv.app.XLineApp
import com.xlinetv.app.data.LanPairingServer
import com.xlinetv.app.data.ProxyConfig
import com.xlinetv.app.data.ProxyMode
import com.xlinetv.app.databinding.ActivityLoginBinding
import com.xlinetv.app.media.QrCodeUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    private lateinit var b: ActivityLoginBinding
    private var pairingServer: LanPairingServer? = null
    private var selectedMode: ProxyMode = ProxyMode.DIRECT

    private val webLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val auth = result.data?.getStringExtra(WebLoginActivity.EXTRA_AUTH_TOKEN).orEmpty()
        val ct0 = result.data?.getStringExtra(WebLoginActivity.EXTRA_CT0).orEmpty()
        if (auth.isNotBlank() && ct0.isNotBlank()) {
            XLineApp.instance.prefs.authToken = auth
            XLineApp.instance.prefs.ct0 = ct0
            enterMain()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(b.root)

        bindProxyState()
        b.btnWebLogin.setOnClickListener {
            saveProxyQuietly()
            webLoginLauncher.launch(Intent(this, WebLoginActivity::class.java))
        }
        wireProxyPanel()
        b.btnWebLogin.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        val app = XLineApp.instance
        val server = LanPairingServer(app.prefs, app.httpClient, app.auth) {
            bindProxyState()
            if (app.prefs.isLoggedIn) {
                enterMain()
            }
        }
        pairingServer = server
        val url = server.start(lifecycleScope)
        b.tvLoginQrUrl.text = url
        lifecycleScope.launch(Dispatchers.Default) {
            val bmp = QrCodeUtil.generate(url, 220)
            withContext(Dispatchers.Main) {
                if (!isFinishing && bmp != null) {
                    b.ivLoginQr.setImageBitmap(bmp)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        pairingServer?.stop()
        pairingServer = null
    }

    private fun wireProxyPanel() {
        b.btnToggleProxyPanel.setOnClickListener {
            val show = b.layoutInlineProxy.visibility != View.VISIBLE
            b.layoutInlineProxy.visibility = if (show) View.VISIBLE else View.GONE
            if (show) b.btnLoginProxyHttp.requestFocus()
        }

        b.btnLoginProxyDirect.setOnClickListener {
            selectedMode = ProxyMode.DIRECT
            updateProxyModeButtons()
        }
        b.btnLoginProxyHttp.setOnClickListener {
            selectedMode = ProxyMode.HTTP
            updateProxyModeButtons()
        }
        b.btnLoginProxySocks.setOnClickListener {
            selectedMode = ProxyMode.SOCKS5
            updateProxyModeButtons()
        }
        b.btnLoginProxySave.setOnClickListener {
            saveProxyQuietly()
            b.tvLoginProxyResult.text = "测试中..."
            lifecycleScope.launch {
                val res = XLineApp.instance.api.testConnectivity()
                if (isFinishing) return@launch
                b.tvLoginProxyResult.text = res.fold(
                    onSuccess = { "已连通 · $it" },
                    onFailure = { "已保存 (${it.message ?: "未连通"})" }
                )
            }
        }
    }

    private fun bindProxyState() {
        val cfg = XLineApp.instance.prefs.proxyConfig
        selectedMode = cfg.mode
        updateProxyModeButtons()
        b.etLoginProxyHost.setText(cfg.host)
        b.etLoginProxyPort.setText(if (cfg.port > 0) cfg.port.toString() else "")
        b.btnToggleProxyPanel.text = if (cfg.isActive) {
            "${cfg.mode.name} · ${cfg.host}:${cfg.port}"
        } else {
            getString(R.string.login_proxy_btn)
        }
    }

    private fun saveProxyQuietly() {
        val host = b.etLoginProxyHost.text.toString().trim()
        val port = b.etLoginProxyPort.text.toString().trim().toIntOrNull() ?: 0
        XLineApp.instance.prefs.proxyConfig = ProxyConfig(selectedMode, host, port)
        XLineApp.instance.httpClient.rebuild()
        bindProxyState()
    }

    private fun updateProxyModeButtons() {
        b.btnLoginProxyDirect.isSelected = selectedMode == ProxyMode.DIRECT
        b.btnLoginProxyHttp.isSelected = selectedMode == ProxyMode.HTTP
        b.btnLoginProxySocks.isSelected = selectedMode == ProxyMode.SOCKS5
    }

    private fun enterMain() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        startActivity(intent)
        finish()
    }
}
