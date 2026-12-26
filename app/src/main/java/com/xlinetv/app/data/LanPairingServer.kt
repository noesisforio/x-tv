package com.xlinetv.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * Zero-dependency LAN HTTP server for phone QR pairing & login.
 * Supports:
 * 1) Direct X account + password login (and 2FA / verification code challenge)
 * 2) Proxy settings (DIRECT / HTTP / SOCKS5)
 * 3) Optional Cookie paste fallback (auth_token + ct0)
 */
class LanPairingServer(
    private val prefs: PrefsStore,
    private val httpClient: ProxyHttpClient,
    private val authClient: XAuthClient,
    private val onSaved: () -> Unit
) {

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    var port: Int = 8765
        private set

    fun start(scope: CoroutineScope): String {
        stop()
        val ss = try {
            ServerSocket(8765)
        } catch (_: Exception) {
            ServerSocket(0)
        }
        port = ss.localPort
        serverSocket = ss
        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                launch(Dispatchers.IO) { handleClient(client) }
            }
        }
        return "http://${resolveLanIp()}:$port"
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 25000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0) ?: return
            val path = parts.getOrNull(1) ?: "/"

            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }

            if (method == "POST") {
                val buf = CharArray(contentLength.coerceIn(0, 64 * 1024))
                var read = 0
                while (read < buf.size) {
                    val n = reader.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                val form = parseForm(String(buf, 0, read))

                when (path) {
                    "/login" -> {
                        applyProxy(form)
                        val res = authClient.login(form["username"].orEmpty(), form["password"].orEmpty())
                        when (res) {
                            is XAuthClient.LoginResult.Success -> {
                                writeHtml(s, renderSavedPage("登录成功，已同步到电视"))
                                withContext(Dispatchers.Main) { onSaved() }
                            }
                            is XAuthClient.LoginResult.NeedChallenge -> {
                                writeHtml(s, renderChallengePage(res.flowToken, res.subtaskId, res.prompt))
                            }
                            is XAuthClient.LoginResult.Failure -> {
                                writeHtml(s, renderFormPage(error = res.reason))
                            }
                        }
                    }

                    "/challenge" -> {
                        val res = authClient.submitChallenge(
                            flowToken = form["flow_token"].orEmpty(),
                            subtaskId = form["subtask_id"].orEmpty(),
                            answer = form["answer"].orEmpty()
                        )
                        when (res) {
                            is XAuthClient.LoginResult.Success -> {
                                writeHtml(s, renderSavedPage("验证通过，已登录电视"))
                                withContext(Dispatchers.Main) { onSaved() }
                            }
                            is XAuthClient.LoginResult.NeedChallenge -> {
                                writeHtml(s, renderChallengePage(res.flowToken, res.subtaskId, res.prompt))
                            }
                            is XAuthClient.LoginResult.Failure -> {
                                writeHtml(s, renderFormPage(error = res.reason))
                            }
                        }
                    }

                    "/save" -> {
                        applyProxy(form)
                        applyCookie(form)
                        writeHtml(s, renderSavedPage("已同步到电视"))
                        withContext(Dispatchers.Main) { onSaved() }
                    }

                    else -> writeHtml(s, renderFormPage())
                }
            } else {
                writeHtml(s, renderFormPage())
            }
        }
    }

    private fun applyProxy(form: Map<String, String>) {
        if (!form.containsKey("proxy_mode")) return
        val mode = ProxyMode.fromString(form["proxy_mode"])
        val host = form["proxy_host"].orEmpty().trim()
        val portNum = form["proxy_port"].orEmpty().trim().toIntOrNull() ?: 0
        prefs.proxyConfig = ProxyConfig(mode, host, portNum)
        httpClient.rebuild()
    }

    private fun applyCookie(form: Map<String, String>) {
        val rawCookie = form["raw_cookie"].orEmpty()
        var auth = form["auth_token"].orEmpty().trim()
        var ct0 = form["ct0"].orEmpty().trim()

        if (rawCookie.isNotBlank()) {
            if (auth.isBlank()) {
                auth = Regex("""(?:^|;\s*)auth_token=([^;\s]+)""").find(rawCookie)?.groupValues?.getOrNull(1).orEmpty()
            }
            if (ct0.isBlank()) {
                ct0 = Regex("""(?:^|;\s*)ct0=([^;\s]+)""").find(rawCookie)?.groupValues?.getOrNull(1).orEmpty()
            }
        }
        if (auth.isNotBlank()) prefs.authToken = auth
        if (ct0.isNotBlank()) prefs.ct0 = ct0
    }

    private fun parseForm(body: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        body.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun writeHtml(socket: Socket, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun renderFormPage(error: String? = null): String {
        val cfg = prefs.proxyConfig
        fun sel(m: ProxyMode) = if (cfg.mode == m) "selected" else ""
        val errHtml = if (!error.isNullOrBlank()) {
            """<div class="err">${escapeHtml(error)}</div>"""
        } else ""
        return """
            <!doctype html><html lang="zh"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>登录 X</title>
            <style>
            body{background:#000000;color:#E7E9EA;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;margin:0 auto;padding:28px 22px;max-width:420px}
            .logo{display:flex;justify-content:center;margin-bottom:18px}
            h1{font-size:24px;font-weight:700;margin:0 0 18px}
            .card{border:1px solid #2F3336;border-radius:16px;padding:18px;margin-bottom:16px}
            .err{border:1px solid #F91880;color:#F91880;border-radius:10px;padding:10px 12px;font-size:13px;margin-bottom:14px}
            label{display:block;font-size:13px;color:#71767B;margin:12px 0 6px}
            input,textarea,select{width:100%;box-sizing:border-box;background:#000000;color:#E7E9EA;border:1px solid #333639;border-radius:6px;padding:12px;font-size:15px;outline:none}
            input:focus,textarea:focus,select:focus{border-color:#1D9BF0}
            button{margin-top:18px;width:100%;background:#EFF3F4;color:#0F1419;border:none;border-radius:999px;padding:12px;font-size:15px;font-weight:700}
            button.sec{background:transparent;color:#E7E9EA;border:1px solid #536471}
            details summary{color:#71767B;font-size:13px;cursor:pointer;padding:4px 0}
            </style></head><body>
            <div class="logo"><svg width="32" height="32" viewBox="0 0 24 24" fill="#E7E9EA"><path d="M18.244 2.25h3.308l-7.227 8.26 8.502 11.24H16.17l-5.214-6.817L4.99 21.75H1.68l7.73-8.835L1.254 2.25H8.08l4.713 6.231zm-1.161 17.52h1.833L7.084 4.126H5.117z"/></svg></div>
            <h1>同步到电视</h1>
            $errHtml
            <div class="card">
              <form method="POST" action="/save">
                <label>整段 Cookie（粘贴浏览器中的 Cookie，自动提取 auth_token 与 ct0）</label>
                <textarea name="raw_cookie" rows="3" placeholder="auth_token=...; ct0=..."></textarea>
                <label>auth_token</label>
                <input name="auth_token" value="${escapeHtml(prefs.authToken)}" autocomplete="off">
                <label>ct0</label>
                <input name="ct0" value="${escapeHtml(prefs.ct0)}" autocomplete="off">
                <label>代理模式</label>
                <select name="proxy_mode">
                  <option value="DIRECT" ${sel(ProxyMode.DIRECT)}>直连</option>
                  <option value="HTTP" ${sel(ProxyMode.HTTP)}>HTTP</option>
                  <option value="SOCKS5" ${sel(ProxyMode.SOCKS5)}>SOCKS5</option>
                </select>
                <label>代理主机</label>
                <input name="proxy_host" value="${escapeHtml(cfg.host)}" placeholder="192.168.3.2">
                <label>代理端口</label>
                <input name="proxy_port" value="${if (cfg.port > 0) cfg.port else ""}" placeholder="7890">
                <button type="submit">同步到电视</button>
              </form>
            </div>
            </body></html>
        """.trimIndent()
    }

    private fun renderChallengePage(flowToken: String, subtaskId: String, prompt: String): String = """
        <!doctype html><html lang="zh"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>安全验证 · X</title>
        <style>
        body{background:#000000;color:#E7E9EA;font-family:-apple-system,sans-serif;margin:0 auto;padding:28px 22px;max-width:420px}
        h1{font-size:22px;margin:0 0 10px}
        p{color:#71767B;font-size:14px;line-height:1.5}
        input{width:100%;box-sizing:border-box;background:#000000;color:#E7E9EA;border:1px solid #333639;border-radius:6px;padding:12px;font-size:15px;margin-top:12px;outline:none}
        input:focus{border-color:#1D9BF0}
        button{margin-top:16px;width:100%;background:#EFF3F4;color:#0F1419;border:none;border-radius:999px;padding:12px;font-size:15px;font-weight:700}
        </style></head><body>
        <h1>安全验证</h1>
        <p>${escapeHtml(prompt)}</p>
        <form method="POST" action="/challenge">
          <input type="hidden" name="flow_token" value="${escapeHtml(flowToken)}">
          <input type="hidden" name="subtask_id" value="${escapeHtml(subtaskId)}">
          <input name="answer" autofocus placeholder="输入验证码或确认信息">
          <button type="submit">继续</button>
        </form></body></html>
    """.trimIndent()

    private fun renderSavedPage(msg: String): String = """
        <!doctype html><html lang="zh"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>body{background:#000000;color:#E7E9EA;font-family:-apple-system,sans-serif;padding:48px 24px;text-align:center}</style>
        </head><body><h2>${escapeHtml(msg)}</h2><p style="color:#71767B">可关闭此页</p></body></html>
    """.trimIndent()

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun resolveLanIp(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr.hostAddress ?: continue
                    }
                }
            }
            "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }
}
