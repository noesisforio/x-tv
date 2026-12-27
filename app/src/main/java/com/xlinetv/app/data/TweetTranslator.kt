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
    private val langCache = LruCache<String, String>(240)

    fun cached(tweetId: String): String? = cache.get(tweetId)

    /**
     * Returns the toggle button label (the language switching TO, matching original "原文"/"译文" semantics):
     * - Currently showing Chinese translation -> source language (e.g. "英语", "日语", "韩语"...)
     * - Currently showing original text -> "中文"
     */
    fun currentLanguageLabel(
        tweetId: String,
        originalText: String,
        sourceHint: String?,
        showingOriginal: Boolean
    ): String {
        if (showingOriginal) return "中文"
        return detectOriginalLanguageLabel(tweetId, originalText, sourceHint)
    }

    fun detectOriginalLanguageLabel(
        tweetId: String,
        originalText: String,
        sourceHint: String? = null
    ): String {
        langCache.get(tweetId)?.let { mapLanguageName(it) }?.let { return it }
        sourceHint?.takeIf { it.isNotBlank() }?.let { mapLanguageName(it) }?.let { return it }
        return detectByScript(originalText)
    }

    private fun mapLanguageName(raw: String): String? {
        val norm = raw.trim().lowercase()
        if (norm.isBlank()) return null
        // Already localized Chinese label from X Grok (e.g. "英语", "日语")
        if (norm.any { it.code in 0x4E00..0x9FFF }) return raw.trim()
        val base = norm.substringBefore('-').substringBefore('_')
        return when (base) {
            "en", "english" -> "英语"
            "ja", "jp", "japanese" -> "日语"
            "ko", "kr", "korean" -> "韩语"
            "fr", "french" -> "法语"
            "de", "german" -> "德语"
            "es", "spanish" -> "西班牙语"
            "pt", "portuguese" -> "葡萄牙语"
            "ru", "russian" -> "俄语"
            "it", "italian" -> "意大利语"
            "ar", "arabic" -> "阿拉伯语"
            "th", "thai" -> "泰语"
            "vi", "vietnamese" -> "越南语"
            "id", "indonesian" -> "印尼语"
            "tr", "turkish" -> "土耳其语"
            "uk", "ukrainian" -> "乌克兰语"
            "pl", "polish" -> "波兰语"
            "nl", "dutch" -> "荷兰语"
            "hi", "hindi" -> "印地语"
            "sv", "swedish" -> "瑞典语"
            "zh", "chinese" -> "中文"
            else -> null
        }
    }

    private fun detectByScript(text: String): String {
        val cleaned = text
            .replace(URL_REGEX, "")
            .replace(MENTION_REGEX, "")
            .replace(HASHTAG_REGEX, "")
        var kana = 0
        var hangul = 0
        var cyrillic = 0
        var arabic = 0
        var thai = 0
        var devanagari = 0
        var cjk = 0
        var latin = 0
        for (ch in cleaned) {
            val code = ch.code
            when {
                code in 0x3040..0x30FF -> kana++
                code in 0xAC00..0xD7AF -> hangul++
                code in 0x0400..0x04FF -> cyrillic++
                code in 0x0600..0x06FF -> arabic++
                code in 0x0E00..0x0E7F -> thai++
                code in 0x0900..0x097F -> devanagari++
                code in 0x4E00..0x9FFF -> cjk++
                code in 0x0041..0x007A || code in 0x00C0..0x024F -> latin++
            }
        }
        return when {
            kana >= 2 -> "日语"
            hangul >= 2 -> "韩语"
            cyrillic >= 3 -> "俄语"
            arabic >= 3 -> "阿拉伯语"
            thai >= 3 -> "泰语"
            devanagari >= 3 -> "印地语"
            latin >= 3 -> "英语"
            cjk >= 2 -> "中文"
            else -> "外文"
        }
    }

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
                val detectedLang = root.optString(2).trim()
                if (detectedLang.isNotBlank()) {
                    langCache.put(tweetId, detectedLang)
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
