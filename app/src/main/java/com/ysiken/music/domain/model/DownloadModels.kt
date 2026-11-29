package com.ysiken.music.domain.model

import androidx.compose.runtime.Immutable
import java.io.File

@Immutable
data class DownloadRequest(
    val song: Song,
    val thumbnailUrl: String = song.thumbnail,
)

enum class DownloadStatus { QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED }

@Immutable
data class DownloadTask(
    val videoId: String,
    val title: String,
    val artist: String,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Int = 0,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val error: String? = null,
)
