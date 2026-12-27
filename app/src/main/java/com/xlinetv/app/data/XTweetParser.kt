package com.xlinetv.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Lightweight org.json GraphQL parser (zero reflection overhead for Android 5.0 TVs).
 * Recursively locates URT `instructions` across all 2026 x-web Relay queries:
 * HomeTimeline, HomeLatestTimelineQuery, BookmarkTimeline, UserOriginalsTimeline, likesQuery,
 * immersiveTimelineQuery, and repliesQuery.
 */
object XTweetParser {

    fun parseTimeline(json: String, maxVideoHeight: Int = 720, flattenModules: Boolean = false): FeedPage {
        val root = JSONObject(json)
        val data = root.optJSONObject("data") ?: return FeedPage(emptyList(), null)
        val instructions = findInstructions(data) ?: return FeedPage(emptyList(), null)
        return extractFromInstructions(instructions, maxVideoHeight, flattenModules = flattenModules)
    }

    fun parseTweetDetail(json: String, focalTweetId: String, maxVideoHeight: Int = 720): TweetDetailPage {
        val root = JSONObject(json)
        val data = root.optJSONObject("data") ?: return TweetDetailPage(null, emptyList())
        val instructions = findInstructions(data)
        if (instructions != null) {
            val page = extractFromInstructions(
                instructions,
                maxVideoHeight,
                flattenModules = true,
                detailFocalId = focalTweetId
            )
            val focalIdx = page.items.indexOfFirst { it.id == focalTweetId }
            val focal = if (focalIdx >= 0) page.items[focalIdx] else page.items.firstOrNull()
            val focalHandle = focal?.authorHandle?.trim().orEmpty()
            val focalConvId = focal?.conversationId?.trim().orEmpty()
            // Strictly keep ONLY tweets AFTER focalTweetId as replies, and drop unrelated Discover-more tweets
            val replies = if (focalIdx >= 0) {
                page.items.drop(focalIdx + 1)
                    .filter { r ->
                        val rc = r.conversationId.trim()
                        focalConvId.isBlank() || rc.isBlank() || rc == focalConvId
                    }
                    .map { r ->
                        if (focalHandle.isNotBlank() && r.authorHandle.equals(focalHandle, ignoreCase = true)) {
                            r.copy(isFocalAuthorReply = true)
                        } else r
                    }
            } else emptyList()
            return TweetDetailPage(focal, replies)
        }
        val single = parseTweetResult(
            data.optJSONObject("tweetResult")?.optJSONObject("result")
                ?: data.optJSONObject("tweet_result")?.optJSONObject("result"),
            maxVideoHeight
        )
        return TweetDetailPage(single, emptyList())
    }

    fun parseViewerProfile(json: String): UserProfile? {
        val root = JSONObject(json)
        val data = root.optJSONObject("data") ?: return null
        val userObj = data.optJSONObject("viewer")
            ?.optJSONObject("user_results")
            ?.optJSONObject("result")
            ?: data.optJSONObject("viewer_v2")
                ?.optJSONObject("user_results")
                ?.optJSONObject("result")
            ?: data.optJSONObject("user_result_by_screen_name")
                ?.optJSONObject("result")
            ?: data.optJSONObject("user_result_by_rest_id")
                ?.optJSONObject("result")
            ?: return null
        return parseUserObject(userObj)
    }

