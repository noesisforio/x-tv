package com.xlinetv.app.data

import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray

/**
 * Lightweight automatic translator for foreign-language tweets when X's native Grok translation
 * isn't already attached to the payload. Routes through ProxyHttpClient and caches results in RAM.
 */
class TweetTranslator(private val httpClient: ProxyHttpClient) {

    private val cache = LruCache<String, String>(240)

    fun cached(tweetId: String): String? = cache.get(tweetId)

    fun needsTranslation(text: String): Boolean {
        if (text.length < 4) return false
        val cleaned = text
            .replace(URL_REGEX, "")
            .replace(MENTION_REGEX, "")
            .replace(HASHTAG_REGEX, "")
            .trim()
        if (cleaned.length < 4) return false

        var cjkHan = 0
        var kanaOrHangul = 0
        var letters = 0
        for (ch in cleaned) {
            val code = ch.code
            when {
                // Hiragana / Katakana / Hangul -> definitely Japanese or Korean -> translate!
                code in 0x3040..0x30FF || code in 0xAC00..0xD7AF -> kanaOrHangul++
                // CJK Unified Ideographs
                code in 0x4E00..0x9FFF -> cjkHan++
                ch.isLetter() -> letters++
            }
        }
        if (kanaOrHangul >= 2) return true
        val total = cjkHan + letters
        if (total == 0) return false
        // If mostly Chinese characters and no Kana/Hangul, no translation needed
        return cjkHan.toFloat() / total.toFloat() < 0.35f
    }

    suspend fun translateToZh(tweetId: String, text: String, force: Boolean = false): String? =
        withContext(Dispatchers.IO) {
            cache.get(tweetId)?.let { return@withContext it }
            if (!force && !needsTranslation(text)) return@withContext null
            if (text.isBlank()) return@withContext null

        val clipped = if (text.length > 900) text.substring(0, 900) else text
        try {
            val url = "https://translate.googleapis.com/translate_a/single".toHttpUrl().newBuilder()
                .addQueryParameter("client", "gtx")
                .addQueryParameter("sl", "auto")
                .addQueryParameter("tl", "zh-CN")
                .addQueryParameter("dt", "t")
                .addQueryParameter("q", clipped)
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", XApiClient.DESKTOP_UA)
                .build()

            httpClient.client().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string().orEmpty()
                val root = JSONArray(body)
                val segments = root.optJSONArray(0) ?: return@withContext null
                val sb = StringBuilder()
                for (i in 0 until segments.length()) {
                    val seg = segments.optJSONArray(i)?.optString(0).orEmpty()
                    sb.append(seg)
                }
                val translated = sb.toString()
                    .replace(CRLF_REGEX, "\n")
                    .replace(MULTI_NL_REGEX, "\n")
                    .trim()
                if (translated.isNotBlank() && translated != text.trim()) {
                    cache.put(tweetId, translated)
                    translated
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private val URL_REGEX = Regex("""https?://\S+""")
        private val MENTION_REGEX = Regex("""@\w+""")
        private val HASHTAG_REGEX = Regex("""#\S+""")
        private val CRLF_REGEX = Regex("""\r\n?""")
        private val MULTI_NL_REGEX = Regex("""\n[ \t]*\n+""")
    }
}
