package com.ysiken.music.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class YouTubeCookieTest {

    @Test
    fun `parse reads cookie values including base64 equals signs`() {
        val parsed = YouTubeCookie.parse(
            "SAPISID=abc123; __Secure-3PAPISID=def==; VISITOR_INFO1_LIVE=visitor",
        )

        assertEquals("abc123", parsed["SAPISID"])
        assertEquals("def==", parsed["__Secure-3PAPISID"])
        assertEquals("visitor", parsed["VISITOR_INFO1_LIVE"])
    }

    @Test
    fun `normalize trims and removes duplicate cookie names`() {
        val normalized = YouTubeCookie.normalize(
            " SAPISID=abc123 ;  PREF=f1=1 ; SAPISID=should-not-win ; HSID=hsid ",
        )

        assertEquals("SAPISID=abc123; PREF=f1=1; HSID=hsid", normalized)
    }

    @Test
    fun `sapisid prefers SAPISID and falls back to secure cookie`() {
        assertEquals(
            "primary",
            YouTubeCookie.sapisid("SAPISID=primary; __Secure-3PAPISID=fallback"),
        )
        assertEquals(
            "fallback",
            YouTubeCookie.sapisid("__Secure-3PAPISID=fallback"),
        )
        assertNull(YouTubeCookie.sapisid("PREF=f1=1"))
    }

    @Test
    fun `hasSapisid is false for anonymous cookie`() {
        assertFalse(YouTubeCookie.hasSapisid("PREF=f1=1; VISITOR_INFO1_LIVE=v"))
        assertTrue(YouTubeCookie.hasSapisid("SAPISID=abc"))
    }

    @Test
    fun `authorization matches SAPISIDHASH specification`() {
        val cookie = "SAPISID=abc123"
        val timestamp = 1_729_000_000L
        val origin = "https://music.youtube.com"
        val expectedHash = MessageDigest.getInstance("SHA-1")
            .digest("$timestamp abc123 $origin".toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

        assertEquals(
            "SAPISIDHASH ${timestamp}_$expectedHash",
            YouTubeCookie.authorization(cookie, origin, timestamp),
        )
    }

    @Test
    fun `session signed-in state follows cookie content`() {
        assertTrue(YouTubeSession(cookie = "SAPISID=abc").isLoggedIn)
        assertTrue(YouTubeSession(cookie = "__Secure-3PAPISID=abc").isLoggedIn)
        assertFalse(YouTubeSession(cookie = "PREF=f1=1").isLoggedIn)
    }

    @Test
    fun `session toString does not leak cookie`() {
        val session = YouTubeSession(
            cookie = "SAPISID=super-secret-cookie",
            accountName = "Hasan",
        )

        val text = session.toString()

        assertFalse(text.contains("super-secret-cookie"))
        assertFalse(text.contains("SAPISID"))
        assertTrue(text.contains("Hasan"))
    }
}
