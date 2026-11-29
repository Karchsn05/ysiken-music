package com.ysiken.music.data.auth

import android.webkit.CookieManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class YouTubeCookieScopingTest {

    @Test
    fun clearYouTubeWebCookies_scopesCleanupAndPreservesThirdPartyCookies() {
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)

        // Set third-party session cookies (e.g. VKontakte)
        manager.setCookie("https://oauth.vk.com", "remixsid=vk_active_session_token_123; Path=/")
        manager.setCookie("https://vk.com", "remixsid=vk_active_session_token_123; Path=/; Domain=.vk.com")

        // Set YouTube and Google session cookies
        manager.setCookie("https://music.youtube.com", "SAPISID=yt_sapisid_token; Path=/; Domain=.youtube.com")
        manager.setCookie("https://music.youtube.com", "PREF=f1=1; Path=/; Domain=.youtube.com")
        manager.setCookie("https://accounts.google.com", "SID=google_sid_token; Path=/; Domain=.google.com")

        // Run scoped cookie cleanup
        clearYouTubeWebCookies()

        // Verify VK session is intact and not wiped by global removeAllCookies
        val vkOauthCookies = manager.getCookie("https://oauth.vk.com").orEmpty()
        assertTrue(
            "VK OAuth cookies must be preserved across YouTube logout",
            vkOauthCookies.contains("remixsid=vk_active_session_token_123"),
        )

        val vkCookies = manager.getCookie("https://vk.com").orEmpty()
        assertTrue(
            "VK domain cookies must be preserved across YouTube logout",
            vkCookies.contains("remixsid=vk_active_session_token_123"),
        )
    }
}
