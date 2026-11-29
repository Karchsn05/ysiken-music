package com.ysiken.music.data.repository

import com.ysiken.music.core.network.parser.PlayerResult
import com.ysiken.music.domain.model.StreamFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioQualityPickerTest {

    private fun fmt(bitrate: Int) = StreamFormat(
        itag = bitrate,
        url = "https://example.com/$bitrate",
        mimeType = "audio/mp4",
        bitrate = bitrate,
    )

    private fun muxed(itag: Int, height: Int?, bitrate: Int = height?.times(1_000) ?: itag) = StreamFormat(
        itag = itag,
        url = "https://example.com/v$itag",
        mimeType = "video/mp4",
        bitrate = bitrate,
        hasVideo = true,
        height = height,
        isMuxed = true,
    )

    private fun adaptiveVideo(itag: Int, height: Int?, bitrate: Int = height?.times(2_000) ?: itag) = StreamFormat(
        itag = itag,
        url = "https://example.com/a$itag",
        mimeType = "video/mp4",
        bitrate = bitrate,
        hasVideo = true,
        height = height,
        isMuxed = false,
    )

    // YouTube player "bitrate" field is in bits per second (e.g. 129000).
    private val formats = listOf(fmt(320_000), fmt(256_000), fmt(192_000), fmt(128_000), fmt(96_000))

    @Test
    fun `high picks the best available stream`() {
        assertEquals(320_000, MusicRepositoryImpl.pickFormat(formats, "high")?.bitrate)
    }

    @Test
    fun `medium stays at or below the 192 kbps ceiling`() {
        assertEquals(192_000, MusicRepositoryImpl.pickFormat(formats, "medium")?.bitrate)
    }

    @Test
    fun `low picks the smallest usable stream`() {
        assertEquals(96_000, MusicRepositoryImpl.pickFormat(formats, "low")?.bitrate)
    }

    @Test
    fun `low falls back when everything is above the floor`() {
        val onlyHigh = listOf(fmt(256_000))
        assertEquals(256_000, MusicRepositoryImpl.pickFormat(onlyHigh, "low")?.bitrate)
    }

    @Test
    fun `medium falls back to best when nothing fits under the ceiling`() {
        val onlyHigh = listOf(fmt(256_000), fmt(320_000))
        assertEquals(320_000, MusicRepositoryImpl.pickFormat(onlyHigh, "medium")?.bitrate)
    }

    @Test
    fun `empty formats yield null`() {
        assertEquals(null, MusicRepositoryImpl.pickFormat(emptyList(), "high"))
    }

    @Test
    fun `non m4a streams are used when no m4a exists`() {
        val opus = listOf(StreamFormat(1, "u", "audio/webm", 160, 0))
        assertEquals(160, MusicRepositoryImpl.pickFormat(opus, "high")?.bitrate)
    }

    // ---- Klip kalite seçici (pickVideoFormat) ----

    private fun playerResult(formats: List<StreamFormat>) = PlayerResult(
        videoId = "abc", title = "t", author = "a", durationSec = 10,
        thumbnail = "", formats = formats, ok = formats.isNotEmpty(),
    )

    @Test
    fun `video auto picks the highest bitrate muxed`() {
        val result = playerResult(listOf(fmt(128_000), muxed(18, 360), muxed(22, 720)))
        assertEquals(720, result.pickVideoFormat(null)?.height)
    }

    @Test
    fun `video preference picks the nearest muxed height`() {
        val result = playerResult(listOf(fmt(128_000), muxed(18, 360), muxed(22, 720)))
        assertEquals(360, result.pickVideoFormat(480)?.height)
        assertEquals(720, result.pickVideoFormat(720)?.height)
        assertEquals(720, result.pickVideoFormat(1080)?.height)
    }

    @Test
    fun `video returns null when no muxed exists so caller falls back to audio`() {
        val result = playerResult(listOf(fmt(128_000), fmt(256_000)))
        assertNull(result.pickVideoFormat(null))
        assertNull(result.pickVideoFormat(720))
    }

    @Test
    fun `video formats without height still selectable by bitrate`() {
        val result = playerResult(listOf(muxed(18, null, bitrate = 900_000), muxed(22, 720)))
        assertEquals(900_000, result.pickVideoFormat(null)?.bitrate)
    }

    @Test
    fun `adaptive video is used when no muxed exists`() {
        val result = playerResult(listOf(fmt(128_000), adaptiveVideo(137, 1080), adaptiveVideo(136, 720)))
        val picked = result.pickVideoFormat(null)
        assertEquals(1080, picked?.height)
        assertEquals(137, picked?.itag)
    }

    @Test
    fun `muxed is preferred over adaptive at same preference`() {
        val result = playerResult(listOf(adaptiveVideo(137, 1080), muxed(22, 720)))
        assertEquals(true, result.pickVideoFormat(null)?.isMuxed)
    }

    @Test
    fun `adaptive 480 preference picks nearest height`() {
        val result = playerResult(listOf(adaptiveVideo(137, 1080), adaptiveVideo(136, 720), adaptiveVideo(135, 480)))
        assertEquals(480, result.pickVideoFormat(480)?.height)
    }

    @Test
    fun `webm adaptive video is skipped in favor of mp4`() {
        val vp9 = adaptiveVideo(271, 1080).copy(mimeType = "video/webm")
        val avc = adaptiveVideo(137, 1080)
        val result = playerResult(listOf(fmt(128_000), vp9, avc))
        assertEquals(137, result.pickVideoFormat(null)?.itag)
    }

    @Test
    fun `playback chooses muxed video rather than an unmerged video-only format`() {
        val adaptive = adaptiveVideo(137, 1080)
        val muxed = muxed(22, 720)
        val selected = MusicRepositoryImpl.selectStreamFormat(
            player = playerResult(listOf(fmt(128_000), adaptive, muxed)),
            wantVideo = true,
            audioQuality = "high",
            videoQuality = null,
        )
        assertEquals(22, selected?.itag)
        assertEquals(true, selected?.isMuxed)
    }

    @Test
    fun `playback falls back to audio when only video-only formats are available`() {
        val selected = MusicRepositoryImpl.selectStreamFormat(
            player = playerResult(listOf(fmt(128_000), adaptiveVideo(137, 1080))),
            wantVideo = true,
            audioQuality = "high",
            videoQuality = null,
        )
        assertEquals(128_000, selected?.bitrate)
        assertEquals(false, selected?.hasVideo)
    }

    @Test
    fun `playback rejects video-only stream when no audio format exists`() {
        val selected = MusicRepositoryImpl.selectStreamFormat(
            player = playerResult(listOf(adaptiveVideo(137, 1080))),
            wantVideo = true,
            audioQuality = "high",
            videoQuality = null,
        )

        assertNull(selected)
    }

    @Test
    fun `app settings has downloadAudioQuality defaulting to high`() {
        val settings = com.ysiken.music.data.settings.AppSettings()
        assertEquals("high", settings.downloadAudioQuality)
        assertEquals("high", settings.audioQuality)
    }

    @Test
    fun `selectStreamFormat respects explicit audioQuality parameter`() {
        val player = playerResult(listOf(fmt(48_000), fmt(128_000), fmt(256_000)))
        val lowSelected = MusicRepositoryImpl.selectStreamFormat(
            player = player,
            wantVideo = false,
            audioQuality = "low",
            videoQuality = null,
        )
        val mediumSelected = MusicRepositoryImpl.selectStreamFormat(
            player = player,
            wantVideo = false,
            audioQuality = "medium",
            videoQuality = null,
        )
        val highSelected = MusicRepositoryImpl.selectStreamFormat(
            player = player,
            wantVideo = false,
            audioQuality = "high",
            videoQuality = null,
        )

        assertEquals(48_000, lowSelected?.bitrate)
        assertEquals(128_000, mediumSelected?.bitrate)
        assertEquals(256_000, highSelected?.bitrate)
    }
}
