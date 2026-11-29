package com.ysiken.music.domain.model

import com.ysiken.music.ui.hifi.HiFiSource

/**
 * Hi-Fi audio track model representing tracks from Archive.org and VKontakte.
 */
data class HiFiTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSec: Long = 0L,
    val sizeBytes: Long = 0L,
    val format: String = "flac",
    val qualityLabel: String = "FLAC",
    val downloadUrl: String,
    val source: HiFiSource,
    val sourceDetails: String = "",
    val extraHeaders: Map<String, String> = emptyMap(),
)

/**
 * Hi-Fi search item: represents either a single track (direct download/stream)
 * or a container/album (like Archive.org releases containing multiple tracks).
 */
data class HiFiResultItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val source: HiFiSource,
    val qualityBadge: String = "",
    val isContainer: Boolean = false,
    val containerIdentifier: String? = null,
    val directTrack: HiFiTrack? = null,
    val tracks: List<HiFiTrack> = emptyList(),
)
