package com.ysiken.music.data.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistLinkParserTest {

    private fun parse(input: String) = PlaylistLinkParser.parse(input)

    @Test
    fun `youtube urls with list param are detected`() {
        val p = parse("https://music.youtube.com/playlist?list=PLabc123xyz")
        assertTrue(p is PlaylistLinkParser.Parsed.Playlist)
        p as PlaylistLinkParser.Parsed.Playlist
        assertEquals(ImportPlatform.YOUTUBE, p.platform)
        assertEquals("PLabc123xyz", p.id)
    }

    @Test
    fun `scheme less youtube urls still parse`() {
        val p = parse("music.youtube.com/playlist?list=PLqkyU9sNsyas3lJ3yv87CQrB_R4gT9oN5")
        p as PlaylistLinkParser.Parsed.Playlist
        assertEquals(ImportPlatform.YOUTUBE, p.platform)
        assertEquals("PLqkyU9sNsyas3lJ3yv87CQrB_R4gT9oN5", p.id)
    }

    @Test
    fun `vl prefix is stripped for youtube`() {
        val p = parse("https://www.youtube.com/watch?v=abc&list=VLPLxyz")
        p as PlaylistLinkParser.Parsed.Playlist
        assertEquals("PLxyz", p.id)
    }

    @Test
    fun `bare ids work`() {
        val pl = parse("PLqkyU9sNsyas3lJ3yv87CQrB_R4gT9oN5")
        assertTrue(pl is PlaylistLinkParser.Parsed.Playlist)
        pl as PlaylistLinkParser.Parsed.Playlist
        assertEquals(ImportPlatform.YOUTUBE, pl.platform)
        assertEquals("PLqkyU9sNsyas3lJ3yv87CQrB_R4gT9oN5", pl.id)

        val vl = parse("VLPLabc")
        vl as PlaylistLinkParser.Parsed.Playlist
        assertEquals("PLabc", vl.id)
    }

    @Test
    fun `album playlist ids pass through unmodified`() {
        val p = parse("OLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M")
        p as PlaylistLinkParser.Parsed.Playlist
        assertEquals("OLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M", p.id)
    }

    @Test
    fun `spotify urls and uris are detected`() {
        val url = parse("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc")
        url as PlaylistLinkParser.Parsed.Playlist
        assertEquals(ImportPlatform.SPOTIFY, url.platform)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", url.id)

        val intl = parse("https://open.spotify.com/intl-tr/playlist/37i9dQZF1DXcBWIGoYBM5M")
        intl as PlaylistLinkParser.Parsed.Playlist
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", intl.id)

        val uri = parse("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M")
        uri as PlaylistLinkParser.Parsed.Playlist
        assertEquals(ImportPlatform.SPOTIFY, uri.platform)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", uri.id)
    }

    @Test
    fun `deezer urls with locale prefixes are detected`() {
        val plain = parse("https://www.deezer.com/playlist/908622995")
        plain as PlaylistLinkParser.Parsed.Playlist
        assertEquals(ImportPlatform.DEEZER, plain.platform)
        assertEquals("908622995", plain.id)

        val locale = parse("https://www.deezer.com/us/playlist/908622995")
        locale as PlaylistLinkParser.Parsed.Playlist
        assertEquals("908622995", locale.id)
    }

    @Test
    fun `apple music urls accept pl hex ids`() {
        val p = parse("https://music.apple.com/tr/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb")
        p as PlaylistLinkParser.Parsed.Playlist
        assertEquals(ImportPlatform.APPLE_MUSIC, p.platform)
        assertEquals("pl.f4d106fed2bd41149aaacabb233eb5eb", p.id)
    }

    @Test
    fun `unrelated links are rejected`() {
        assertTrue(parse("https://google.com/search?q=x") is PlaylistLinkParser.Parsed.Unsupported)
        assertTrue(parse("https://youtube.com.evil.example/playlist?list=PLabc") is PlaylistLinkParser.Parsed.Unsupported)
        assertTrue(parse("https://open.spotify.com.evil.example/playlist/abc") is PlaylistLinkParser.Parsed.Unsupported)
        assertTrue(parse("https://music.apple.com.evil.example/tr/playlist/name/123") is PlaylistLinkParser.Parsed.Unsupported)
        assertTrue(parse("") is PlaylistLinkParser.Parsed.Unsupported)
        assertTrue(parse("selam nasılsın") is PlaylistLinkParser.Parsed.Unsupported)
    }

    @Test
    fun `bounded playlist sources have explicit partial import notices`() {
        assertTrue(importTruncationNotice(ImportPlatform.YOUTUBE).isNotBlank())
        assertTrue(importTruncationNotice(ImportPlatform.SPOTIFY).contains("eksik olabilir"))
        assertTrue(importTruncationNotice(ImportPlatform.DEEZER).isNotBlank())
    }
}