    private fun parseUserObject(userResult: JSONObject): UserProfile? {
        val restId = userResult.optString("rest_id")
        val legacy = userResult.optJSONObject("legacy")
        val core = userResult.optJSONObject("core")

        val name = core?.optString("name")?.takeIf { it.isNotBlank() }
            ?: legacy?.optString("name").orEmpty()
        val handle = core?.optString("screen_name")?.takeIf { it.isNotBlank() }
            ?: legacy?.optString("screen_name").orEmpty()
        if (name.isBlank() && handle.isBlank()) return null

        val avatar = userResult.optJSONObject("avatar")?.optString("image_url")?.takeIf { it.isNotBlank() }
            ?: legacy?.optString("profile_image_url_https").orEmpty()
        val hiResAvatar = avatar.replace("_normal.", "_400x400.").replace("_bigger.", "_400x400.")
        val banner = userResult.optJSONObject("profile_banner")?.optString("image_url")?.takeIf { it.isNotBlank() }
            ?: legacy?.optString("profile_banner_url").orEmpty()
        val bio = userResult.optJSONObject("profile_bio")?.optString("description")?.takeIf { it.isNotBlank() }
            ?: legacy?.optString("description").orEmpty()
        val verified = userResult.optBoolean("is_blue_verified", false) ||
            (userResult.optJSONObject("verification")?.optBoolean("is_blue_verified", false) == true) ||
            (legacy?.optBoolean("verified", false) == true)
        val relCounts = userResult.optJSONObject("relationship_counts")
        val following = relCounts?.optInt("following", -1)?.takeIf { it >= 0 }
            ?: legacy?.optInt("friends_count", 0) ?: 0
        val followers = relCounts?.optInt("followers", -1)?.takeIf { it >= 0 }
            ?: legacy?.optInt("followers_count", 0) ?: 0
        val isFollowing = userResult.optJSONObject("relationship_perspectives")?.optBoolean("following", false) == true ||
            legacy?.optBoolean("following", false) == true

        return UserProfile(
            restId = restId,
            name = name.ifBlank { handle },
            handle = handle,
            avatarUrl = hiResAvatar,
            bannerUrl = banner,
            bio = bio,
            isVerified = verified,
            followingCount = following,
            followersCount = followers,
            isFollowing = isFollowing
        )
    }

