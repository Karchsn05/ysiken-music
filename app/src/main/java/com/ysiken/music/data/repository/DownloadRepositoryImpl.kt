package com.ysiken.music.data.repository

import com.ysiken.music.data.downloader.DownloadEngine
import com.ysiken.music.data.downloader.DownloadService
import com.ysiken.music.domain.model.DownloadRequest
import com.ysiken.music.domain.model.DownloadTask
import com.ysiken.music.domain.repository.DownloadRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: android.content.Context,
    private val engine: DownloadEngine,
) : DownloadRepository {

    override val tasks: StateFlow<List<DownloadTask>> get() = engine.tasks

    override fun enqueue(request: DownloadRequest) {
        DownloadService.start(context, request.song)
    }

    override fun cancel(videoId: String) {
        engine.cancel(videoId)
    }

    override fun clearFinished() {
        engine.clearFinished()
    }
}
