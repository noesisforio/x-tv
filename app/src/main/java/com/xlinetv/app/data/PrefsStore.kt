package com.xlinetv.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class PrefsStore(context: Context) {

    private val sp = context.getSharedPreferences("xline_tv_prefs", Context.MODE_PRIVATE)

    var authToken: String
        get() = sp.getString(KEY_AUTH_TOKEN, "").orEmpty()
        set(value) = sp.edit().putString(KEY_AUTH_TOKEN, value.trim()).apply()

    var ct0: String
        get() = sp.getString(KEY_CT0, "").orEmpty()
        set(value) = sp.edit().putString(KEY_CT0, value.trim()).apply()

    val isLoggedIn: Boolean
        get() = authToken.isNotBlank() && ct0.isNotBlank()

    fun clearAuth() {
        sp.edit().remove(KEY_AUTH_TOKEN).remove(KEY_CT0).apply()
    }

    var proxyConfig: ProxyConfig
        get() = ProxyConfig(
            mode = ProxyMode.fromString(sp.getString(KEY_PROXY_MODE, ProxyMode.DIRECT.name)),
            host = sp.getString(KEY_PROXY_HOST, "").orEmpty(),
            port = sp.getInt(KEY_PROXY_PORT, 0)
        )
        set(value) {
            sp.edit()
                .putString(KEY_PROXY_MODE, value.mode.name)
                .putString(KEY_PROXY_HOST, value.host.trim())
                .putInt(KEY_PROXY_PORT, value.port)
                .apply()
        }

    /** Default 720p for smooth hardware decode on Android 5.0 1GB TVs; optional 1080p */
    var videoMaxHeight: Int
        get() = sp.getInt(KEY_VIDEO_MAX_HEIGHT, 720)
        set(value) = sp.edit().putInt(KEY_VIDEO_MAX_HEIGHT, value).apply()

    var videoAutoPlayNext: Boolean
        get() = sp.getBoolean(KEY_VIDEO_AUTOPLAY_NEXT, true)
        set(value) = sp.edit().putBoolean(KEY_VIDEO_AUTOPLAY_NEXT, value).apply()

    var autoTranslate: Boolean
        get() = sp.getBoolean(KEY_AUTO_TRANSLATE, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_TRANSLATE, value).apply()

    var useBuiltInBrowser: Boolean
        get() = sp.getBoolean(KEY_USE_BUILTIN_BROWSER, true)
        set(value) = sp.edit().putBoolean(KEY_USE_BUILTIN_BROWSER, value).apply()

    fun getRecentSearches(): List<String> {
        val raw = sp.getString(KEY_RECENT_SEARCHES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addRecentSearch(query: String) {
        val clean = query.trim()
        if (clean.isBlank()) return
        val next = ArrayList<String>()
        next.add(clean)
        getRecentSearches().forEach { old ->
            if (!old.equals(clean, ignoreCase = true) && next.size < 15) {
                next.add(old)
            }
        }
        sp.edit().putString(KEY_RECENT_SEARCHES, JSONArray(next).toString()).apply()
    }

    fun removeRecentSearch(query: String) {
        val next = getRecentSearches().filterNot { it.equals(query, ignoreCase = true) }
        sp.edit().putString(KEY_RECENT_SEARCHES, JSONArray(next).toString()).apply()
    }

    fun clearRecentSearches() {
        sp.edit().remove(KEY_RECENT_SEARCHES).apply()
    }

    fun getQueryIds(): Map<String, String> {
        val raw = sp.getString(KEY_QUERY_IDS, null) ?: return DEFAULT_QUERY_IDS
        return try {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, String>(DEFAULT_QUERY_IDS)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (v.isNotBlank()) map[k] = v
            }
            map
        } catch (_: Exception) {
            DEFAULT_QUERY_IDS
        }
    }

    fun saveQueryIds(map: Map<String, String>) {
        val obj = JSONObject()
        map.forEach { (k, v) -> if (v.isNotBlank()) obj.put(k, v) }
        sp.edit()
            .putString(KEY_QUERY_IDS, obj.toString())
            .putLong(KEY_SCHEMA_UPDATED_AT, System.currentTimeMillis())
            .apply()
    }

    val schemaUpdatedAt: Long
        get() = sp.getLong(KEY_SCHEMA_UPDATED_AT, 0L)

    fun saveTxSeed(
        siteVerification: String,
        animPaths: List<String>,
        rowIndex: Int,
        keyByteIndices: List<Int>
    ) {
        val obj = JSONObject().apply {
            put("v", siteVerification)
            put("r", rowIndex)
            put("a", JSONArray(animPaths))
            put("k", JSONArray(keyByteIndices))
        }
        sp.edit().putString(KEY_TX_SEED, obj.toString()).apply()
    }

    fun loadTxSeed(): TxSeed? {
        val raw = sp.getString(KEY_TX_SEED, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val v = obj.optString("v")
            val r = obj.optInt("r", -1)
            val aArr = obj.optJSONArray("a") ?: return null
            val kArr = obj.optJSONArray("k") ?: return null
            val anims = List(aArr.length()) { aArr.optString(it) }.filter { it.isNotBlank() }
            val indices = List(kArr.length()) { kArr.optInt(it) }
            if (v.isBlank() || r < 0 || anims.isEmpty() || indices.isEmpty()) null
            else TxSeed(v, anims, r, indices)
        } catch (_: Exception) {
            null
        }
    }

    data class TxSeed(
        val siteVerification: String,
        val animPaths: List<String>,
        val rowIndex: Int,
        val keyByteIndices: List<Int>
    )

    companion object {
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_CT0 = "ct0"
        private const val KEY_PROXY_MODE = "proxy_mode"
        private const val KEY_PROXY_HOST = "proxy_host"
        private const val KEY_PROXY_PORT = "proxy_port"
        private const val KEY_VIDEO_MAX_HEIGHT = "video_max_height"
        private const val KEY_VIDEO_AUTOPLAY_NEXT = "video_autoplay_next"
        private const val KEY_AUTO_TRANSLATE = "auto_translate"
        private const val KEY_USE_BUILTIN_BROWSER = "use_builtin_browser"
        private const val KEY_RECENT_SEARCHES = "recent_searches_v1"
        private const val KEY_QUERY_IDS = "query_ids_v3"
        private const val KEY_SCHEMA_UPDATED_AT = "schema_updated_at_v3"
        private const val KEY_TX_SEED = "tx_seed_v2"

        val DEFAULT_QUERY_IDS: Map<String, String> = mapOf(
            "HomeTimeline" to "2c6tmlXp4P7qsDigv9x-cQ",
            "HomeLatestTimelineQuery" to "npRVtzkWXZcJd8ynGJ61-A",
            "BookmarkTimeline" to "8fb_Ypfw1vc2CjzqfpDvng",
            "SearchByRawQuery" to "wpr2r_G_rNu2D8tj6_LEnA",
            "immersiveTimelineQuery" to "0_QBQnw3-koTZi1MP7wTqw",
            "viewerQuery" to "sUuqkmiut_Gy0VhiipdyZw",
            "UserByScreenName" to "gFItwaarqCVk6mXBeVywRA",
            "UserOriginalsTimeline" to "JPHh5YxR8-2_Y5zRE0FHrQ",
            "UserRepliesTimeline" to "2SRgGIvOtu8jsPM4wX_pug",
            "UserRepostsTimeline" to "DdiqXxq1jFDVvodxWkwDPQ",
            "UserVideoTimeline" to "lY-ZPVeACOA3-6jxhfq17w",
            "UserPhotoTimeline" to "2pYYeC3MBq5qhG_Xl6PsZw",
            "likesQuery" to "zlvSW7pprB4SChkzna6-qA",
            "TweetDetail" to "BD36lCQN4CoTHK5ZsMy-Ug",
            "TweetResultByRestId" to "Rmw8uYjnKGzhFtcqQVlvRQ",
            "repliesQuery" to "jw4-ovdo5TBMvpWp8a4BtQ",
            "FavoriteTweet" to "gWHQmsY1Atd_XuOoMR2v5A",
            "likeButtonControlUnfavoriteMutation" to "jd_5MSDRzKH4MJ3c4BmrqQ",
            "BookmarkAdd" to "9559L3Eb62SZndMSVHIeNw",
            "BookmarkDelete" to "jTTS9lZmxUq-eYwmY8pHiA"
        )
    }
}