    private fun findInstructions(node: Any?): JSONArray? {
        when (node) {
            is JSONObject -> {
                val direct = node.optJSONArray("instructions")
                if (direct != null) return direct
                val keys = node.keys()
                while (keys.hasNext()) {
                    val found = findInstructions(node.opt(keys.next()))
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findInstructions(node.opt(i))
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun extractFromInstructions(
        instructions: JSONArray,
        maxVideoHeight: Int,
        flattenModules: Boolean = false,
        detailFocalId: String? = null
    ): FeedPage {
        val tweets = ArrayList<TweetItem>()
        val seenIds = HashSet<String>()
        var bottomCursor: String? = null
        var passedFocal = false
        var hitDiscoverMore = false

        for (i in 0 until instructions.length()) {
            if (hitDiscoverMore) break
            val inst = instructions.optJSONObject(i) ?: continue
            val entryList = ArrayList<JSONObject>()
            val entries = inst.optJSONArray("entries") ?: inst.optJSONArray("moduleItems")
            if (entries != null) {
                for (j in 0 until entries.length()) {
                    entries.optJSONObject(j)?.let { entryList.add(it) }
                }
            }
            // 2026 x-web Relay uses TimelineReplaceEntry { entry: { ... } } to deliver page 2+ bottom cursors
            inst.optJSONObject("entry")?.let { entryList.add(it) }

            for (entry in entryList) {
                val entryId = entry.optString("entryId")
                val content = entry.optJSONObject("content") ?: entry.optJSONObject("item") ?: continue

                // In TweetDetail: stop immediately once X starts appending "Discover more" / related recommended tweets!
                if (detailFocalId != null && passedFocal && isDiscoverOrRelatedEntry(entryId, content)) {
                    hitDiscoverMore = true
                    break
                }

                val cursorVal = extractBottomCursor(content, entryId)
                if (cursorVal != null) {
                    bottomCursor = cursorVal
                    continue
                }
                if (isAnyCursor(content, entryId)) {
                    continue
                }

                if (isPromotedOrNoise(entryId, content)) {
                    continue
                }

                val directTweet = content.optJSONObject("itemContent")
                    ?.optJSONObject("tweet_results")
                    ?.optJSONObject("result")
                    ?: content.optJSONObject("content")
                        ?.optJSONObject("tweet_results")
                        ?.optJSONObject("result")

                if (directTweet != null) {
                    val item = parseTweetResult(directTweet, maxVideoHeight)
                    if (item != null && seenIds.add(item.id)) {
                        tweets.add(item)
                        if (detailFocalId != null && item.id == detailFocalId) {
                            passedFocal = true
                        }
                    }
                    continue
                }

                val moduleItems = content.optJSONArray("items")
                if (moduleItems != null) {
                    val chain = ArrayList<TweetItem>()
                    for (k in 0 until moduleItems.length()) {
                        val modEntry = moduleItems.optJSONObject(k) ?: continue
                        val modEntryId = modEntry.optString("entryId")
                        val modItem = modEntry.optJSONObject("item") ?: continue

                        val modCursor = extractBottomCursor(modItem, modEntryId)
                        if (modCursor != null) {
                            bottomCursor = modCursor
                            continue
                        }
                        if (isPromotedOrNoise(modEntryId, modItem)) continue

                        val modTweet = modItem.optJSONObject("itemContent")
                            ?.optJSONObject("tweet_results")
                            ?.optJSONObject("result")
                            ?: modItem.optJSONObject("content")
                                ?.optJSONObject("tweet_results")
                                ?.optJSONObject("result")
                        val parsed = parseTweetResult(modTweet, maxVideoHeight)
                        if (parsed != null && seenIds.add(parsed.id)) {
                            chain.add(parsed)
                            if (detailFocalId != null && parsed.id == detailFocalId) {
                                passedFocal = true
                            }
                        }
                    }
                    if (chain.isEmpty()) continue
                    val displayType = content.optString("displayType")
                        .ifBlank { content.optString("display_type") }
                    val isGridModule = displayType.contains("Grid", ignoreCase = true) ||
                        entryId.contains("profile-grid", ignoreCase = true) ||
                        entryId.contains("media", ignoreCase = true)
                    if (flattenModules || isGridModule || chain.size == 1) {
                        if (!isGridModule && chain.size > 1) {
                            chain.forEachIndexed { idx, t ->
                                tweets.add(
                                    t.copy(
                                        isThreadChild = idx > 0,
                                        hasThreadBelow = idx < chain.lastIndex
                                    )
                                )
                            }
                        } else {
                            tweets.addAll(chain)
                        }
                    } else {
                        tweets.add(chain[0].copy(connectedReply = chain[1]))
                    }
                }
            }
        }
        return FeedPage(tweets, bottomCursor)
    }

    private fun extractBottomCursor(content: JSONObject, entryId: String): String? {
        val candidates = listOfNotNull(
            content,
            content.optJSONObject("content"),
            content.optJSONObject("itemContent")
        )
        for (node in candidates) {
            val typeName = node.optString("__typename").ifBlank { node.optString("entryType") }
            val cursorType = node.optString("cursor_type").ifBlank { node.optString("cursorType") }
            val value = node.optString("value").takeIf { it.isNotBlank() } ?: continue
            val isBottom = cursorType.equals("Bottom", ignoreCase = true) ||
                (typeName.contains("Cursor", ignoreCase = true) && entryId.contains("cursor-bottom", ignoreCase = true))
            if (isBottom) return value
        }
        return null
    }

    private fun isAnyCursor(content: JSONObject, entryId: String): Boolean {
        if (entryId.contains("cursor-top", ignoreCase = true) || entryId.contains("cursor-bottom", ignoreCase = true)) {
            return true
        }
        val candidates = listOfNotNull(
            content,
            content.optJSONObject("content"),
            content.optJSONObject("itemContent")
        )
        return candidates.any { node ->
            val t = node.optString("__typename").ifBlank { node.optString("entryType") }
            t.contains("Cursor", ignoreCase = true) ||
                node.optString("cursor_type").isNotBlank() ||
                node.optString("cursorType").isNotBlank()
        }
    }

    private fun isDiscoverOrRelatedEntry(entryId: String, content: JSONObject): Boolean {
        val lower = entryId.lowercase(Locale.ENGLISH)
        if (lower.contains("discover") ||
            lower.contains("related") ||
            lower.contains("semantic_core") ||
            lower.contains("tweetdetailrelated") ||
            lower.contains("more-tweets") ||
            lower.startsWith("who-to-follow")
        ) {
            return true
        }
        val itemContent = content.optJSONObject("itemContent") ?: content.optJSONObject("content")
        val headerText = itemContent?.optString("text").orEmpty()
            .ifBlank { itemContent?.optJSONObject("header")?.optString("text").orEmpty() }
        if (headerText.contains("Discover more", ignoreCase = true) ||
            headerText.contains("更多发现") ||
            headerText.contains("发现更多")
        ) {
            return true
        }
        return false
    }

    private fun isPromotedOrNoise(entryId: String, content: JSONObject): Boolean {
        if (entryId.contains("promoted", ignoreCase = true) || entryId.startsWith("who-to-follow")) {
            return true
        }
        val innerContent = content.optJSONObject("content")
        val itemContent = content.optJSONObject("itemContent")
        return innerContent?.optJSONObject("promoted_metadata") != null ||
            innerContent?.optJSONObject("promotedMetadata") != null ||
            itemContent?.optJSONObject("promoted_metadata") != null ||
            itemContent?.optJSONObject("promotedMetadata") != null
    }

    internal fun parseTweetResult(rawResult: JSONObject?, maxVideoHeight: Int): TweetItem? {
        if (rawResult == null) return null
        val result = when (rawResult.optString("__typename")) {
            "TweetWithVisibilityResults" -> rawResult.optJSONObject("tweet") ?: return null
            "TweetTombstone" -> return null
            else -> rawResult
        }

        val legacy = result.optJSONObject("legacy")
        val details = result.optJSONObject("details")
        val counts = result.optJSONObject("counts")
        val perspective = result.optJSONObject("perspective")

        // Retweet unwrapping: 2026 Relay `retweeted_status_results` OR legacy `retweeted_status_result`
        val retweetedResult = result.optJSONObject("retweeted_status_results")?.optJSONObject("result")
            ?: legacy?.optJSONObject("retweeted_status_result")?.optJSONObject("result")
        if (retweetedResult != null) {
            val retweeterName = extractUser(result)?.name
            val inner = parseTweetResult(retweetedResult, maxVideoHeight) ?: return null
            return inner.copy(retweetedBy = retweeterName)
        }

        val id = result.optString("rest_id")
            .ifBlank { legacy?.optString("id_str").orEmpty() }
            .ifBlank { result.optString("id") }
        if (id.isBlank()) return null

        val user = extractUser(result) ?: return null
        val (authorId, authorName, authorHandle, avatarUrl, isVerified, authorFollowing) = user

        val noteText = result.optJSONObject("note_tweet")
            ?.optJSONObject("note_tweet_results")
            ?.optJSONObject("result")
            ?.optString("text")
            ?.takeIf { it.isNotBlank() }

        val rawText = noteText
            ?: details?.optString("full_text")?.takeIf { it.isNotBlank() }
            ?: legacy?.optString("full_text")?.takeIf { it.isNotBlank() }
            ?: ""

        val media = parseMedia(result, legacy, maxVideoHeight)
        val cleanText = cleanTweetText(rawText, result, legacy, hasMedia = media.isNotEmpty())

        val quotedRaw = result.optJSONObject("quoted_tweet_results")?.optJSONObject("result")
            ?: result.optJSONObject("quoted_status_result")?.optJSONObject("result")
        val quoted = parseQuote(quotedRaw, maxVideoHeight)
        val links = parseLinks(result, legacy, cleanText, quoted?.id)

        val createdAtMs = details?.optLong("created_at_ms", 0L)?.takeIf { it > 0L }
            ?: result.optLong("created_at_ms", 0L).takeIf { it > 0L }
            ?: parseTwitterDateMs(legacy?.optString("created_at"))
        val relativeTime = if (createdAtMs > 0L) {
            formatRelativeTimeMs(createdAtMs)
        } else {
            ""
        }

        val liked = perspective?.optBoolean("favorited", false)
            ?: legacy?.optBoolean("favorited", false)
            ?: false
        val bookmarked = perspective?.optBoolean("bookmarked", false)
            ?: legacy?.optBoolean("bookmarked", false)
            ?: false
        val likeCount = counts?.optInt("favorite_count", 0)
            ?: legacy?.optInt("favorite_count", 0)
            ?: 0
        val replyCount = counts?.optInt("reply_count", 0)
            ?: legacy?.optInt("reply_count", 0)
            ?: 0
        val retweetCount = counts?.optInt("retweet_count", 0)
            ?: legacy?.optInt("retweet_count", 0)
            ?: 0
        val bookmarkCount = counts?.optInt("bookmark_count", 0)
            ?: legacy?.optInt("bookmark_count", 0)
            ?: 0
        val quoteCount = counts?.optInt("quote_count", 0)
            ?: legacy?.optInt("quote_count", 0)
            ?: 0
        val viewCount = result.optJSONObject("views")?.optString("count")?.toLongOrNull()
            ?: result.optJSONObject("views")?.optLong("count", 0L)?.takeIf { it > 0L }
            ?: counts?.optLong("view_count", 0L)?.takeIf { it > 0L }
            ?: 0L

        val grokTrans = result.optJSONObject("grok_translated_post_with_availability")
        val grokData = grokTrans?.optJSONObject("data")
        val rawNativeTrans = grokData?.optString("translation")?.takeIf { it.isNotBlank() }
            ?: grokData?.optString("preview_translation")?.takeIf { it.isNotBlank() }
        val nativeTranslation = rawNativeTrans
            ?.replace(Regex("""\r\n?"""), "\n")
            ?.replace(Regex("""\n[ \t]*\n+"""), "\n")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val transSource = grokData?.optString("localized_source_language")?.takeIf { it.isNotBlank() }

        val convId = details?.optString("conversation_id_str")?.takeIf { it.isNotBlank() }
            ?: legacy?.optString("conversation_id_str")?.takeIf { it.isNotBlank() }
            ?: result.optString("conversation_id_str").takeIf { it.isNotBlank() }
            ?: ""

        return TweetItem(
            id = id,
            authorId = authorId,
            authorName = authorName.ifBlank { authorHandle },
            authorHandle = authorHandle,
            authorAvatarUrl = avatarUrl,
            authorFollowing = authorFollowing,
            isVerified = isVerified,
            createdAtRelative = relativeTime,
            createdAtMs = createdAtMs,
            text = cleanText,
            translatedText = nativeTranslation,
            translationSource = transSource,
            media = media,
            links = links,
            quoted = quoted,
            liked = liked,
            bookmarked = bookmarked,
            likeCount = likeCount,
            replyCount = replyCount,
            retweetCount = retweetCount,
            bookmarkCount = bookmarkCount,
            quoteCount = quoteCount,
            viewCount = viewCount,
            conversationId = convId
        )
    }

    private data class UserMeta(
        val id: String,
        val name: String,
        val handle: String,
        val avatarUrl: String,
        val verified: Boolean,
        val following: Boolean
    )

    private fun extractUser(result: JSONObject): UserMeta? {
        val userResult = result.optJSONObject("core")
            ?.optJSONObject("user_results")
            ?.optJSONObject("result")
            ?: return null
        val userLegacy = userResult.optJSONObject("legacy")
        val core = userResult.optJSONObject("core")

        val userId = userResult.optString("rest_id").ifBlank { userLegacy?.optString("id_str", "").orEmpty() }
        val name = core?.optString("name")?.takeIf { it.isNotBlank() }
            ?: userLegacy?.optString("name", "").orEmpty()
        val handle = core?.optString("screen_name")?.takeIf { it.isNotBlank() }
            ?: userLegacy?.optString("screen_name", "").orEmpty()
        val rawAvatar = userResult.optJSONObject("avatar")?.optString("image_url")?.takeIf { it.isNotBlank() }
            ?: userResult.optJSONObject("dark_avatar")?.optString("image_url")?.takeIf { it.isNotBlank() }
            ?: userLegacy?.optString("profile_image_url_https", "").orEmpty()
        val avatar = rawAvatar.replace("_normal.", "_bigger.")
        val verified = userResult.optBoolean("is_blue_verified", false) ||
            (userLegacy?.optBoolean("verified", false) == true)
        val following = userResult.optJSONObject("relationship_perspectives")?.optBoolean("following", false) == true ||
            userLegacy?.optBoolean("following", false) == true
        return UserMeta(userId, name, handle, avatar, verified, following)
    }

    private fun parseMedia(result: JSONObject, legacy: JSONObject?, maxVideoHeight: Int): List<MediaItem> {
        val mediaArray = result.optJSONArray("media_entities2")
            ?: result.optJSONObject("details")?.optJSONArray("media_entities2")
            ?: legacy?.optJSONObject("extended_entities")?.optJSONArray("media")
            ?: legacy?.optJSONObject("entities")?.optJSONArray("media")
            ?: return emptyList()

        val list = ArrayList<MediaItem>(mediaArray.length())
        for (i in 0 until mediaArray.length()) {
            val m = mediaArray.optJSONObject(i) ?: continue
            val typeStr = m.optString("type").lowercase(Locale.ENGLISH)
            val thumb = m.optString("media_url_https")
            val info = m.optJSONObject("original_info")
            val w = info?.optInt("width", 16)?.coerceAtLeast(1) ?: 16
            val h = info?.optInt("height", 9)?.coerceAtLeast(1) ?: 9
            val vInfo = m.optJSONObject("video_info")

            if (vInfo != null || typeStr == "video" || typeStr == "animated_gif") {
                val durationMs = vInfo?.optLong("duration_millis", 0L) ?: 0L
                val variants = vInfo?.optJSONArray("variants") ?: continue
                val bestUrl = selectBestH264Stream(variants, maxVideoHeight) ?: continue
                val isGif = typeStr == "animated_gif" || (durationMs == 0L && typeStr.contains("gif"))
                list.add(
                    MediaItem(
                        type = if (isGif) MediaType.GIF else MediaType.VIDEO,
                        thumbnailUrl = thumb,
                        mediaUrl = bestUrl,
                        width = w,
                        height = h,
                        durationMs = durationMs
                    )
                )
            } else if (thumb.isNotBlank()) {
                val medium = if (thumb.contains("?")) thumb else "$thumb?format=jpg&name=medium"
                val large = if (thumb.contains("?")) thumb else "$thumb?format=jpg&name=large"
                list.add(
                    MediaItem(
                        type = MediaType.PHOTO,
                        thumbnailUrl = medium,
                        mediaUrl = large,
                        width = w,
                        height = h
                    )
                )
            }
        }
        return list
    }

    internal fun selectBestH264Stream(variants: JSONArray, maxVideoHeight: Int): String? {
        data class Candidate(val url: String, val bitrate: Int, val height: Int)

        val mp4s = ArrayList<Candidate>()
        var hlsFallback: String? = null
        val dimRegex = Regex("""/(\d+)x(\d+)/""")

        for (i in 0 until variants.length()) {
            val v = variants.optJSONObject(i) ?: continue
            val contentType = v.optString("content_type")
            val url = v.optString("url")
            if (url.isBlank()) continue
            if (contentType == "video/mp4") {
                val bitrate = v.optInt("bitrate", 0)
                val match = dimRegex.find(url)
                val w = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val h = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                val shortSide = if (w > 0 && h > 0) minOf(w, h) else 720
                mp4s.add(Candidate(url, bitrate, shortSide))
            } else if (contentType == "application/x-mpegURL" && hlsFallback == null) {
                hlsFallback = url
            }
        }

        if (mp4s.isEmpty()) return hlsFallback
        // maxVideoHeight <= 0 means 原画 (Original / uncapped highest bitrate stream)
        val pool = if (maxVideoHeight <= 0) {
            mp4s
        } else {
            val withinCap = mp4s.filter { it.height <= maxVideoHeight }
            if (withinCap.isNotEmpty()) withinCap else mp4s
        }
        val chosen = pool.maxByOrNull { it.bitrate }
        return chosen?.url ?: hlsFallback
    }

    private fun parseQuote(rawResult: JSONObject?, maxVideoHeight: Int): QuoteTweet? {
        val parsed = parseTweetResult(rawResult, maxVideoHeight) ?: return null
        return QuoteTweet(
            id = parsed.id,
            authorName = parsed.authorName,
            authorHandle = parsed.authorHandle,
            authorAvatarUrl = parsed.authorAvatarUrl,
            isVerified = parsed.isVerified,
            text = parsed.text,
            translatedText = parsed.translatedText,
            thumbnailUrl = parsed.media.firstOrNull()?.thumbnailUrl,
            media = parsed.media
        )
    }

    private fun parseLinks(
        result: JSONObject,
        legacy: JSONObject?,
        cleanText: String,
        quotedId: String?
    ): List<TweetLink> {
        val out = ArrayList<TweetLink>()
        val seen = HashSet<String>()

        fun addLink(rawUrl: String, display: String) {
            val u = rawUrl.trim()
            if (u.isBlank() || (!u.startsWith("http://") && !u.startsWith("https://"))) return
            if (!quotedId.isNullOrBlank() && u.contains("/status/$quotedId")) return
            if (seen.add(u)) {
                val label = display.trim().ifBlank {
                    u.removePrefix("https://").removePrefix("http://").removeSuffix("/")
                }
                out.add(TweetLink(url = u, displayUrl = label))
            }
        }

        val urls = legacy?.optJSONObject("entities")?.optJSONArray("urls")
            ?: result.optJSONObject("details")?.optJSONArray("url_entities")
        if (urls != null) {
            for (i in 0 until urls.length()) {
                val obj = urls.optJSONObject(i) ?: continue
                val expanded = obj.optString("expanded_url").ifBlank { obj.optString("url") }
                val display = obj.optString("display_url").ifBlank { expanded }
                addLink(expanded, display)
            }
        }

        // Fallback: extract any bare https?:// links remaining in cleanText
        BARE_URL_REGEX.findAll(cleanText).forEach { m ->
            val raw = m.value.trimEnd('.', ',', ')', ']', '>', '。', '，', '！', '？')
            addLink(raw, raw.removePrefix("https://").removePrefix("http://"))
        }
        return out
    }

    private val BARE_URL_REGEX = Regex("""https?://[^\s<>"]+""")

    private fun cleanTweetText(
        raw: String,
        result: JSONObject,
        legacy: JSONObject?,
        hasMedia: Boolean
    ): String {
        var text = raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

        val urls = legacy?.optJSONObject("entities")?.optJSONArray("urls")
            ?: result.optJSONObject("details")?.optJSONArray("url_entities")
        if (urls != null) {
            for (i in 0 until urls.length()) {
                val u = urls.optJSONObject(i) ?: continue
                val shortUrl = u.optString("url")
                val display = u.optString("display_url")
                if (shortUrl.isNotBlank() && display.isNotBlank()) {
                    text = text.replace(shortUrl, display)
                }
            }
        }
        if (hasMedia) {
            val mediaUrls = legacy?.optJSONObject("entities")?.optJSONArray("media")
                ?: result.optJSONArray("media_entities2")
            if (mediaUrls != null) {
                for (i in 0 until mediaUrls.length()) {
                    val shortUrl = mediaUrls.optJSONObject(i)?.optString("url").orEmpty()
                    if (shortUrl.isNotBlank()) {
                        text = text.replace(shortUrl, "")
                    }
                }
            }
            // Also strip trailing bare t.co media link when media card is shown
            text = text.replace(Regex("""\s*https://t\.co/[A-Za-z0-9]+$"""), "")
        }
        return text
            .replace(Regex("""\r\n?"""), "\n")
            .replace(Regex("""\n[ \t]*\n+"""), "\n")
            .trim()
    }

    internal fun formatRelativeTimeMs(ts: Long): String {
        val diffSec = ((System.currentTimeMillis() - ts) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 60 -> "刚刚"
            diffSec < 3600 -> "${diffSec / 60}分钟"
            diffSec < 86400 -> "${diffSec / 3600}小时"
            diffSec < 86400 * 30 -> "${diffSec / 86400}天"
            diffSec < 86400 * 365 -> "${diffSec / (86400 * 30)}月"
            else -> "${diffSec / (86400 * 365)}年"
        }
    }

    internal fun parseTwitterDateMs(twitterDate: String?): Long {
        if (twitterDate.isNullOrBlank()) return 0L
        return try {
            val sdf = SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            sdf.parse(twitterDate)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    internal fun formatRelativeTime(twitterDate: String?): String {
        val ts = parseTwitterDateMs(twitterDate)
        return if (ts > 0L) formatRelativeTimeMs(ts) else ""
    }
}
