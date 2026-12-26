package com.xlinetv.app.data

import java.io.Serializable

enum class FeedTab {
    FOR_YOU,
    FOLLOWING,
    SEARCH,
    BOOKMARKS,
    PROFILE,
    SETTINGS
}

enum class SearchProduct(val apiValue: String) {
    TOP("Top"),
    LATEST("Latest"),
    MEDIA("Media")
}

enum class ProfileTab {
    POSTS,
    REPLIES,
    REPOSTS,
    MEDIA_VIDEOS,
    MEDIA_PHOTOS
}

data class UserProfile(
    val restId: String,
    val name: String,
    val handle: String,
    val avatarUrl: String,
    val bannerUrl: String = "",
    val bio: String = "",
    val isVerified: Boolean = false,
    val followingCount: Int = 0,
    val followersCount: Int = 0
) : Serializable

enum class ProxyMode(val label: String) {
    DIRECT("DIRECT"),
    HTTP("HTTP"),
    SOCKS5("SOCKS5");

    companion object {
        fun fromString(raw: String?): ProxyMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DIRECT
    }
}

data class ProxyConfig(
    val mode: ProxyMode = ProxyMode.DIRECT,
    val host: String = "",
    val port: Int = 0
) {
    val isActive: Boolean
        get() = mode != ProxyMode.DIRECT && host.isNotBlank() && port in 1..65535
}

enum class MediaType : Serializable {
    PHOTO,
    VIDEO,
    GIF
}

data class MediaItem(
    val type: MediaType,
    val thumbnailUrl: String,
    val mediaUrl: String,
    val width: Int = 16,
    val height: Int = 9,
    val durationMs: Long = 0L
) : Serializable

data class QuoteTweet(
    val id: String,
    val authorName: String,
    val authorHandle: String,
    val authorAvatarUrl: String,
    val isVerified: Boolean,
    val text: String,
    val translatedText: String? = null,
    val thumbnailUrl: String? = null,
    val media: List<MediaItem> = emptyList()
) : Serializable

data class TweetItem(
    val id: String,
    val authorName: String,
    val authorHandle: String,
    val authorAvatarUrl: String,
    val isVerified: Boolean,
    val createdAtRelative: String,
    val createdAtMs: Long = 0L,
    val text: String,
    val translatedText: String? = null,
    val translationSource: String? = null,
    val retweetedBy: String? = null,
    val media: List<MediaItem> = emptyList(),
    val quoted: QuoteTweet? = null,
    val connectedReply: TweetItem? = null,
    val liked: Boolean = false,
    val bookmarked: Boolean = false,
    val likeCount: Int = 0,
    val replyCount: Int = 0,
    val retweetCount: Int = 0,
    val bookmarkCount: Int = 0,
    val quoteCount: Int = 0,
    val viewCount: Long = 0L
) : Serializable {
    val primaryVideo: MediaItem?
        get() = media.firstOrNull { it.type == MediaType.VIDEO || it.type == MediaType.GIF }

    val photos: List<MediaItem>
        get() = media.filter { it.type == MediaType.PHOTO }
}

data class FeedPage(
    val items: List<TweetItem>,
    val bottomCursor: String?
)

data class TweetDetailPage(
    val focalTweet: TweetItem?,
    val replies: List<TweetItem>
)
