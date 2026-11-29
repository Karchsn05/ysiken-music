package com.ysiken.music.core.common

import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.local.DeviceAudioMediaId
import com.ysiken.music.domain.model.Song

fun SongEntity.toSong(): Song {
    val deviceUri = if (videoId.startsWith("device-audio:")) {
        DeviceAudioMediaId.decode(videoId)?.let { DeviceAudioMediaId.contentUri(it).toString() }
    } else null

    return Song(
        videoId = videoId,
        title = title,
        artist = artist,
        durationSec = durationSec,
        thumbnail = thumbnail,
        thumbnailHigh = thumbnailHigh,
        localThumbPath = localThumbPath,
        localCoverPath = localCoverPath,
        albumId = albumId,
        albumName = albumName,
        artistBrowseId = artistBrowseId,
        localAudioUri = deviceUri ?: filePath?.takeIf { it.startsWith("content://") },
    )
}

fun Song.toSongEntity(): SongEntity = SongEntity(
    videoId = videoId,
    title = title,
    artist = artist,
    durationSec = durationSec,
    thumbnail = thumbnail,
    thumbnailHigh = thumbnailHigh,
    localThumbPath = localThumbPath,
    localCoverPath = localCoverPath,
    albumId = albumId,
    albumName = albumName,
    artistBrowseId = artistBrowseId,
    downloaded = localAudioUri != null || videoId.startsWith("device-audio:"),
    filePath = localAudioUri,
)
