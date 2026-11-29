package com.ysiken.music.domain.model

/** A resolved, ready-to-play audio stream. */
data class PlayerStream(
    val videoId: String,
    val url: String,
    val isM4a: Boolean,
    val contentLength: Long,
    val loudnessDb: Double? = null,
    val author: String = "",
    val title: String = "",
    val thumbnailUrl: String = "",
    val isVideo: Boolean = false,
    /** Çözümlenen formatın itag'ı — klip disk cache anahtarı kaliteyi ayırt eder. */
    val itag: Int = 0,
    /** Klip çözünürlüğü (muxed veya adaptive video). */
    val height: Int? = null,
    /**
     * Adaptive video-only klipte birleştirilecek SES track URL'i (null = muxed/ses).
     * Video ve ses AYRI Progressive source olarak MergingMediaSource'a verilir.
     */
    val audioUrl: String? = null,
    /** [audioUrl] track'inin itag'ı (ses cache anahtarı). */
    val audioItag: Int = 0,
)

