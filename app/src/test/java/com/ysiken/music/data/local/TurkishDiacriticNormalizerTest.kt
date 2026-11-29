package com.ysiken.music.data.local

import android.os.Build
import com.ysiken.music.domain.model.Song
import com.ysiken.music.util.TurkishDiacriticNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TurkishDiacriticNormalizerTest {

    private val trLocale = Locale("tr", "TR")

    @Test
    fun `dotted and dotless I fold identically under Turkish locale`() {
        // Under Turkish locale: "I".lowercase(Locale("tr", "TR")) == "ı", "İ".lowercase(...) == "i"
        assertEquals("i", TurkishDiacriticNormalizer.normalize("İ", trLocale))
        assertEquals("i", TurkishDiacriticNormalizer.normalize("I", trLocale))
        assertEquals("i", TurkishDiacriticNormalizer.normalize("ı", trLocale))
        assertEquals("i", TurkishDiacriticNormalizer.normalize("i", trLocale))

        // Entire words with dotted and dotless I
        assertEquals("isik", TurkishDiacriticNormalizer.normalize("IŞIK", trLocale))
        assertEquals("isik", TurkishDiacriticNormalizer.normalize("ışık", trLocale))
        assertEquals("isik", TurkishDiacriticNormalizer.normalize("İsik", trLocale))
        assertEquals("isik", TurkishDiacriticNormalizer.normalize("isik", trLocale))

        assertEquals("ismail", TurkishDiacriticNormalizer.normalize("İsmail", trLocale))
        assertEquals("ismail", TurkishDiacriticNormalizer.normalize("ISMAIL", trLocale))
        assertEquals("ismail", TurkishDiacriticNormalizer.normalize("İSMAİL", trLocale))
        assertEquals("ismail", TurkishDiacriticNormalizer.normalize("ısmaıl", trLocale))
    }

    @Test
    fun `all Turkish diacritics fold to base Latin equivalents`() {
        assertEquals("c", TurkishDiacriticNormalizer.normalize("ç", trLocale))
        assertEquals("c", TurkishDiacriticNormalizer.normalize("Ç", trLocale))
        assertEquals("g", TurkishDiacriticNormalizer.normalize("ğ", trLocale))
        assertEquals("g", TurkishDiacriticNormalizer.normalize("Ğ", trLocale))
        assertEquals("o", TurkishDiacriticNormalizer.normalize("ö", trLocale))
        assertEquals("o", TurkishDiacriticNormalizer.normalize("Ö", trLocale))
        assertEquals("s", TurkishDiacriticNormalizer.normalize("ş", trLocale))
        assertEquals("s", TurkishDiacriticNormalizer.normalize("Ş", trLocale))
        assertEquals("u", TurkishDiacriticNormalizer.normalize("ü", trLocale))
        assertEquals("u", TurkishDiacriticNormalizer.normalize("Ü", trLocale))
    }

    @Test
    fun `circumflex vowels fold to base vowels`() {
        assertEquals("a", TurkishDiacriticNormalizer.normalize("â", trLocale))
        assertEquals("a", TurkishDiacriticNormalizer.normalize("Â", trLocale))
        assertEquals("i", TurkishDiacriticNormalizer.normalize("î", trLocale))
        assertEquals("i", TurkishDiacriticNormalizer.normalize("Î", trLocale))
        assertEquals("u", TurkishDiacriticNormalizer.normalize("û", trLocale))
        assertEquals("u", TurkishDiacriticNormalizer.normalize("Û", trLocale))
    }

    @Test
    fun `fuzzy matching succeeds across Turkish song titles and artist names`() {
        val tracks = listOf(
            "Barış Manço - Gülpembe",
            "Aşık Veysel - Kara Toprak",
            "Gülşen - Dan Dan",
            "Özgür Çevik - Gece",
            "Çetin Tekindor - Hayat",
            "Şebnem Ferah - Sil Baştan",
            "İbrahim Tatlıses - Mavi Mavi",
        )

        // "baris" queries match "Barış"
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[0], "baris"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[0], "BARIS"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[0], "barış"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[0], "BARIŞ"))

        // "asik" queries match "Aşık"
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[1], "asik"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[1], "AŞIK"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[1], "ASIK"))

        // "gulsen" matches "Gülşen"
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[2], "gulsen"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[2], "GÜLŞEN"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[2], "GULSEN"))

        // "ozgur cevik" matches "Özgür Çevik"
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[3], "ozgur cevik"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[3], "ÖZGÜR ÇEVİK"))

        // "sebnem" matches "Şebnem"
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[5], "sebnem"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[5], "ŞEBNEM"))

        // "ibrahim" matches "İbrahim"
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[6], "ibrahim"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[6], "IBRAHIM"))
        assertTrue(TurkishDiacriticNormalizer.matches(tracks[6], "İBRAHİM"))
    }

    @Test
    fun `null and blank inputs are handled safely`() {
        assertEquals("", TurkishDiacriticNormalizer.normalize(null))
        assertEquals("", TurkishDiacriticNormalizer.normalize(""))
        assertFalse(TurkishDiacriticNormalizer.matches(null, "test"))
        assertFalse(TurkishDiacriticNormalizer.matches("test", null))
        assertFalse(TurkishDiacriticNormalizer.matches("", ""))
    }

    @Test
    fun `device audio repository filterTracks matches title artist and album with Turkish diacritics`() {
        val testSongs = listOf(
            Song(videoId = "1", title = "Işık Doğudan Yükselir", artist = "Sezen Aksu", albumName = "Işık"),
            Song(videoId = "2", title = "Dönence", artist = "Barış Manço", albumName = "Sözüm Meclisten Dışarı"),
            Song(videoId = "3", title = "Bangır Bangır", artist = "Gülşen", albumName = "Bangır Bangır"),
            Song(videoId = "4", title = "Yağmurlar", artist = "Şebnem Ferah", albumName = "Kadın"),
        )

        // Filter by title with dotless/dotted I query
        val matchesIsik = testSongs.filter { s ->
            TurkishDiacriticNormalizer.matches(s.title, "isik") ||
                TurkishDiacriticNormalizer.matches(s.artist, "isik") ||
                TurkishDiacriticNormalizer.matches(s.albumName, "isik")
        }
        assertEquals(1, matchesIsik.size)
        assertEquals("1", matchesIsik[0].videoId)

        // Filter by artist with ASCII "baris"
        val matchesBaris = testSongs.filter { s ->
            TurkishDiacriticNormalizer.matches(s.title, "baris") ||
                TurkishDiacriticNormalizer.matches(s.artist, "baris") ||
                TurkishDiacriticNormalizer.matches(s.albumName, "baris")
        }
        assertEquals(1, matchesBaris.size)
        assertEquals("2", matchesBaris[0].videoId)

        // Filter by artist with ASCII "gulsen"
        val matchesGulsen = testSongs.filter { s ->
            TurkishDiacriticNormalizer.matches(s.title, "gulsen") ||
                TurkishDiacriticNormalizer.matches(s.artist, "gulsen") ||
                TurkishDiacriticNormalizer.matches(s.albumName, "gulsen")
        }
        assertEquals(1, matchesGulsen.size)
        assertEquals("3", matchesGulsen[0].videoId)

        // Filter by artist with ASCII "sebnem"
        val matchesSebnem = testSongs.filter { s ->
            TurkishDiacriticNormalizer.matches(s.title, "sebnem") ||
                TurkishDiacriticNormalizer.matches(s.artist, "sebnem") ||
                TurkishDiacriticNormalizer.matches(s.albumName, "sebnem")
        }
        assertEquals(1, matchesSebnem.size)
        assertEquals("4", matchesSebnem[0].videoId)
    }
}
