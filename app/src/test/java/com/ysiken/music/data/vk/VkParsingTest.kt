package com.ysiken.music.data.vk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VkParsingTest {

    @Test
    fun `direct audio urls remain unchanged by decoder`() {
        val directMp3 = "https://psv4.vkuseraudio.net/s/v1/audios/sample_track.mp3"
        assertEquals(directMp3, VkAudioDecoder.decode(directMp3))

        val directM3u8 = "https://cs1-32v4.vkuseraudio.net/p1/index.m3u8"
        assertEquals(directM3u8, VkAudioDecoder.decode(directM3u8))
    }

    @Test
    fun `audio_api_unavailable decodes into valid cdn stream`() {
        val raw = "https://m.vk.ru/mp3/audio_api_unavailable.mp3?extra=AI5ZttHxoK9wEhzQBNnkmuPJuvLHneLZDfvLsgWXrJKTvtzHDKnVzhy4zdnWv1q3odf2D1P1BY1Py3C3zxvmwxr6n2vzAgmZrNjgBc4ODMrblY8Xsee1DZfctLyVlxzYDe9HrxHvEMPcyJjktLHTnhvIl2uODwvvzhf6mfPitM8YqMnNrNfOzh0VAuP0BNzvzeXksMTRCgj0DdjxDfvZnJfnDOvhl3vOz2K9DJzgsffjEe8OzM9AAOTnngzzDwnYEdnNsxrjC2HTmgPIp1nPl2HYDdjdsKfoAu9gzvL4qMnZtwrbnI1dmY42#AqS3otK"
        val decoded = VkAudioDecoder.decode(raw, 1020794612L)
        assertTrue("Decoded URL should start with https://", decoded.startsWith("https://"))
        assertTrue("Decoded URL should contain index.m3u8", decoded.contains("index.m3u8"))
        assertEquals("https://cs1-62v4.vkuseraudio.ru/s/v1/ac/0CweldUxtLexBtdvWvbXUAcwL5Mw-jx3sVI4KBJUqzHktk2hIY-Vgz3oeIdj2Z2gtQ8FhWWENY4aiOIHCgoMZJFvJYHf8TclAwYpSmJ6zhuQ11OEUA6N7F1UG7-vArYFjJJ4CB36bZd0tzivdt4MxBt64f7HNUFMoqcbJhjOFuNbO9c/index.m3u8?siren=1", decoded)
    }

    @Test
    fun `title splitting separates artist and song name`() {
        val raw1 = "Daft Punk - Get Lucky.flac"
        val parts1 = raw1.removeSuffix(".flac").split(" - ", limit = 2)
        assertEquals("Daft Punk", parts1[0].trim())
        assertEquals("Get Lucky", parts1[1].trim())

        val raw2 = "Queen — Bohemian Rhapsody.wav"
        val parts2 = raw2.removeSuffix(".wav").split(" — ", limit = 2)
        assertEquals("Queen", parts2[0].trim())
        assertEquals("Bohemian Rhapsody", parts2[1].trim())
    }

    @Test
    fun `format byte size to megabytes`() {
        val bytes = 35_651_584L // ~34.0 MB
        val mb = String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        assertEquals("34.0 MB", mb)
    }

    @Test
    fun `format seconds duration to mm ss`() {
        fun format(sec: Long): String {
            val m = sec / 60
            val s = sec % 60
            return "%d:%02d".format(m, s)
        }
        assertEquals("3:45", format(225L))
        assertEquals("0:09", format(9L))
    }

    @Test
    fun `search result count is bounded to limit reload request fanout`() {
        assertEquals(1, boundedVkSearchCount(0))
        assertEquals(30, boundedVkSearchCount(30))
        assertEquals(60, boundedVkSearchCount(10_000))
    }

    @Test
    fun `unverified VK mp3 bitrate is not labeled as 320 kbps`() {
        assertEquals("MP3 (bitrate bilinmiyor)", vkAudioQuality("Song", "Artist").label)
        assertEquals("FLAC (Kayıpsız)", vkAudioQuality("Song FLAC", "Artist").label)
    }

    // ---- VkAudioParsing KONTRAT TESTLERİ ----
    // VK şeması kayarsa uygulama çökmez; index sözleşmesi burada sabitlenir.

    @Test
    fun `data audio row parses with contract indexes`() {
        // [13] = hashes sözleşmesi: 14 elemanlı satır
        val row = """[456239017,-200174684,"","Get Lucky","Daft Punk",249,0,0,0,0,0,"","","c82f/7911bb/actionHash/5/66/urlHash/7"]"""
        val entry = VkAudioParsing.parseDataAudio(row)
        assertEquals(456239017L, entry?.audioId)
        assertEquals(-200174684L, entry?.ownerId)
        assertEquals("Get Lucky", entry?.title)
        assertEquals("Daft Punk", entry?.artist)
        assertEquals(249L, entry?.durationSec)
        assertEquals("actionHash", entry?.actionHash)
        assertEquals("urlHash", entry?.urlHash)
        assertEquals("-200174684_456239017_actionHash_urlHash", entry?.reloadId)
    }

    @Test
    fun `data audio row with html escapes is unescaped`() {
        // HTML'de boş string &quot;&quot; (İKİ tırnak) olarak gelir — tek &quot; bozuk JSON üretir
        val row = """[456,-200,&quot;&quot;,&quot;Get &amp; Lucky&quot;,&quot;Artist&quot;,100,0,0,0,0,0,"","a/b/c/d/e/f"]"""
        val entry = VkAudioParsing.parseDataAudio(row)
        assertEquals("Get & Lucky", entry?.title)
        assertEquals("Artist", entry?.artist)
    }

    @Test
    fun `malformed data audio rows return null`() {
        assertEquals(null, VkAudioParsing.parseDataAudio("not json"))
        assertEquals(null, VkAudioParsing.parseDataAudio("""["abc",123,"","T","A",10]""")) // audioId sayı değil
        assertEquals(null, VkAudioParsing.parseDataAudio("""[123]""")) // ownerId yok
    }

    @Test
    fun `short data audio row is tolerated with empty hashes`() {
        val row = """[456,-200,"","Şarkı","Sanatçı",100]"""
        val entry = VkAudioParsing.parseDataAudio(row)
        assertEquals("Şarkı", entry?.title)
        assertEquals("", entry?.actionHash)
        assertEquals("", entry?.urlHash)
        // Boş hash → lazy "vk:stream:" fallback'i devreye girer (çalma garantisi)
        assertEquals("-200_456__", entry?.reloadId)
    }

    @Test
    fun `reload chunk parses urls and keys by owner audio`() {
        // reload satırı sözleşmesi: [audioId, ownerId, url] → anahtar "ownerId_audioId"
        val contractBody = """{"data":[[[456239017,-200174684,"https://psv4.vkuseraudio.net/s/v1/audios/song.mp3?extra=x"]]]}"""
        val map = VkAudioParsing.parseReloadChunk(contractBody, 1020794612L)
        assertEquals(
            "https://psv4.vkuseraudio.net/s/v1/audios/song.mp3?extra=x",
            map["-200174684_456239017"],
        )
    }

    @Test
    fun `reload chunk m3u8 urls are rewritten to mp3`() {
        val body = """{"data":[[[456239017,-200174684,"https://cs1-32v4.vkuseraudio.net/0aa1/audios/0bb2/index.m3u8"]]]}"""
        val map = VkAudioParsing.parseReloadChunk(body, 0L)
        assertEquals("https://cs1-32v4.vkuseraudio.net/audios/0bb2.mp3", map["-200174684_456239017"])
    }

    @Test
    fun `reload chunk m3u8 with uppercase hex stays unchanged`() {
        // Tolerans: regex lowercase hex bekler; eşleşmezse URL dokunulmadan geçer
        val body = """{"data":[[[456239017,-200174684,"https://cs1-62v4.vkuseraudio.ru/s/v1/ac/0CweldUxtLexBtdvWvbXU/index.m3u8?siren=1"]]]}"""
        val map = VkAudioParsing.parseReloadChunk(body, 0L)
        assertEquals(
            "https://cs1-62v4.vkuseraudio.ru/s/v1/ac/0CweldUxtLexBtdvWvbXU/index.m3u8?siren=1",
            map["-200174684_456239017"],
        )
    }

    @Test
    fun `reload chunk tolerates broken bodies and blank urls`() {
        assertEquals(emptyMap<String, String>(), VkAudioParsing.parseReloadChunk("""{"error":1}""", 0L))
        assertEquals(emptyMap<String, String>(), VkAudioParsing.parseReloadChunk("not json", 0L))
        val blankUrl = """{"data":[[[456239017,-200174684,""]]]}"""
        assertEquals(emptyMap<String, String>(), VkAudioParsing.parseReloadChunk(blankUrl, 0L))
    }
}
