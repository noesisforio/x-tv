package com.xlinetv.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XTweetParserTest {

    @Test
    fun selectsH264StreamWithinOldTvCap() {
        val variants = JSONArray().apply {
            put(JSONObject().apply {
                put("content_type", "application/x-mpegURL")
                put("url", "https://video.twimg.com/ext_tw_video/1/pl/master.m3u8")
            })
            put(JSONObject().apply {
                put("content_type", "video/mp4")
                put("bitrate", 2176000)
                put("url", "https://video.twimg.com/ext_tw_video/1/vid/avc1/1280x720/a.mp4")
            })
            put(JSONObject().apply {
                put("content_type", "video/mp4")
                put("bitrate", 10368000)
                put("url", "https://video.twimg.com/ext_tw_video/1/vid/avc1/1920x1080/b.mp4")
            })
        }

        val cap720 = XTweetParser.selectBestH264Stream(variants, 720)
        assertEquals("https://video.twimg.com/ext_tw_video/1/vid/avc1/1280x720/a.mp4", cap720)

        val cap1080 = XTweetParser.selectBestH264Stream(variants, 1080)
        assertEquals("https://video.twimg.com/ext_tw_video/1/vid/avc1/1920x1080/b.mp4", cap1080)
    }

    @Test
    fun parsesTimelineThreadSpineAndCursor() {
        val sampleJson = """
        {
          "data": {
            "home": {
              "home_timeline_urt": {
                "instructions": [
                  {
                    "entries": [
                      {
                        "entryId": "home-conversation-1",
                        "content": {
                          "entryType": "TimelineTimelineModule",
                          "items": [
                            {
                              "item": {
                                "itemContent": {
                                  "tweet_results": {
                                    "result": {
                                      "rest_id": "1001",
                                      "core": { "user_results": { "result": { "is_blue_verified": true, "legacy": { "name": "Alice", "screen_name": "alice", "profile_image_url_https": "https://pbs.twimg.com/a_normal.jpg" } } } },
                                      "legacy": { "full_text": "First post", "favorite_count": 42, "reply_count": 3, "retweet_count": 5, "favorited": true, "bookmarked": false }
                                    }
                                  }
                                }
                              }
                            },
                            {
                              "item": {
                                "itemContent": {
                                  "tweet_results": {
                                    "result": {
                                      "rest_id": "1002",
                                      "core": { "user_results": { "result": { "is_blue_verified": false, "legacy": { "name": "Bob", "screen_name": "bob", "profile_image_url_https": "https://pbs.twimg.com/b_normal.jpg" } } } },
                                      "legacy": { "full_text": "Connected reply", "favorite_count": 1, "reply_count": 0, "retweet_count": 0, "favorited": false, "bookmarked": true }
                                    }
                                  }
                                }
                              }
                            }
                          ]
                        }
                      },
                      {
                        "entryId": "cursor-bottom-1",
                        "content": {
                          "entryType": "TimelineTimelineCursor",
                          "cursorType": "Bottom",
                          "value": "CURSOR_XYZ"
                        }
                      }
                    ]
                  }
                ]
              }
            }
          }
        }
        """.trimIndent()

        val page = XTweetParser.parseTimeline(sampleJson, 720)
        assertEquals(1, page.items.size)
        assertEquals("CURSOR_XYZ", page.bottomCursor)
        val first = page.items[0]
        assertEquals("1001", first.id)
        assertEquals("Alice", first.authorName)
        assertTrue(first.liked)
        assertNotNull(first.connectedReply)
        assertEquals("1002", first.connectedReply?.id)
        assertEquals("Connected reply", first.connectedReply?.text)
    }

    @Test
    fun parsesRelayNestedCursorReplaceEntryAndFiltersPromoted() {
        val relayJson = """
        {
          "data": {
            "home": {
              "home_timeline_urt": {
                "instructions": [
                  {
                    "__typename": "TimelineAddEntries",
                    "entries": [
                      {
                        "entryId": "tweet-2001",
                        "content": {
                          "__typename": "TimelineTimelineItem",
                          "content": {
                            "__typename": "TimelineTweet",
                            "tweet_results": {
                              "result": {
                                "rest_id": "2001",
                                "core": { "user_results": { "result": { "core": { "name": "RealUser", "screen_name": "realuser" }, "avatar": { "image_url": "https://pbs.twimg.com/u_normal.jpg" } } } },
                                "details": { "full_text": "Organic post" }
                              }
                            }
                          }
                        }
                      },
                      {
                        "entryId": "tweet-ad-2002",
                        "content": {
                          "__typename": "TimelineTimelineItem",
                          "content": {
                            "__typename": "TimelineTweet",
                            "promoted_metadata": { "impression_id": "abc" },
                            "tweet_results": {
                              "result": {
                                "rest_id": "2002",
                                "core": { "user_results": { "result": { "core": { "name": "AdBrand", "screen_name": "adbrand" } } } },
                                "details": { "full_text": "Buy now" }
                              }
                            }
                          }
                        }
                      },
                      {
                        "entryId": "sq-cursor-top",
                        "content": {
                          "__typename": "TimelineTimelineItem",
                          "content": {
                            "__typename": "TimelineTimelineCursor",
                            "cursor_type": "Top",
                            "value": "TOP_CUR"
                          }
                        }
                      }
                    ]
                  },
                  {
                    "__typename": "TimelineReplaceEntry",
                    "entry": {
                      "entryId": "sq-cursor-bottom",
                      "content": {
                        "__typename": "TimelineTimelineItem",
                        "content": {
                          "__typename": "TimelineTimelineCursor",
                          "cursor_type": "Bottom",
                          "value": "NEXT_PAGE_CURSOR_2026"
                        }
                      }
                    }
                  }
                ]
              }
            }
          }
        }
        """.trimIndent()

        val page = XTweetParser.parseTimeline(relayJson, 720)
        assertEquals(1, page.items.size)
        assertEquals("2001", page.items[0].id)
        assertEquals("https://pbs.twimg.com/u_bigger.jpg", page.items[0].authorAvatarUrl)
        assertEquals("NEXT_PAGE_CURSOR_2026", page.bottomCursor)
    }
}
