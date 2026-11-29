package com.ysiken.music.data.importer

import com.ysiken.music.data.hifi.ArchiveOrgRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistRegexScraperTest {

    @Test
    fun `VALID_PLAYLIST_REGEX matches all supported YouTube playlist prefixes`() {
        val regex = PlaylistLinkParser.VALID_PLAYLIST_REGEX

        // Standard playlists (PL)
        assertTrue(regex.matches("PL4fGSI1pDJn6O1LS0XSdF3RyO0KQ_EOlo"))
        assertTrue(regex.matches("VLPL4fGSI1pDJn6O1LS0XSdF3RyO0KQ_EOlo"))

        // YouTube mix and radio playlists (RD)
        assertTrue(regex.matches("RDAMVM9bZkp7q19f0"))
        assertTrue(regex.matches("RDCLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M"))
        assertTrue(regex.matches("RDTMAK5uy_abc123"))
        assertTrue(regex.matches("RDEMxyz_987"))
        assertTrue(regex.matches("VLRDAMVM9bZkp7q19f0"))

        // Album playlists (OLAK5uy_)
        assertTrue(regex.matches("OLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M"))
        assertTrue(regex.matches("VLOLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M"))

        // Liked Music (LM)
        assertTrue(regex.matches("LM"))
        assertTrue(regex.matches("VLLM"))

        // Album browse IDs (MPREb_)
        assertTrue(regex.matches("MPREb_kXo7ABC123"))
        assertTrue(regex.matches("VLMPREb_kXo7ABC123"))

        // Virtual Library direct (VL)
        assertTrue(regex.matches("VLPLxyz"))

        // Invalid playlist IDs
        assertFalse(regex.matches("invalid_id"))
        assertFalse(regex.matches("https://google.com"))
        assertFalse(regex.matches("spotify:playlist:123"))
    }

    @Test
    fun `PlaylistLinkParser parses bare mix radio and liked music IDs`() {
        // RD Mix
        val rd = PlaylistLinkParser.parse("RDAMVM9bZkp7q19f0")
        assertTrue(rd is PlaylistLinkParser.Parsed.Playlist)
        assertEquals(ImportPlatform.YOUTUBE, (rd as PlaylistLinkParser.Parsed.Playlist).platform)
        assertEquals("RDAMVM9bZkp7q19f0", rd.id)

        // Liked Music (LM)
        val lm = PlaylistLinkParser.parse("LM")
        assertTrue(lm is PlaylistLinkParser.Parsed.Playlist)
        assertEquals(ImportPlatform.YOUTUBE, (lm as PlaylistLinkParser.Parsed.Playlist).platform)
        assertEquals("LM", lm.id)

        // VLLM
        val vllm = PlaylistLinkParser.parse("VLLM")
        assertTrue(vllm is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("LM", (vllm as PlaylistLinkParser.Parsed.Playlist).id)

        // MPREb_ album
        val mpreb = PlaylistLinkParser.parse("MPREb_kXo7ABC123")
        assertTrue(mpreb is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("MPREb_kXo7ABC123", (mpreb as PlaylistLinkParser.Parsed.Playlist).id)

        // OLAK5uy_
        val olak = PlaylistLinkParser.parse("OLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M")
        assertTrue(olak is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("OLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M", (olak as PlaylistLinkParser.Parsed.Playlist).id)
    }

    @Test
    fun `PlaylistLinkParser parses full URLs containing mix radio and album playlist params`() {
        val mixUrl = "https://music.youtube.com/watch?v=9bZkp7q19f0&list=RDAMVM9bZkp7q19f0"
        val parsedMix = PlaylistLinkParser.parse(mixUrl)
        assertTrue(parsedMix is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("RDAMVM9bZkp7q19f0", (parsedMix as PlaylistLinkParser.Parsed.Playlist).id)

        val radioUrl = "https://www.youtube.com/playlist?list=RDCLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M"
        val parsedRadio = PlaylistLinkParser.parse(radioUrl)
        assertTrue(parsedRadio is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("RDCLAK5uy_lKcdkRQZtA9tDLWrSgNvKEvYnD2ErE1M", (parsedRadio as PlaylistLinkParser.Parsed.Playlist).id)

        val likedUrl = "https://music.youtube.com/playlist?list=LM"
        val parsedLiked = PlaylistLinkParser.parse(likedUrl)
        assertTrue(parsedLiked is PlaylistLinkParser.Parsed.Playlist)
        assertEquals("LM", (parsedLiked as PlaylistLinkParser.Parsed.Playlist).id)
    }

    @Test
    fun `Spotify scraper regex is attribute-agnostic`() {
        val regex = SpotifyPlaylistFetcher.SPOTIFY_DATA_REGEX

        // Standard attribute order: id first, then type
        val html1 = """<script id="__NEXT_DATA__" type="application/json">{"props":{}}</script>"""
        val match1 = regex.find(html1)
        assertNotNull(match1)
        assertEquals("""{"props":{}}""", match1?.groupValues?.get(1))

        // Inverted attribute order: type first, then id
        val html2 = """<script type="application/json" id="__NEXT_DATA__">{"props":{}}</script>"""
        val match2 = regex.find(html2)
        assertNotNull(match2)
        assertEquals("""{"props":{}}""", match2?.groupValues?.get(1))

        // Single quotes and extra spaces / attributes
        val html3 = """<script async id='__NEXT_DATA__' data-test="true" type="application/json">{"props":{"state":1}}</script>"""
        val match3 = regex.find(html3)
        assertNotNull(match3)
        assertEquals("""{"props":{"state":1}}""", match3?.groupValues?.get(1))
    }

    @Test
    fun `Apple Music scraper regex is attribute-agnostic`() {
        val regex = AppleMusicPlaylistFetcher.APPLE_DATA_REGEX

        // type first, then id
        val html1 = """<script type="application/json" id="serialized-server-data">{"data":[]}</script>"""
        val match1 = regex.find(html1)
        assertNotNull(match1)
        assertEquals("""{"data":[]}""", match1?.groupValues?.get(1))

        // id first, then type
        val html2 = """<script id="serialized-server-data" type="application/json">{"data":[]}</script>"""
        val match2 = regex.find(html2)
        assertNotNull(match2)
        assertEquals("""{"data":[]}""", match2?.groupValues?.get(1))
    }

    @Test
    fun `ArchiveOrg scraper encodes path segments safely without corrupting slashes`() {
        // Multi-level directory path: directory separator '/' must NOT become '%2F'
        val path1 = "disc 1/01 track (Remastered).flac"
        val safe1 = ArchiveOrgRepository.encodePathSegments(path1)
        assertEquals("disc%201/01%20track%20(Remastered).flac", safe1)
        assertTrue(safe1.contains("/"))
        assertFalse(safe1.contains("%2F"))
        assertFalse(safe1.contains(" "))

        // Nested subfolders with leading slash
        val path2 = "/FLAC/CD 2/05 - Song with & symbols!.flac"
        val safe2 = ArchiveOrgRepository.encodePathSegments(path2)
        assertEquals("FLAC/CD%202/05%20-%20Song%20with%20%26%20symbols!.flac", safe2)
        assertFalse(safe2.startsWith("/"))
        assertEquals(2, safe2.count { it == '/' })
    }
}
