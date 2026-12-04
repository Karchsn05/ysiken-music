package com.ysiken.music.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Y2 — host allowlist ve nokta sınırlı eşleşme testleri. */
class NetworkHostPolicyTest {

    @Test
    fun `innerTube baseUrl allows only youtube and googleapis hosts`() {
        assertTrue(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://music.youtube.com/youtubei/v1/"))
        assertTrue(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://www.youtube.com/youtubei/v1/"))
        assertTrue(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://youtubei.googleapis.com/youtubei/v1/"))

        assertFalse(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("http://music.youtube.com/youtubei/v1/"))
        assertFalse(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://evil.example/youtubei/v1/"))
        assertFalse(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://youtube.com.evil.example/"))
        assertFalse(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://evil-youtube.com/"))
        assertFalse(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://music.youtube.com@evil.example/"))
        assertFalse(NetworkHostPolicy.isAllowedInnerTubeBaseUrl("https://music.youtube.com\\@evil.example/"))
    }

    @Test
    fun `session cookies are scoped to google and youtube hosts`() {
        assertTrue(NetworkHostPolicy.isSessionHost("music.youtube.com"))
        assertTrue(NetworkHostPolicy.isSessionHost("www.youtube.com"))
        assertTrue(NetworkHostPolicy.isSessionHost("accounts.google.com"))
        assertTrue(NetworkHostPolicy.isSessionHost("youtubei.googleapis.com"))
        assertTrue(NetworkHostPolicy.isSessionHost("rr1---sn-abc.googlevideo.com"))

        assertFalse(NetworkHostPolicy.isSessionHost("evil.example"))
        assertFalse(NetworkHostPolicy.isSessionHost("evil-youtube.com"))
        assertFalse(NetworkHostPolicy.isSessionHost("youtube.com.evil.example"))

        assertTrue(NetworkHostPolicy.isVkHost("vk.com"))
        assertTrue(NetworkHostPolicy.isCookieHost("m.vk.com"))
        assertFalse(NetworkHostPolicy.isCookieHost("evil.example"))
    }

    @Test
    fun `referer and origin must be google URLs`() {
        assertTrue(NetworkHostPolicy.isAllowedGoogleUrl("https://music.youtube.com"))
        assertTrue(NetworkHostPolicy.isAllowedGoogleUrl("https://www.youtube.com/"))
        assertFalse(NetworkHostPolicy.isAllowedGoogleUrl("https://evil.example/"))
        assertFalse(NetworkHostPolicy.isAllowedGoogleUrl("http://music.youtube.com/"))
    }
}
