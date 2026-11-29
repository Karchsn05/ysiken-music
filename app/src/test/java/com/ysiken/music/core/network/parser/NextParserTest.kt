package com.ysiken.music.core.network.parser

import com.ysiken.music.domain.model.RadioMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NextParserTest {

    private fun json(raw: String): JsonObject =
        Json.parseToJsonElement(raw).jsonObject

    @Test
    fun `parseQueue - initial queue parsing`() {
        val raw = """
        {
          "contents": {
            "singleColumnMusicWatchNextResultsRenderer": {
              "tabbedRenderer": {
                "watchNextTabbedResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "musicQueueRenderer": {
                            "content": {
                              "playlistPanelRenderer": {
                                "contents": [
                                  {
                                    "playlistPanelVideoRenderer": {
                                      "videoId": "v1",
                                      "title": { "runs": [{ "text": "Song One" }] },
                                      "shortBylineText": { "runs": [{ "text": "Artist One" }] },
                                      "lengthText": { "runs": [{ "text": "3:45" }] }
                                    }
                                  },
                                  {
                                    "playlistPanelVideoRenderer": {
                                      "videoId": "v2",
                                      "title": { "runs": [{ "text": "Song Two" }] },
                                      "shortBylineText": { "runs": [{ "text": "Artist Two" }] },
                                      "lengthText": { "runs": [{ "text": "4:20" }] }
                                    }
                                  }
                                ],
                                "continuations": [
                                  {
                                    "nextContinuationData": {
                                      "continuation": "token_abc123"
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
          }
        }
        """.trimIndent()

        val page = NextParser.parseQueue(json(raw))
        assertEquals(2, page.songs.size)
        assertEquals("v1", page.songs[0].videoId)
        assertEquals("Song One", page.songs[0].title)
        assertEquals("Artist One", page.songs[0].artist)
        assertEquals(225L, page.songs[0].durationSec)
        assertEquals("v2", page.songs[1].videoId)
        assertEquals("token_abc123", page.continuation)
    }

    @Test
    fun `parseQueue - continuationContents format`() {
        val raw = """
        {
          "continuationContents": {
            "playlistPanelContinuation": {
              "contents": [
                {
                  "playlistPanelVideoRenderer": {
                    "videoId": "v3",
                    "title": { "runs": [{ "text": "Song Three" }] },
                    "shortBylineText": { "runs": [{ "text": "Artist Three" }] },
                    "lengthText": { "runs": [{ "text": "2:30" }] }
                  }
                }
              ],
              "continuations": [
                {
                  "nextContinuationData": {
                    "continuation": "token_next_page"
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

        val page = NextParser.parseQueue(json(raw))
        assertEquals(1, page.songs.size)
        assertEquals("v3", page.songs[0].videoId)
        assertEquals("Song Three", page.songs[0].title)
        assertEquals(150L, page.songs[0].durationSec)
        assertEquals("token_next_page", page.continuation)
    }

    @Test
    fun `parseQueue - onResponseReceivedActions append format with continuationItemRenderer`() {
        val raw = """
        {
          "onResponseReceivedActions": [
            {
              "appendContinuationItemsAction": {
                "continuationItems": [
                  {
                    "playlistPanelVideoRenderer": {
                      "videoId": "v4",
                      "title": { "runs": [{ "text": "Song Four" }] },
                      "shortBylineText": { "runs": [{ "text": "Artist Four" }] }
                    }
                  },
                  {
                    "continuationItemRenderer": {
                      "continuationEndpoint": {
                        "continuationCommand": {
                          "token": "action_token_xyz"
                        }
                      }
                    }
                  }
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val page = NextParser.parseQueue(json(raw))
        assertEquals(1, page.songs.size)
        assertEquals("v4", page.songs[0].videoId)
        assertEquals("action_token_xyz", page.continuation)
    }

    @Test
    fun `radioMode - parameter verification`() {
        assertEquals("wAEB", RadioMode.STANDARD.param)
        assertEquals("wAEB8gECGAE%3D", RadioMode.FAMILIAR.param)
        assertEquals("wAEB8gECGAI%3D", RadioMode.DISCOVER.param)
        assertEquals("wAEB8gECGAM%3D", RadioMode.POPULAR.param)
        assertEquals("wAEB8gECGAQ%3D", RadioMode.DEEP_CUTS.param)
        assertEquals("wAEB8gECGAU%3D", RadioMode.UPBEAT.param)
        assertEquals("wAEB8gECGAY%3D", RadioMode.CHILL.param)

        assertEquals(RadioMode.DISCOVER, RadioMode.fromParam("wAEB8gECGAI%3D"))
        assertEquals(RadioMode.STANDARD, RadioMode.fromParam("unknown"))
    }
}
