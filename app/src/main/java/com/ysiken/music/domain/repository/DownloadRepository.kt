package com.ysiken.music.domain.repository

import com.ysiken.music.domain.model.DownloadRequest
import com.ysiken.music.domain.model.DownloadTask
import kotlinx.coroutines.flow.StateFlow

interface DownloadRepository {
    val tasks: StateFlow<List<DownloadTask>>

    fun enqueue(request: DownloadRequest)
    fun cancel(videoId: String)
    fun clearFinished()
}
