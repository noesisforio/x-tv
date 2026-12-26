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
 * Lightweight LAN HTTP server allowing users to scan a QR code on their phone
 * and push search keywords directly to the TV in real time.
 */
class LanSearchServer(
    private val recentProvider: () -> List<String>,
    private val onQueryReceived: (String) -> Unit
) {

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    var port: Int = 8766
        private set

    fun start(scope: CoroutineScope): String {
        stop()
        val ss = try {
            ServerSocket(8766)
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
            s.soTimeout = 15000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0) ?: return
            val fullPath = parts.getOrNull(1) ?: "/"

            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }

            if (method == "POST") {
                val buf = CharArray(contentLength.coerceIn(0, 16 * 1024))
                var read = 0
                while (read < buf.size) {
                    val n = reader.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                val form = parseQueryString(String(buf, 0, read))
                val q = form["q"].orEmpty().trim()
                if (q.isNotBlank()) {
                    withContext(Dispatchers.Main) { onQueryReceived(q) }
                    writeHtml(s, renderPage(lastSent = q))
                } else {
                    writeHtml(s, renderPage())
                }
            } else if (fullPath.startsWith("/search?")) {
                val params = parseQueryString(fullPath.substringAfter('?'))
                val q = params["q"].orEmpty().trim()
                if (q.isNotBlank()) {
                    withContext(Dispatchers.Main) { onQueryReceived(q) }
                    writeHtml(s, renderPage(lastSent = q))
                } else {
                    writeHtml(s, renderPage())
                }
            } else {
                writeHtml(s, renderPage())
            }
        }
    }

    private fun parseQueryString(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        raw.split('&').forEach { pair ->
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

    private fun renderPage(lastSent: String? = null): String {
        val recents = recentProvider().take(8)
        val toastHtml = if (!lastSent.isNullOrBlank()) {
            """<div class="ok">已发送到电视：${escapeHtml(lastSent)}</div>"""
        } else ""
        val chipsHtml = if (recents.isNotEmpty()) {
            val items = recents.joinToString("") { q ->
                val esc = escapeHtml(q)
                """<button type="submit" name="q" value="$esc" class="chip">$esc</button>"""
            }
            """<div class="sec-title">最近搜索</div><form method="POST" action="/search" class="chips">$items</form>"""
        } else ""

        return """
            <!doctype html><html lang="zh"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
            <title>搜索 X</title>
            <style>
            *{box-sizing:border-box}
            body{background:#000;color:#E7E9EA;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;margin:0 auto;padding:28px 20px;max-width:440px}
            .top{display:flex;align-items:center;gap:12px;margin-bottom:22px}
            h1{font-size:21px;font-weight:700;margin:0}
            .ok{background:#0B1E2D;border:1px solid #1D9BF0;color:#8ECDF8;border-radius:12px;padding:10px 14px;font-size:14px;margin-bottom:16px}
            input{width:100%;background:#0C0E12;color:#FFF;border:1.5px solid #2F3336;border-radius:999px;padding:14px 18px;font-size:16px;outline:none}
            input:focus{border-color:#1D9BF0}
            .submit{margin-top:14px;width:100%;background:#EFF3F4;color:#0F1419;border:none;border-radius:999px;padding:13px;font-size:16px;font-weight:700;cursor:pointer}
            .sec-title{margin:24px 0 10px;font-size:13px;color:#71767B;font-weight:600}
            .chips{display:flex;flex-wrap:wrap;gap:8px}
            .chip{background:#12151A;color:#E7E9EA;border:1px solid #262A30;border-radius:999px;padding:8px 14px;font-size:14px;cursor:pointer}
            </style></head><body>
            <div class="top">
              <svg width="26" height="26" viewBox="0 0 24 24" fill="#FFF"><path d="M18.244 2.25h3.308l-7.227 8.26 8.502 11.24H16.17l-5.214-6.817L4.99 21.75H1.68l7.73-8.835L1.254 2.25H8.08l4.713 6.231zm-1.161 17.52h1.833L7.084 4.126H5.117z"/></svg>
              <h1>发送到电视搜索</h1>
            </div>
            $toastHtml
            <form method="POST" action="/search">
              <input name="q" type="search" autofocus placeholder="输入关键词或 @用户名" value="">
              <button class="submit" type="submit">搜索</button>
            </form>
            $chipsHtml
            </body></html>
        """.trimIndent()
    }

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
