package com.ysiken.music.core.network.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M1-CHALLENGE-CORE — Alan 4 (arama parserı) adversarial continuation testleri.
 *
 * Hedef: F08'in SearchParser yüzeyini (continuationItemRenderer +
 * onResponseReceivedActions) kırma girişimi:
 *  - appendContinuationItemsAction ve reloadContinuationItemsCommand varyantları,
 *  - BLANK continuation token: asla sonuçlara sızmamalı (SearchViewModel'deki
 *    token döngüsünün tek katman koruması budur),
 *  - bozuk / eksik token yapıları ve boş continuationItems dizisi → null raf,
 *  - yinelenen videoId'li öğeler parserdan OLDUĞU GİBİ geçer (belgelenmiş
 *    risk: tekilleştirme tek başına UI katmanındadır — raporda not edilir).
 *
 * Saf parser: gerçek üretim kodu, ağ/mock yok.
 */
class M1ChallengeSearchParserAdversarialTest {

    private fun json(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    /** Geçerli bir musicResponsiveListItemRenderer şarkı öğesi üretir. */
    private fun songItem(videoId: String, title: String, artist: String): String = """
        {
          "musicResponsiveListItemRenderer": {
            "playlistItemData": { "videoId": "$videoId" },
            "flexColumns": [
              {
                "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [ { "text": "$title" } ] }
                }
              },
              {
                "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [
                    { "text": "$artist" },
                    { "text": " • " },
                    { "text": "3:54" }
                  ] }
                }
              }
            ]
          }
        }
    """.trimIndent()

    private fun continuationItem(token: String): String = """
        {
          "continuationItemRenderer": {
            "continuationEndpoint": {
              "continuationCommand": { "token": "$token" }
            }
          }
        }
    """.trimIndent()

    // =========================================================================
    // 1. onResponseReceivedActions — continuationItemRenderer yolu
    // =========================================================================

    @Test
    fun `appendContinuationItemsAction sarkilari ve tokeni ayristirir`() {
        val raw = """
        {
          "onResponseReceivedActions": [
            {
              "appendContinuationItemsAction": {
                "continuationItems": [
                  ${songItem("v1", "Kuzu Kuzu", "Tarkan")},
                  ${songItem("v2", "Yalnızlık", "Duman")},
                  ${continuationItem("tok_page2")}
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val shelf = SearchParser.parseShelf(json(raw))
        assertNotNull("continuation yanıtı raf döndürmeli", shelf)
        assertEquals("Şarkılar", shelf!!.title)
        assertEquals(listOf("v1", "v2"), shelf.songs.map { it.videoId })
        assertEquals("Kuzu Kuzu", shelf.songs[0].title)
        assertEquals("Tarkan", shelf.songs[0].artist)
        assertEquals(234L, shelf.songs[0].durationSec)
        assertEquals("tok_page2", shelf.continuation)
    }

    @Test
    fun `reloadContinuationItemsCommand varyanti de ayristirilir`() {
        val raw = """
        {
          "onResponseReceivedActions": [
            {
              "reloadContinuationItemsCommand": {
                "continuationItems": [
                  ${songItem("v9", "Elleri", "Sıla")},
                  ${continuationItem("tok_reload")}
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val shelf = SearchParser.parseShelf(json(raw))
        assertNotNull(shelf)
        assertEquals(listOf("v9"), shelf!!.songs.map { it.videoId })
        assertEquals("tok_reload", shelf.continuation)
    }

    @Test
    fun `blank continuation token rafa sizmaz - token dongusu korumasi`() {
        // Sunucu bozuk yanıt: token yalnız boşluk. takeIf(isNotBlank) onu
        // YUTMALI; aksi halde SearchViewModel boş tokenla sonsuz sayfa ister.
        val raw = """
        {
          "onResponseReceivedActions": [
            {
              "appendContinuationItemsAction": {
                "continuationItems": [
                  ${songItem("v1", "Kuzu Kuzu", "Tarkan")},
                  ${continuationItem("   ")}
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val shelf = SearchParser.parseShelf(json(raw))
        assertNotNull("içerik dolu olduğu için raf kurulmalı", shelf)
        assertEquals(listOf("v1"), shelf!!.songs.map { it.videoId })
        assertNull("blank token continuation OLMAMALI", shelf.continuation)
    }

    @Test
    fun `eksik token yapisi ve bos continuationItems null raf dondurur`() {
        // continuationCommand var ama token alanı yok → token null.
        val missingToken = """
        {
          "onResponseReceivedActions": [
            {
              "appendContinuationItemsAction": {
                "continuationItems": [
                  ${songItem("v1", "Kuzu Kuzu", "Tarkan")},
                  { "continuationItemRenderer": { "continuationEndpoint": {} } }
                ]
              }
            }
          ]
        }
        """.trimIndent()
        val shelfNoToken = SearchParser.parseShelf(json(missingToken))
        assertNotNull(shelfNoToken)
        assertNull(shelfNoToken!!.continuation)

        // continuationItems boş dizi → hiçbir yol yakalanmaz → null (sayfa sonu).
        val emptyItems = """
        {
          "onResponseReceivedActions": [
            { "appendContinuationItemsAction": { "continuationItems": [] } }
          ]
        }
        """.trimIndent()
        assertNull(SearchParser.parseShelf(json(emptyItems)))

        // Eylem dizisinde ilkel tipler / bozuk nesneler → sessizce atlanır.
        val junkActions = """
        {
          "onResponseReceivedActions": [ 42, "garbage", null ]
        }
        """.trimIndent()
        assertNull(SearchParser.parseShelf(json(junkActions)))
    }

    // =========================================================================
    // 2. Yinelenen videoId — parser katmanı tekilleştirme yapmaz (risk notu)
    // =========================================================================

    @Test
    fun `yinelenen videoId ogeleri parserdan oldugu gibi gecer - tekil tuum UI katmanindadir`() {
        // Adversarial kanıt: sunucu aynı videoId'yi iki kez döndürürse parseShelf
        // ikisini de songs listesine koyar. LazyColumn duplicate-key çökmesini
        // önleyen TEK katman UI'daki distinctBy'dir; bu test o tek katmanın
        // yükünü belgeler (kırma hedefi: parser kendi de tekilleştirmeli miydi?).
        val raw = """
        {
          "onResponseReceivedActions": [
            {
              "appendContinuationItemsAction": {
                "continuationItems": [
                  ${songItem("dup", "Kuzu Kuzu", "Tarkan")},
                  ${songItem("dup", "Kuzu Kuzu", "Tarkan")},
                  ${continuationItem("tok_next")}
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val shelf = SearchParser.parseShelf(json(raw))
        assertNotNull(shelf)
        assertEquals(
            "parser katmanı yinelenenleri AYNEN geçirir (tekilleştirme UI'da)",
            listOf("dup", "dup"),
            shelf!!.songs.map { it.videoId },
        )
        assertTrue(
            "consumers bu listede distinctBy videoId uygulamak ZORUNDADIR",
            shelf.songs.map { it.videoId }.toSet().size < shelf.songs.size,
        )
    }

    // =========================================================================
    // 3. sectionListContinuation yolu — öncelik sırası ve shelf içi token
    // =========================================================================

    @Test
    fun `sectionListContinuation ust seviye tokeni shelf icindeki tokene tercih eder`() {
        val raw = """
        {
          "continuationContents": {
            "sectionListContinuation": {
              "contents": [
                {
                  "musicShelfRenderer": {
                    "contents": [
                      ${songItem("s1", "Her Şeyi Yak", "Duman")},
                      ${songItem("s2", "Bal", "Duman")}
                    ],
                    "continuations": [
                      { "nextContinuationData": { "continuation": "tok_shelf_inner" } }
                    ]
                  }
                }
              ],
              "continuations": [
                { "nextContinuationData": { "continuation": "tok_section_top" } }
              ]
            }
          }
        }
        """.trimIndent()

        val shelf = SearchParser.parseShelf(json(raw))
        assertNotNull(shelf)
        assertEquals(listOf("s1", "s2"), shelf!!.songs.map { it.videoId })
        // Öncelik: sectionListContinuation üst token > shelf içi token.
        assertEquals("tok_section_top", shelf.continuation)
    }
}
