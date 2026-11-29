package com.ysiken.music.data.auth

import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeAccountApiTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val api = YouTubeAccountApi(OkHttpClient())

    @Test
    fun `account menu header yields name email handle and thumbnail`() {
        val root = json.parseToJsonElement(
            """
            {
              "actions": [
                {
                  "openPopupAction": {
                    "popup": {
                      "multiPageMenuRenderer": {
                        "header": {
                          "activeAccountHeaderRenderer": {
                            "accountName": { "runs": [{ "text": "Hasan" }] },
                            "email": { "runs": [{ "text": "hasan@example.com" }] },
                            "channelHandle": { "runs": [{ "text": "@hasan" }] },
                            "accountPhoto": {
                              "thumbnails": [
                                { "url": "https://example.com/avatar=s88" },
                                { "url": "https://example.com/avatar=s176" }
                              ]
                            }
                          }
                        }
                      }
                    }
                  }
                }
              ]
            }
            """.trimIndent(),
        ).let { it as kotlinx.serialization.json.JsonObject }

        val account = api.parseActiveAccount(root)

        assertEquals("Hasan", account?.name)
        assertEquals("hasan@example.com", account?.email)
        assertEquals("@hasan", account?.channelHandle)
        assertEquals("https://example.com/avatar", account?.thumbnail)
    }

    @Test
    fun `missing account header returns null`() {
        val root = json.parseToJsonElement("""{"actions": []}""")
            as kotlinx.serialization.json.JsonObject

        assertNull(api.parseActiveAccount(root))
    }
}
