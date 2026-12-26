package com.xlinetv.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.BufferedReader

/**
 * Fetches live x.com HTML + 2026 x-web Relay JS bundles to extract:
 * 1) Latest Relay GraphQL persisted operation IDs (`params:{id:"...",name:"..."}`)
 * 2) twitter-site-verification + loading-x-anim SVG curves for x-client-transaction-id
 */
class XBootstrap(
    private val prefs: PrefsStore,
    private val httpClient: ProxyHttpClient
) {

    data class BootstrapResult(
        val queryCount: Int,
        val hasTxSeed: Boolean,
        val error: String? = null
    )

    suspend fun refresh(): BootstrapResult = withContext(Dispatchers.IO) {
        try {
            val html = fetchText("https://x.com/home")
                ?: fetchText("https://x.com/")
                ?: return@withContext BootstrapResult(0, false, "无法读取 x.com")

            // 1. Extract twitter-site-verification + loading-x-anim SVG paths
            val siteVerification = Regex(
                """<meta[^>]*name=["']twitter-site-verification["'][^>]*content=["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            ).find(html)?.groupValues?.getOrNull(1)
                ?: Regex(
                    """<meta[^>]*content=["']([^"']+)["'][^>]*name=["']twitter-site-verification["']""",
                    RegexOption.IGNORE_CASE
                ).find(html)?.groupValues?.getOrNull(1)

            val animPaths = Regex(
                """id=["']loading-x-anim-\d+["'][\s\S]*?</svg>""",
                RegexOption.IGNORE_CASE
            ).findAll(html).mapNotNull { match ->
                val paths = Regex("""\bd=["']([^"']+)["']""").findAll(match.value)
                    .map { it.groupValues[1] }.toList()
                paths.lastOrNull()
            }.toList()

            var hasTxSeed = false
            if (!siteVerification.isNullOrBlank() && animPaths.isNotEmpty()) {
                // Save default indices fallback if ondemand chunk is obfuscated
                prefs.saveTxSeed(
                    siteVerification = siteVerification,
                    animPaths = animPaths,
                    rowIndex = 2,
                    keyByteIndices = listOf(12, 23, 34)
                )
                hasTxSeed = true
            }

            // 2. Scan x-web JS bundles for live Relay persisted queryIds
            val merged = LinkedHashMap(PrefsStore.DEFAULT_QUERY_IDS)
            merged.putAll(prefs.getQueryIds())
            var extracted = 0

            val jsUrls = Regex("""https://abs\.twimg\.com/x-web/x-web/[^"'\s<>]+\.js""")
                .findAll(html)
                .map { it.value }
                .distinct()
                .take(6)
                .toList()

            for (url in jsUrls) {
                extracted += scanJsForQueryIds(url, merged)
            }
            prefs.saveQueryIds(merged)

            BootstrapResult(
                queryCount = merged.size,
                hasTxSeed = hasTxSeed || prefs.loadTxSeed() != null
            )
        } catch (e: Exception) {
            BootstrapResult(PrefsStore.DEFAULT_QUERY_IDS.size, prefs.loadTxSeed() != null, e.message)
        }
    }

    private fun scanJsForQueryIds(url: String, target: MutableMap<String, String>): Int {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", XApiClient.DESKTOP_UA)
            .build()
        var found = 0
        try {
            httpClient.client().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return 0
                val body = resp.body ?: return 0
                val reader: BufferedReader = body.charStream().buffered(32 * 1024)
                val buf = CharArray(32 * 1024)
                var carry = ""
                val relayPattern = Regex(
                    """params:\{id:[`"']([a-zA-Z0-9_-]{12,45})[`"'].{0,220}?name:[`"']($TARGET_OPS)[`"']"""
                )
                while (true) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    val chunk = carry + String(buf, 0, n)
                    relayPattern.findAll(chunk).forEach { m ->
                        target[m.groupValues[2]] = m.groupValues[1]
                        found++
                    }
                    carry = if (chunk.length > 320) chunk.substring(chunk.length - 320) else chunk
                }
            }
        } catch (_: Exception) {
        }
        return found
    }

    private fun fetchText(url: String): String? {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", XApiClient.DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        if (prefs.isLoggedIn) {
            reqBuilder.header("Cookie", "auth_token=${prefs.authToken}; ct0=${prefs.ct0}")
        }
        httpClient.client().newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.string()
        }
    }

    companion object {
        private const val TARGET_OPS =
            "HomeTimeline|HomeLatestTimelineQuery|BookmarkTimeline|SearchByRawQuery|immersiveTimelineQuery|viewerQuery|UserByScreenName|UserOriginalsTimeline|UserRepliesTimeline|UserRepostsTimeline|UserVideoTimeline|UserPhotoTimeline|likesQuery|TweetDetail|TweetResultByRestId|repliesQuery|FavoriteTweet|likeButtonControlUnfavoriteMutation|BookmarkAdd|BookmarkDelete"
    }
}
