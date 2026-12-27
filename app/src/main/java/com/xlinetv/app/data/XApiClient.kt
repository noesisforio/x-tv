package com.xlinetv.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2026 x-web Relay GraphQL client (`https://api.x.com/graphql/{id}/{name}`).
 */
class XApiClient(
    private val prefs: PrefsStore,
    private val httpClient: ProxyHttpClient
) {

    private val bootstrap = XBootstrap(prefs, httpClient)

    @Volatile
    private var txGenerator: XClientTransaction? = prefs.loadTxSeed()?.let { XClientTransaction(it) }

    @Volatile
    var cachedViewer: UserProfile? = null
        private set

    suspend fun refreshSchema(): XBootstrap.BootstrapResult {
        val result = bootstrap.refresh()
        prefs.loadTxSeed()?.let { txGenerator = XClientTransaction(it) }
        return result
    }

    suspend fun testConnectivity(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("https://api.x.com/robots.txt")
                .header("User-Agent", DESKTOP_UA)
                .build()
            val start = System.currentTimeMillis()
            httpClient.client().newCall(req).execute().use { resp ->
                val ms = System.currentTimeMillis() - start
                if (resp.isSuccessful) Result.success("HTTP ${resp.code} · ${ms}ms")
                else Result.failure(IllegalStateException("HTTP ${resp.code}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchTimeline(
        tab: FeedTab,
        cursor: String? = null,
        seenTweetIds: List<String> = emptyList()
    ): Result<FeedPage> {
        return when (tab) {
            FeedTab.FOR_YOU -> executeHome("HomeTimeline", cursor, seenTweetIds)
            FeedTab.FOLLOWING -> executeHome("HomeLatestTimelineQuery", cursor, seenTweetIds)
            FeedTab.BOOKMARKS -> executeBookmarks(cursor)
            FeedTab.SEARCH, FeedTab.PROFILE, FeedTab.SETTINGS -> Result.success(FeedPage(emptyList(), null))
        }
    }

    suspend fun searchTweets(
        rawQuery: String,
        product: SearchProduct = SearchProduct.TOP,
        cursor: String? = null
    ): Result<FeedPage> {
        val clean = rawQuery.trim()
        if (clean.isBlank()) return Result.success(FeedPage(emptyList(), null))
        val variables = relayTimelineVars(count = 20, cursor = cursor).apply {
            put("rawQuery", clean)
            put("product", product.apiValue)
            put("querySource", "typed_query")
            put("withMediaGridTweet", product == SearchProduct.MEDIA)
        }
        return executeGraphQlGet("SearchByRawQuery", variables).map { body ->
            XTweetParser.parseTimeline(
                body,
                prefs.videoMaxHeight,
                flattenModules = (product == SearchProduct.MEDIA)
            )
        }
    }

    private suspend fun executeHome(
        opName: String,
        cursor: String?,
        seenTweetIds: List<String> = emptyList()
    ): Result<FeedPage> {
        val variables = relayTimelineVars(count = 20, cursor = cursor).apply {
            // Only send requestContext="launch" on initial load; omit on bottom pagination
            // so X treats cursor requests as endless scroll rather than pull-to-refresh.
            if (cursor == null) {
                put("requestContext", "launch")
            }
            if (seenTweetIds.isNotEmpty()) {
                put("seenTweetIds", JSONArray(seenTweetIds.takeLast(40)))
            }
        }
        return executeGraphQlGet(opName, variables).map { body ->
            XTweetParser.parseTimeline(body, prefs.videoMaxHeight)
        }
    }

    private suspend fun executeBookmarks(cursor: String?): Result<FeedPage> {
        val variables = relayTimelineVars(count = 20, cursor = cursor)
        return executeGraphQlGet("BookmarkTimeline", variables).map { body ->
            XTweetParser.parseTimeline(body, prefs.videoMaxHeight)
        }
    }

    /** Dedicated short video feed: fast first batch when targetCount is small, full batch otherwise */
    suspend fun fetchVideoTimeline(
        startCursor: String?,
        pinnedTweetId: String? = null,
        seenTweetIds: List<String> = emptyList(),
        targetCount: Int = 20
    ): Result<FeedPage> {
        val collected = ArrayList<TweetItem>()
        val seen = HashSet<String>(seenTweetIds)

        var immersiveCursor: String? = startCursor
        var immersiveError: Throwable? = null
        var immersiveAttempts = 0
        val maxImmersiveHops = if (targetCount <= 6) 2 else 4

        // Keep paging immersiveTimelineQuery until we accumulate targetCount unique videos
        while (collected.size < targetCount && immersiveAttempts < maxImmersiveHops) {
            val immersiveVars = relayTimelineVars(count = 20, cursor = immersiveCursor).apply {
                put("pageName", "immersive_video")
                if (immersiveAttempts == 0 && !pinnedTweetId.isNullOrBlank()) {
                    put("pinnedTweetId", pinnedTweetId)
                }
            }
            val res = executeGraphQlGet("immersiveTimelineQuery", immersiveVars)
                .map { XTweetParser.parseTimeline(it, prefs.videoMaxHeight) }
            val page = res.getOrElse {
                immersiveError = it
                break
            }
            page.items.filter { it.primaryVideo != null }.forEach {
                if (seen.add(it.id)) collected.add(it)
            }
            val nextCursor = page.bottomCursor
            immersiveAttempts++
            if (nextCursor.isNullOrBlank() || nextCursor == immersiveCursor) {
                immersiveCursor = nextCursor
                break
            }
            immersiveCursor = nextCursor
        }

        if (collected.size >= targetCount) {
            return Result.success(FeedPage(collected, immersiveCursor))
        }

        // Top up from HomeTimeline if immersive feed returned fewer than 20 fresh videos
        var homeCursor: String? = null
        var homeAttempts = 0
        while (collected.size < targetCount && homeAttempts < 3) {
            val pageRes = executeHome("HomeTimeline", homeCursor, seen.toList())
            val page = pageRes.getOrElse {
                return if (collected.isNotEmpty()) Result.success(FeedPage(collected, immersiveCursor ?: homeCursor))
                else Result.failure(immersiveError ?: it)
            }
            page.items.filter { it.primaryVideo != null }.forEach {
                if (seen.add(it.id)) collected.add(it)
            }
            val nextHome = page.bottomCursor
            homeAttempts++
            if (nextHome.isNullOrBlank() || nextHome == homeCursor) break
            homeCursor = nextHome
        }
        return if (collected.isNotEmpty() || immersiveError == null) {
            Result.success(FeedPage(collected, immersiveCursor ?: homeCursor))
        } else {
            Result.failure(immersiveError!!)
        }
    }

    suspend fun fetchViewerProfile(forceRefresh: Boolean = false): Result<UserProfile> {
        if (!forceRefresh) cachedViewer?.let { return Result.success(it) }
        val viewerVars = JSONObject().put(
            "__relay_internal__pv__xclientsfeaturesappviewerisloggedinrelayprovider",
            true
        )
        val viewerRes = executeGraphQlGet("viewerQuery", viewerVars)
        return viewerRes.mapCatching { body ->
            val base = XTweetParser.parseViewerProfile(body)
                ?: throw IllegalStateException("无法获取当前用户信息")
            // Enrich with full profile (banner, bio, counts) via UserByScreenName
            val enriched = if (base.handle.isNotBlank()) {
                val fullVars = JSONObject()
                    .put("screenName", base.handle)
                    .put("withIdentity", false)
                    .put("__relay_internal__pv__xclientsfeaturesappviewerisloggedinrelayprovider", true)
                val fullRes = executeGraphQlGet("UserByScreenName", fullVars).getOrNull()
                fullRes?.let { XTweetParser.parseViewerProfile(it) } ?: base
            } else base
            cachedViewer = enriched
            enriched
        }
    }

    suspend fun fetchUserProfileByHandle(screenName: String): Result<UserProfile> {
        val clean = screenName.trim().trimStart('@')
        if (clean.isBlank()) return Result.failure(IllegalArgumentException("无效用户名"))
        val vars = JSONObject()
            .put("screenName", clean)
            .put("withIdentity", false)
            .put("__relay_internal__pv__xclientsfeaturesappviewerisloggedinrelayprovider", true)
        return executeGraphQlGet("UserByScreenName", vars).mapCatching { body ->
            XTweetParser.parseViewerProfile(body)
                ?: throw IllegalStateException("无法获取 @$clean 的资料")
        }
    }

    suspend fun fetchUserTabTimeline(
        screenName: String,
        tab: ProfileTab,
        cursor: String? = null
    ): Result<FeedPage> {
        val clean = screenName.trim().trimStart('@')
        val variables = relayTimelineVars(count = 20, cursor = cursor).apply {
            put("screenName", clean)
            if (tab == ProfileTab.POSTS) {
                put("sortByMostLiked", false)
            }
        }
        val opName = when (tab) {
            ProfileTab.POSTS -> "UserOriginalsTimeline"
            ProfileTab.REPLIES -> "UserRepliesTimeline"
            ProfileTab.REPOSTS -> "UserRepostsTimeline"
            ProfileTab.MEDIA_VIDEOS -> "UserVideoTimeline"
            ProfileTab.MEDIA_PHOTOS -> "UserPhotoTimeline"
        }
        val flatten = tab == ProfileTab.MEDIA_VIDEOS || tab == ProfileTab.MEDIA_PHOTOS
        return executeGraphQlGet(opName, variables).map { body ->
            XTweetParser.parseTimeline(body, prefs.videoMaxHeight, flattenModules = flatten)
        }
    }

    suspend fun fetchUserPosts(screenName: String, cursor: String? = null): Result<FeedPage> =
        fetchUserTabTimeline(screenName, ProfileTab.POSTS, cursor)

    suspend fun fetchUserLikes(userId: String, cursor: String? = null): Result<FeedPage> {
        val variables = relayTimelineVars(count = 20, cursor = cursor).apply {
            put("userId", userId)
        }
        return executeGraphQlGet("likesQuery", variables).map { body ->
            XTweetParser.parseTimeline(body, prefs.videoMaxHeight)
        }
    }

    suspend fun fetchTweetDetail(
        tweetId: String,
        rankingMode: String = "Relevance"
    ): Result<TweetDetailPage> {
        val variables = relayTimelineVars(count = 20, cursor = null).apply {
            put("focalTweetId", tweetId)
            put("withFocalTweet", true)
            put("rankingMode", rankingMode)
            put("withRuxInjections", false)
        }
        return executeGraphQlGet("TweetDetail", variables).map { body ->
            XTweetParser.parseTweetDetail(body, tweetId, prefs.videoMaxHeight)
        }
    }

    /** Fetch ONLY quote-tweets of this tweet (excludes plain retweets). */
    suspend fun fetchTweetQuotes(tweetId: String, cursor: String? = null): Result<FeedPage> {
        return searchTweets("quoted_tweet_id:$tweetId", SearchProduct.TOP, cursor)
    }

    suspend fun setFollowing(
        screenName: String,
        userId: String? = null,
        follow: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!prefs.isLoggedIn) {
            return@withContext Result.failure(IllegalStateException("AUTH_REQUIRED"))
        }
        val cleanHandle = screenName.trim().trimStart('@')
        val cleanId = userId?.trim().orEmpty()
        if (cleanHandle.isBlank() && cleanId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("缺少用户信息"))
        }
        ensureBootstrapIfNeeded()
        val endpoint = if (follow) "create.json" else "destroy.json"
        val path = "/i/api/1.1/friendships/$endpoint"
        val url = "https://x.com$path"
        val formBody = okhttp3.FormBody.Builder().apply {
            if (cleanId.isNotBlank()) add("user_id", cleanId)
            if (cleanHandle.isNotBlank()) add("screen_name", cleanHandle)
            add("include_profile_interstitial_type", "1")
            add("skip_status", "1")
        }.build()
        val req = buildAuthedRequest("POST", path, url)
            .post(formBody)
            .build()
        try {
            httpClient.client().newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("操作失败 (${resp.code})"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun setLiked(tweetId: String, like: Boolean): Result<Unit> {
        val op = if (like) "FavoriteTweet" else "likeButtonControlUnfavoriteMutation"
        val variables = JSONObject().put("tweetId", tweetId)
        return executeGraphQlPost(op, variables).map { Unit }
    }

    suspend fun setBookmarked(tweetId: String, bookmark: Boolean): Result<Unit> {
        val op = if (bookmark) "BookmarkAdd" else "BookmarkDelete"
        val variables = JSONObject().put("tweetId", tweetId)
        return executeGraphQlPost(op, variables).map { Unit }
    }

    private fun relayTimelineVars(count: Int, cursor: String?): JSONObject = JSONObject().apply {
        put("count", count)
        if (!cursor.isNullOrBlank()) put("cursor", cursor)
        put("__relay_internal__pv__xclientsfeaturesappviewerisloggedinrelayprovider", true)
        put("__relay_internal__pv__xclientsfeaturestweetcomponentssupplementaryframeenabledrelayprovider", false)
        put("__relay_internal__pv__replydownvoteenabledrelayprovider", false)
        put("__relay_internal__pv__xclientsfeaturestweetcomponentspostctapostctafetchenabledrelayprovider", false)
        put("__relay_internal__pv__xclientsfeaturestweetcomponentsgrokanalyzepostrelayprovider", false)
        put("__relay_internal__pv__xclientsfeaturestranslationgroktranslatedpostenabledrelayprovider", prefs.autoTranslate)
        put("__relay_internal__pv__xclientsfeaturestranslationnoteautotranslationenabledrelayprovider", prefs.autoTranslate)
        put("__relay_internal__pv__brandpartnerlabelenabledrelayprovider", false)
        put("__relay_internal__pv__brandpartnerreviewenabledrelayprovider", false)
        put("__relay_internal__pv__xclientsfeaturestweetcomponentsmediavideochaptersfetchenabledrelayprovider", false)
        put("__relay_internal__pv__brandpartnertaggingenabledrelayprovider", false)
        put("__relay_internal__pv__composerv2enabledrelayprovider", false)
        put("__relay_internal__pv__xclientsfeaturestweetliveeventpostcontextliveeventpostcontextenabledrelayprovider", false)
        put("__relay_internal__pv__xclientsfeaturestweetsportspostcontextenabledrelayprovider", false)
        put("__relay_internal__pv__timelineuserbioautotranslationrelayprovider", false)
    }

    private suspend fun executeGraphQlPost(
        opName: String,
        variables: JSONObject,
        retriedAfterBootstrap: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!prefs.isLoggedIn) {
            return@withContext Result.failure(IllegalStateException("AUTH_REQUIRED"))
        }
        ensureBootstrapIfNeeded()
        val queryId = prefs.getQueryIds()[opName]
            ?: PrefsStore.DEFAULT_QUERY_IDS[opName]
            ?: return@withContext Result.failure(IllegalStateException("Missing queryId: $opName"))

        val path = "/graphql/$queryId/$opName"
        val url = "https://api.x.com$path"
        val payload = JSONObject().apply {
            put("queryId", queryId)
            put("variables", variables)
        }.toString()

        val req = buildAuthedRequest("POST", path, url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        executeWithRetry(req, opName, retriedAfterBootstrap) {
            executeGraphQlPost(opName, variables, retriedAfterBootstrap = true)
        }
    }

    private suspend fun executeGraphQlGet(
        opName: String,
        variables: JSONObject,
        retriedAfterBootstrap: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!prefs.isLoggedIn) {
            return@withContext Result.failure(IllegalStateException("AUTH_REQUIRED"))
        }
        ensureBootstrapIfNeeded()
        val queryId = prefs.getQueryIds()[opName]
            ?: PrefsStore.DEFAULT_QUERY_IDS[opName]
            ?: return@withContext Result.failure(IllegalStateException("Missing queryId: $opName"))

        val path = "/graphql/$queryId/$opName"
        val httpUrl = "https://api.x.com$path".toHttpUrl().newBuilder()
            .addQueryParameter("variables", variables.toString())
            .build()

        val req = buildAuthedRequest("GET", path, httpUrl.toString())
            .get()
            .build()

        executeWithRetry(req, opName, retriedAfterBootstrap) {
            executeGraphQlGet(opName, variables, retriedAfterBootstrap = true)
        }
    }

    private suspend fun ensureBootstrapIfNeeded() {
        if (prefs.schemaUpdatedAt == 0L || txGenerator == null) {
            bootstrap.refresh()
            prefs.loadTxSeed()?.let { txGenerator = XClientTransaction(it) }
        }
    }

    private suspend fun executeWithRetry(
        req: Request,
        opName: String,
        alreadyRetried: Boolean,
        retryCall: suspend () -> Result<String>
    ): Result<String> {
        return try {
            httpClient.client().newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    Result.success(body)
                } else if ((resp.code == 404 || resp.code == 400) && !alreadyRetried) {
                    bootstrap.refresh()
                    prefs.loadTxSeed()?.let { txGenerator = XClientTransaction(it) }
                    retryCall()
                } else if (resp.code == 401 || resp.code == 403) {
                    Result.failure(IllegalStateException("鉴权失效 (${resp.code})，请重新登录"))
                } else {
                    Result.failure(IllegalStateException("$opName HTTP ${resp.code}"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildAuthedRequest(method: String, path: String, fullUrl: String): Request.Builder {
        val builder = Request.Builder()
            .url(fullUrl)
            .header("Authorization", "Bearer $WEB_BEARER_TOKEN")
            .header("Cookie", "auth_token=${prefs.authToken}; ct0=${prefs.ct0}")
            .header("x-csrf-token", prefs.ct0)
            .header("x-twitter-auth-type", "OAuth2Session")
            .header("x-twitter-active-user", "yes")
            .header("x-twitter-client-language", "zh-cn")
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://x.com/")
            .header("Origin", "https://x.com")
            .header("Accept", "*/*")

        txGenerator?.let { gen ->
            try {
                val txId = gen.generate(method, path)
                if (txId.isNotBlank()) {
                    builder.header("x-client-transaction-id", txId)
                }
            } catch (_: Exception) {
            }
        }
        return builder
    }

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

        private const val WEB_BEARER_TOKEN =
            "AAAAAAAAAAAAAAAAAAAAANRILgAAAAAAnNwIzUejRCOuH5E6I8xnZz4puTs%3D1Zv7ttfk8LF81IUq16cHjhLTvJu4FA33AGWWjCpTnA"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
