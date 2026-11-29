package com.ysiken.music.data.importer

import com.ysiken.music.domain.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrackMatcherTest {

    private fun song(
        id: String = "v1",
        title: String,
        artist: String,
        durationSec: Long,
    ) = Song(videoId = id, title = title, artist = artist, durationSec = durationSec)

    @Test
    fun `exact match with in-window duration is accepted`() {
        val track = ImportedTrack("Blinding Lights", "The Weeknd", durationMs = 200_000)
        val candidate = song(title = "Blinding Lights", artist = "The Weeknd", durationSec = 202)
        assertNotNull(TrackMatcher.best(track, listOf(candidate)))
    }

    @Test
    fun `five second window is preferred per spec`() {
        val track = ImportedTrack("Stand By Me", "Ben E. King", durationMs = 176_000)
        val inWindow = song(id = "near", title = "Stand By Me", artist = "Ben E. King", durationSec = 178)
        val offWindow = song(id = "far", title = "Stand By Me", artist = "Ben E. King", durationSec = 240)
        val best = TrackMatcher.best(track, listOf(offWindow, inWindow))
        assertEquals("near", best?.videoId)
    }

    @Test
    fun `completely different song is rejected`() {
        val track = ImportedTrack("Blinding Lights", "The Weeknd", durationMs = 200_000)
        val candidate = song(title = "Kalan Zaman", artist = "Mor ve Ötesi", durationSec = 214)
        assertNull(TrackMatcher.best(track, listOf(candidate)))
    }

    @Test
    fun `a shared common title word is not enough to accept a different song`() {
        val track = ImportedTrack("Stay", "Rihanna", durationMs = 240_000)
        val candidate = song(title = "Stay With Me", artist = "Sam Smith", durationSec = 240)
        assertNull(TrackMatcher.best(track, listOf(candidate)))
    }

    @Test
    fun `an exact generic title still needs an artist match`() {
        val track = ImportedTrack("Home", "Edward Sharpe", durationMs = 240_000)
        val candidate = song(title = "Home", artist = "Another Artist", durationSec = 240)
        assertNull(TrackMatcher.best(track, listOf(candidate)))
    }

    @Test
    fun `artist overlap uses complete tokens rather than substrings`() {
        val track = ImportedTrack("Song", "Art", durationMs = 0)
        val candidate = song(title = "Song", artist = "Artist", durationSec = 0)
        assertNull(TrackMatcher.best(track, listOf(candidate)))
    }

    @Test
    fun `noise suffixes in titles do not block matching`() {
        val track = ImportedTrack("Blinding Lights (Official Video)", "The Weeknd", durationMs = 200_000)
        val candidate = song(title = "Blinding Lights", artist = "The Weeknd", durationSec = 200)
        assertNotNull(TrackMatcher.best(track, listOf(candidate)))
    }

    @Test
    fun `multi artist source strings still hit the lead artist`() {
        val track = ImportedTrack("Danza Kuduro", "Luis Ortiz, Don Omar", durationMs = 0)
        val candidate = song(title = "Danza Kuduro", artist = "Don Omar", durationSec = 231)
        assertNotNull(TrackMatcher.best(track, listOf(candidate)))
    }

    @Test
    fun `normalize strips punctuation and lowercases`() {
        assertEquals("blinding lights official video", TrackMatcher.normalize("Blinding Lights (Official Video!)"))
        assertEquals("g n r", TrackMatcher.normalize("G.N.R"))
    }

    @Test
    fun `similarity is symmetric and bounded`() {
        assertEquals(1.0, TrackMatcher.similarity("same", "same"), 0.001)
        val a = TrackMatcher.similarity("abcdefgh", "abcxefgh")
        val b = TrackMatcher.similarity("abcxefgh", "abcdefgh")
        assertEquals(a, b, 0.0001)
        assert(a in 0.0..1.0)
    }
}
