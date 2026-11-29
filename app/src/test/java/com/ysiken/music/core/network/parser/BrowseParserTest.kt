package com.ysiken.music.core.network.parser

import com.ysiken.music.domain.model.BrowseResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseParserTest {

    private fun item(videoId: String, title: String, artist: String, duration: String) = buildJsonObject {
        putJsonObject("playlistItemData") { put("videoId", videoId) }
        putJsonObject("thumbnail") {
            putJsonObject("musicThumbnailRenderer") {
                putJsonObject("thumbnail") {
                    putJsonArray("thumbnails") {
                        add(buildJsonObject { put("url", "https://i.ytimg.com/vi/$videoId/mqmqmqdefault.jpg?sqp=1") })
                    }
                }
            }
        }
        putJsonArray("flexColumns") {
            add(buildJsonObject {
                putJsonObject("musicResponsiveListItemFlexColumnRenderer") {
                    putJsonObject("text") { putJsonArray("runs") { add(buildJsonObject { put("text", title) }) } }
                }
            })
            add(buildJsonObject {
                putJsonObject("musicResponsiveListItemFlexColumnRenderer") {
                    putJsonObject("text") {
                        putJsonArray("runs") {
                            add(buildJsonObject { put("text", artist) })
                            add(buildJsonObject { put("text", " • ") })
                            add(buildJsonObject { put("text", duration) })
                        }
                    }
                }
            })
        }
    }

    private fun shelf(vararg items: JsonObject) = buildJsonObject {
        putJsonArray("contents") {
            // Real YTM responses wrap each entry: contents[].musicResponsiveListItemRenderer
            items.forEach { item ->
                add(buildJsonObject { put("musicResponsiveListItemRenderer", item) })
            }
        }
    }

    @Test
    fun `single column playlist pages yield songs and header title`() {
        val response = buildJsonObject {
            putJsonObject("contents") {
                putJsonObject("singleColumnBrowseResultsRenderer") {
                    putJsonArray("tabs") {
                        add(buildJsonObject {
                            putJsonObject("tabRenderer") {
                                putJsonObject("content") {
                                    putJsonObject("sectionListRenderer") {
                                        putJsonArray("contents") {
                                            add(buildJsonObject {
                                                put("musicShelfRenderer", shelf(
                                                    item("aaaaaaaaaaa", "Hey Jude", "The Beatles", "7:10"),
                                                    item("bbbbbbbbbbb", "Stand By Me", "Ben E. King", "2:56"),
                                                ))
                                            })
                                        }
                                    }
                                }
                            }
                        })
                    }
                }
            }
            putJsonObject("header") {
                putJsonObject("musicDetailHeaderRenderer") {
                    putJsonObject("title") { putJsonArray("runs") { add(buildJsonObject { put("text", "En mode 60") }) } }
                }
            }
        }

        val result = BrowseParser.parse(response, "VLPLtest") as BrowseResult.PlaylistDetail
        println("DBG songs=" + result.songs.size + " title=" + result.playlist.title)
        assertEquals("En mode 60", result.playlist.title)
        assertEquals(2, result.songs.size)
        with(result.songs[0]) {
            assertEquals("aaaaaaaaaaa", videoId)
            assertEquals("Hey Jude", title)
            assertEquals("The Beatles", artist)
            assertEquals(430L, durationSec)
            // corrupted mqmqmqdefault in the source must come out clean
            assertEquals("https://i.ytimg.com/vi/aaaaaaaaaaa/mqdefault.jpg?sqp=1", thumbnail)
        }
    }

    @Test
    fun `two column youtube playlist pages yield songs and responsive header`() {
        val response = buildJsonObject {
            putJsonObject("contents") {
                putJsonObject("twoColumnBrowseResultsRenderer") {
                    putJsonArray("tabs") {
                        add(buildJsonObject {
                            putJsonObject("tabRenderer") {
                                putJsonObject("content") {
                                    putJsonObject("sectionListRenderer") {
                                        putJsonArray("contents") {
                                            add(buildJsonObject {
                                                putJsonObject("musicResponsiveHeaderRenderer") {
                                                    putJsonObject("title") {
                                                        putJsonArray("runs") { add(buildJsonObject { put("text", "Doo Wop Oldies") }) }
                                                    }
                                                    putJsonObject("secondSubtitle") {
                                                        putJsonArray("runs") { add(buildJsonObject { put("text", "100 şarkı") }) }
                                                    }
                                                }
                                            })
                                        }
                                    }
                                }
                            }
                        })
                    }
                    putJsonObject("secondaryContents") {
                        putJsonObject("sectionListRenderer") {
                            putJsonArray("contents") {
                                add(buildJsonObject {
                                    put("musicPlaylistShelfRenderer", shelf(
                                        item("ccccccccccc", "Green Onions", "Booker T. & The M.G.'s", "2:55"),
                                    ))
                                })
                            }
                        }
                    }
                }
            }
        }

        val result = BrowseParser.parse(response, "VLPLtest") as BrowseResult.PlaylistDetail
        assertEquals("Doo Wop Oldies", result.playlist.title)
        assertEquals(100, result.playlist.count)
        assertEquals(1, result.songs.size)
        assertEquals("ccccccccccc", result.songs[0].videoId)
        assertEquals("Booker T. & The M.G.'s", result.songs[0].artist)
        assertEquals(175L, result.songs[0].durationSec)
    }

    @Test
    fun `shelf items without durations do not crash and yield zero duration`() {
        val response = buildJsonObject {
            putJsonObject("contents") {
                putJsonObject("singleColumnBrowseResultsRenderer") {
                    putJsonArray("tabs") {
                        add(buildJsonObject {
                            putJsonObject("tabRenderer") {
                                putJsonObject("content") {
                                    putJsonObject("sectionListRenderer") {
                                        putJsonArray("contents") {
                                            add(buildJsonObject {
                                                put("musicShelfRenderer", shelf(
                                                    item("ddddddddddd", "General Item", "Some Channel", "1,9 Mr kez dinlendi"),
                                                ))
                                            })
                                        }
                                    }
                                }
                            }
                        })
                    }
                }
            }
        }

        val result = BrowseParser.parse(response, "VLPLtest") as BrowseResult.PlaylistDetail
        assertEquals(1, result.songs.size)
        assertEquals(0L, result.songs[0].durationSec)
        assertTrue(result.songs[0].artist.isNotBlank())
    }

    @Test
    fun `artist browse page collects songs from shelf and carousels with two row items`() {
        val twoRowSong = buildJsonObject {
            putJsonObject("navigationEndpoint") {
                putJsonObject("watchEndpoint") { put("videoId", "twoRowVid123") }
            }
            putJsonObject("title") {
                putJsonArray("runs") { add(buildJsonObject { put("text", "Single Hit") }) }
            }
            putJsonObject("subtitle") {
                putJsonArray("runs") {
                    add(buildJsonObject { put("text", "Star Artist") })
                    add(buildJsonObject { put("text", " • ") })
                    add(buildJsonObject { put("text", "3:45") })
                }
            }
            putJsonObject("thumbnailRenderer") {
                putJsonObject("musicThumbnailRenderer") {
                    putJsonObject("thumbnail") {
                        putJsonArray("thumbnails") {
                            add(buildJsonObject { put("url", "https://i.ytimg.com/vi/twoRowVid123/default.jpg") })
                        }
                    }
                }
            }
        }

        val response = buildJsonObject {
            putJsonObject("contents") {
                putJsonObject("singleColumnBrowseResultsRenderer") {
                    putJsonArray("tabs") {
                        add(buildJsonObject {
                            putJsonObject("tabRenderer") {
                                putJsonObject("content") {
                                    putJsonObject("sectionListRenderer") {
                                        putJsonArray("contents") {
                                            // 1) Top songs shelf
                                            add(buildJsonObject {
                                                put("musicShelfRenderer", shelf(
                                                    item("shelfSong1", "Top Song 1", "Star Artist", "4:12"),
                                                ))
                                            })
                                            // 2) Singles & EPs carousel as single JsonObject
                                            add(buildJsonObject {
                                                putJsonObject("musicCarouselShelfRenderer") {
                                                    putJsonArray("contents") {
                                                        add(buildJsonObject {
                                                            put("musicTwoRowItemRenderer", twoRowSong)
                                                        })
                                                    }
                                                }
                                            })
                                        }
                                    }
                                }
                            }
                        })
                    }
                }
            }
            putJsonObject("header") {
                putJsonObject("musicImmersiveHeaderRenderer") {
                    putJsonObject("title") {
                        putJsonArray("runs") { add(buildJsonObject { put("text", "Star Artist") }) }
                    }
                }
            }
        }

        val result = BrowseParser.parse(response, "UCtestArtist123") as BrowseResult.ArtistDetail
        assertEquals("Star Artist", result.artist.name)
        assertEquals(2, result.songs.size)
        assertEquals("shelfSong1", result.songs[0].videoId)
        assertEquals("twoRowVid123", result.songs[1].videoId)
        assertEquals("Single Hit", result.songs[1].title)
        assertEquals("Star Artist", result.songs[1].artist)
        assertEquals(225L, result.songs[1].durationSec)
    }

    // --- B1 düzeltmesi: devam yanıt şekilleri (KANIT_B1, 2026-10-16) ---

    /** Devam yanıtlarının SON öğesi: token KANIT_B1 konumunda —
     *  continuationItemRenderer.continuationEndpoint.continuationCommand.token. */
    private fun continuationItem(token: String) = buildJsonObject {
        putJsonObject("continuationItemRenderer") {
            putJsonObject("continuationEndpoint") {
                putJsonObject("continuationCommand") { put("token", token) }
            }
        }
    }

    @Test
    fun `appendContinuationItemsAction shape yields songs and next token`() {
        // LEAD'in 5 sayfalık zincir kanıtıyla birebir: gerçek YTM artık şarkıları
        // onResponseReceivedActions[].appendContinuationItemsAction altında veriyor.
        val response = buildJsonObject {
            putJsonArray("onResponseReceivedActions") {
                add(buildJsonObject {
                    putJsonObject("appendContinuationItemsAction") {
                        putJsonArray("continuationItems") {
                            add(buildJsonObject { put("musicResponsiveListItemRenderer", item("page2vid1", "Sayfa2 A", "Sanatçı A", "3:00")) })
                            add(buildJsonObject { put("musicResponsiveListItemRenderer", item("page2vid2", "Sayfa2 B", "Sanatçı B", "4:05")) })
                            add(continuationItem("TOK_PAGE_3"))
                        }
                    }
                })
            }
        }

        val page = BrowseParser.parsePlaylistContinuation(response)
        assertNotNull(page)
        assertEquals(2, page!!.songs.size)
        assertEquals("page2vid1", page.songs[0].videoId)
        assertEquals("Sayfa2 B", page.songs[1].title)
        assertEquals("TOK_PAGE_3", page.continuation)
    }

    @Test
    fun `reloadContinuationItemsCommand guard variant is supported`() {
        val response = buildJsonObject {
            putJsonArray("onResponseReceivedActions") {
                add(buildJsonObject {
                    putJsonObject("reloadContinuationItemsCommand") {
                        putJsonArray("continuationItems") {
                            add(buildJsonObject { put("musicResponsiveListItemRenderer", item("reloadvid1", "Guard Şarkı", "Sanatçı C", "2:15")) })
                            add(continuationItem("TOK_RELOAD"))
                        }
                    }
                })
            }
        }

        val page = BrowseParser.parsePlaylistContinuation(response)
        assertNotNull(page)
        assertEquals(1, page!!.songs.size)
        assertEquals("reloadvid1", page.songs[0].videoId)
        assertEquals("TOK_RELOAD", page.continuation)
    }

    @Test
    fun `legacy continuationContents shape still parses for backward compat`() {
        val response = buildJsonObject {
            putJsonObject("continuationContents") {
                putJsonObject("musicPlaylistShelfContinuation") {
                    putJsonArray("contents") {
                        add(buildJsonObject { put("musicResponsiveListItemRenderer", item("legacyvid1", "Eski A", "Sanatçı D", "3:30")) })
                        add(buildJsonObject { put("musicResponsiveListItemRenderer", item("legacyvid2", "Eski B", "Sanatçı E", "3:45")) })
                        add(continuationItem("TOK_LEGACY_ITEM"))
                    }
                    putJsonArray("continuations") {
                        add(buildJsonObject {
                            putJsonObject("nextContinuationData") { put("continuation", "TOK_SHELF_CONTINUATIONS") }
                        })
                    }
                }
            }
        }

        val page = BrowseParser.parsePlaylistContinuation(response)
        assertNotNull(page)
        assertEquals(2, page!!.songs.size)
        assertEquals("legacyvid1", page.songs[0].videoId)
        // Öncelik: son öğedeki continuationItemRenderer (KANIT_B1 token konumu);
        // items içinde yoksa shelf seviyesindeki continuations[] fallback devreye girer.
        assertEquals("TOK_LEGACY_ITEM", page.continuation)
    }

    @Test
    fun `append shape falls back to action-level continuations token`() {
        // Geri uyumluluk: bazı yanıt varyantları itemler arasına continuationItemRenderer
        // koymaz, action seviyesinde continuations[] taşır → fallback token.
        val response = buildJsonObject {
            putJsonArray("onResponseReceivedActions") {
                add(buildJsonObject {
                    putJsonObject("appendContinuationItemsAction") {
                        putJsonArray("continuationItems") {
                            add(buildJsonObject { put("musicResponsiveListItemRenderer", item("noitem0vid", "Token Yok", "Sanatçı F", "2:00")) })
                        }
                        putJsonArray("continuations") {
                            add(buildJsonObject {
                                putJsonObject("nextContinuationData") { put("continuation", "TOK_FALLBACK") }
                            })
                        }
                    }
                })
            }
        }

        val page = BrowseParser.parsePlaylistContinuation(response)
        assertNotNull(page)
        assertEquals(1, page!!.songs.size)
        assertEquals("TOK_FALLBACK", page.continuation)
    }

    @Test
    fun `unknown or corrupt continuation structures return null safely`() {
        // Tamamen boş yanıt
        assertNull(BrowseParser.parsePlaylistContinuation(buildJsonObject { }))

        // onResponseReceivedActions VAR ama append/reload YOK (örn. popup action)
        val foreignAction = buildJsonObject {
            putJsonArray("onResponseReceivedActions") {
                add(buildJsonObject {
                    putJsonObject("openPopupAction") { put("popup", "x") }
                })
            }
        }
        assertNull(BrowseParser.parsePlaylistContinuation(foreignAction))

        // append VAR ama continuationItems BOŞ
        val emptyItems = buildJsonObject {
            putJsonArray("onResponseReceivedActions") {
                add(buildJsonObject {
                    putJsonObject("appendContinuationItemsAction") {
                        putJsonArray("continuationItems") { }
                    }
                })
            }
        }
        assertNull(BrowseParser.parsePlaylistContinuation(emptyItems))
    }

    @Test
    fun `append shape chain keeps songs clean while token from final item`() {
        // Zincir davranışı: sayfa içi tekrar yok, şarkı listesi bozulmaz, token
        // zincir için SON öğeden alınır (KANIT_B1: her sayfada yeni token).
        val response = buildJsonObject {
            putJsonArray("onResponseReceivedActions") {
                add(buildJsonObject {
                    putJsonObject("appendContinuationItemsAction") {
                        putJsonArray("continuationItems") {
                            add(buildJsonObject { put("musicResponsiveListItemRenderer", item("chainvid1", "Zincir A", "Sanatçı G", "3:33")) })
                            add(buildJsonObject { put("musicResponsiveListItemRenderer", item("chainvid2", "Zincir B", "Sanatçı H", "3:55")) })
                            add(continuationItem("TOK_CHAIN_NEXT"))
                        }
                    }
                })
            }
        }

        val page = BrowseParser.parsePlaylistContinuation(response)
        assertNotNull(page)
        assertEquals(2, page!!.songs.size)
        assertTrue(page.songs.none { it.videoId.isBlank() })
        // Song alanları consume akışından ZARAR GÖRMEMELİ (aynı consume deseni).
        assertEquals("Sanatçı G", page.songs[0].artist)
        assertEquals(213L, page.songs[0].durationSec)
        assertEquals("TOK_CHAIN_NEXT", page.continuation)
    }

    @Test
    fun `playlist count parser extracts track count from various secondSubtitle formats`() {
        fun makePlaylistResponse(secondSubtitleText: String?) = buildJsonObject {
            putJsonObject("contents") {
                putJsonObject("singleColumnBrowseResultsRenderer") {
                    putJsonArray("tabs") {
                        add(buildJsonObject {
                            putJsonObject("tabRenderer") {
                                putJsonObject("content") {
                                    putJsonObject("sectionListRenderer") {
                                        putJsonArray("contents") {
                                            add(buildJsonObject {
                                                put("musicShelfRenderer", shelf())
                                            })
                                        }
                                    }
                                }
                            }
                        })
                    }
                }
            }
            putJsonObject("header") {
                putJsonObject("musicDetailHeaderRenderer") {
                    putJsonObject("title") { putJsonArray("runs") { add(buildJsonObject { put("text", "Test Playlist") }) } }
                    if (secondSubtitleText != null) {
                        putJsonObject("secondSubtitle") { putJsonArray("runs") { add(buildJsonObject { put("text", secondSubtitleText) }) } }
                    }
                }
            }
        }

        // 8,2 Mn görüntüleme • 940 parça • 86 saat -> 940 (kozmetik 8.294.086 bug'ının çözümü)
        val r1 = BrowseParser.parse(makePlaylistResponse("8,2 Mn görüntüleme • 940 parça • 86 saat"), "VLPLtest") as BrowseResult.PlaylistDetail
        assertEquals(940, r1.playlist.count)

        // 1,000 songs • 40 hours -> 1000
        val r2 = BrowseParser.parse(makePlaylistResponse("1,000 songs • 40 hours"), "VLPLtest") as BrowseResult.PlaylistDetail
        assertEquals(1000, r2.playlist.count)

        // 100 şarkı -> 100
        val r3 = BrowseParser.parse(makePlaylistResponse("100 şarkı"), "VLPLtest") as BrowseResult.PlaylistDetail
        assertEquals(100, r3.playlist.count)

        // 50 videos -> 50
        val r4 = BrowseParser.parse(makePlaylistResponse("50 videos"), "VLPLtest") as BrowseResult.PlaylistDetail
        assertEquals(50, r4.playlist.count)

        // 25 tracks -> 25
        val r5 = BrowseParser.parse(makePlaylistResponse("25 tracks"), "VLPLtest") as BrowseResult.PlaylistDetail
        assertEquals(25, r5.playlist.count)

        // Metinde parça sayısı yoksa null
        val r6 = BrowseParser.parse(makePlaylistResponse("Albüm • 2024"), "VLPLtest") as BrowseResult.PlaylistDetail
        assertNull(r6.playlist.count)

        // secondSubtitle null ise null
        val r7 = BrowseParser.parse(makePlaylistResponse(null), "VLPLtest") as BrowseResult.PlaylistDetail
        assertNull(r7.playlist.count)
    }
}
