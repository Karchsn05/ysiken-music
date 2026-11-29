package com.ysiken.music.data.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InnertubeArtistParserTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun `isArtistBrowseId recognizes UC and private library artist prefixes`() {
        assertTrue(InnertubeArtistParser.isArtistBrowseId("UC1234567890abcdef"))
        assertTrue(InnertubeArtistParser.isArtistBrowseId("UC-channel-id"))
        assertTrue(InnertubeArtistParser.isArtistBrowseId("FEmusic_library_privately_owned_artist_xyz"))
        assertFalse(InnertubeArtistParser.isArtistBrowseId("VLPLabc123"))
        assertFalse(InnertubeArtistParser.isArtistBrowseId("PLabc123"))
        assertFalse(InnertubeArtistParser.isArtistBrowseId("MPREb_albumId"))
        assertFalse(InnertubeArtistParser.isArtistBrowseId("RDAMVMvideoId"))
        assertFalse(InnertubeArtistParser.isArtistBrowseId(""))
        assertFalse(InnertubeArtistParser.isArtistBrowseId(null))
    }

    @Test
    fun `extractArtistIdFromEndpoint extracts direct and nested browse endpoints`() {
        // Direct browseEndpoint
        val direct = json.parseToJsonElement("""{"browseEndpoint": {"browseId": "UCdirect123"}}""").jsonObject
        assertEquals("UCdirect123", InnertubeArtistParser.extractArtistIdFromEndpoint(direct))

        // Nested navigationEndpoint
        val nested = json.parseToJsonElement(
            """{"navigationEndpoint": {"browseEndpoint": {"browseId": "UCnested456"}}}"""
        ).jsonObject
        assertEquals("UCnested456", InnertubeArtistParser.extractArtistIdFromEndpoint(nested))

        // Raw browseId property
        val raw = json.parseToJsonElement("""{"browseId": "UCraw789"}""").jsonObject
        assertEquals("UCraw789", InnertubeArtistParser.extractArtistIdFromEndpoint(raw))

        // ChannelId property
        val channel = json.parseToJsonElement("""{"channelId": "UCchannel999"}""").jsonObject
        assertEquals("UCchannel999", InnertubeArtistParser.extractArtistIdFromEndpoint(channel))

        // Non-artist endpoint returns null
        val playlist = json.parseToJsonElement(
            """{"navigationEndpoint": {"browseEndpoint": {"browseId": "VLPLplaylist123"}}}"""
        ).jsonObject
        assertNull(InnertubeArtistParser.extractArtistIdFromEndpoint(playlist))
    }

    @Test
    fun `extractArtistBrowseId navigates deeply nested header structures`() {
        val payload = """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": {
                    "runs": [
                      {
                        "text": "Metallica",
                        "navigationEndpoint": {
                          "browseEndpoint": {
                            "browseId": "UC2XdaAVUannpujzv32jcouQ"
                          }
                        }
                      }
                    ]
                  },
                  "subscriptionButton": {
                    "subscribeButtonRenderer": {
                      "channelId": "UC2XdaAVUannpujzv32jcouQ"
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val root = json.parseToJsonElement(payload)
        val browseId = InnertubeArtistParser.extractArtistBrowseId(root)
        assertEquals("UC2XdaAVUannpujzv32jcouQ", browseId)
    }

    @Test
    fun `extractArtistBrowseId navigates visual and musicCardShelf header renderers`() {
        val visualPayload = """
            {
              "header": {
                "musicVisualHeaderRenderer": {
                  "title": {"runs": [{"text": "Pink Floyd"}]},
                  "menu": {
                    "menuRenderer": {
                      "items": [
                        {
                          "menuNavigationItemRenderer": {
                            "navigationEndpoint": {
                              "browseEndpoint": {
                                "browseId": "UCOmHUn--16B90oW2L6FRR3A"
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

        val root = json.parseToJsonElement(visualPayload)
        val browseId = InnertubeArtistParser.extractArtistBrowseId(root)
        assertEquals("UCOmHUn--16B90oW2L6FRR3A", browseId)
    }

    @Test
    fun `extractAllArtistBrowseIds returns all distinct artist IDs in tree`() {
        val tree = """
            {
              "contents": [
                {
                  "musicResponsiveListItemRenderer": {
                    "text": {
                      "runs": [
                        {"text": "Queen", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCqueen1"}}},
                        {"text": "David Bowie", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCbowie2"}}}
                      ]
                    }
                  }
                },
                {
                  "musicTwoRowItemRenderer": {
                    "navigationEndpoint": {"browseEndpoint": {"browseId": "UCqueen1"}}
                  }
                }
              ]
            }
        """.trimIndent()

        val root = json.parseToJsonElement(tree)
        val allIds = InnertubeArtistParser.extractAllArtistBrowseIds(root)
        assertEquals(2, allIds.size)
        assertTrue(allIds.contains("UCqueen1"))
        assertTrue(allIds.contains("UCbowie2"))
    }

    @Test
    fun `parseArtist parses artist domain model from renderer`() {
        val renderer = """
            {
              "musicTwoRowItemRenderer": {
                "title": {"runs": [{"text": "Daft Punk"}]},
                "navigationEndpoint": {
                  "browseEndpoint": {
                    "browseId": "UCdaft123"
                  }
                },
                "thumbnailRenderer": {
                  "musicThumbnailRenderer": {
                    "thumbnail": {
                      "thumbnails": [
                        {"url": "https://lh3.googleusercontent.com/thumb", "width": 500, "height": 500}
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val obj = json.parseToJsonElement(renderer).jsonObject
        val artist = InnertubeArtistParser.parseArtist(obj)
        assertNotNull(artist)
        assertEquals("UCdaft123", artist?.browseId)
        assertEquals("Daft Punk", artist?.name)
        assertTrue(artist?.thumbnail?.isNotBlank() == true)
    }

    @Test
    fun `parseArtistDetail dynamically extracts artist ID when not passed upfront`() {
        val response = """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": {"runs": [{"text": "Radiohead"}]},
                  "subscriptionButton": {
                    "subscribeButtonRenderer": {
                      "channelId": "UCradioheadChannel"
                    }
                  }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": []
                }
              }
            }
        """.trimIndent()

        val obj = json.parseToJsonElement(response).jsonObject
        val detail = InnertubeArtistParser.parseArtistDetail(obj)
        assertNotNull(detail)
        assertEquals("UCradioheadChannel", detail?.artist?.browseId)
        assertEquals("Radiohead", detail?.artist?.name)
    }
}
