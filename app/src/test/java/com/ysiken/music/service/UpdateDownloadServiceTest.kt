package com.ysiken.music.service

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import com.ysiken.music.MusicApp
import com.ysiken.music.data.updater.UpdateApkDownloader
import com.ysiken.music.data.updater.UpdateDownloadState
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = MusicApp::class, sdk = [34])
class UpdateDownloadServiceTest {

    private lateinit var app: MusicApp
    private lateinit var server: MockWebServer
    private lateinit var controller: ServiceController<UpdateDownloadService>
    private lateinit var service: UpdateDownloadService

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as MusicApp
        server = MockWebServer()
        server.start()
        controller = Robolectric.buildService(UpdateDownloadService::class.java).create()
        service = controller.get()
        service.downloader = UpdateApkDownloader(
            client = UpdateApkDownloader.defaultClient(),
            backoffMillis = { 0L },
            maxBytes = UpdateApkDownloader.MAX_APK_BYTES,
            maxRetries = 0,
            allowCleartextHttp = true,
        )
        service.updateRepository.resetDownloadState()
        service.updateRepository.updatesDir().listFiles()?.forEach { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        runCatching { controller.destroy() }
        runCatching { service.updateRepository.resetDownloadState() }
        runCatching {
            service.updateRepository.updatesDir().listFiles()?.forEach { it.deleteRecursively() }
        }
        runCatching { server.shutdown() }
    }

    @Test
    fun `onStartCommand calls startForeground immediately even when POST_NOTIFICATIONS is denied`() {
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(ByteArray(32 * 1024) { 0x11 }))
                .throttleBody(1024, 30, TimeUnit.MILLISECONDS),
        )

        val intent = startIntent(
            downloadUrl = server.url("/update.apk").toString(),
            fileName = "ysiken-test.apk",
        )
        service.onStartCommand(intent, 0, 1)

        val shadowService = Shadows.shadowOf(service)
        assertNotNull(
            "startForeground must be called synchronously in onStartCommand even without POST_NOTIFICATIONS",
            shadowService.lastForegroundNotification,
        )
        assertEquals(UpdateDownloadService.NOTIFICATION_ID, shadowService.lastForegroundNotificationId)
        assertTrue(shadowService.isLastForegroundNotificationAttached)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            service.foregroundServiceType,
        )

        // Temiz kapatma: açık indirmeyi iptal et.
        service.onStartCommand(cancelIntent(), 0, 2)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `creates update_download channel and updates progress notification`() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager =
            app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = notificationManager.getNotificationChannel(UpdateDownloadService.CHANNEL_ID)
        assertNotNull("update_download notification channel must be created", channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals(null, channel.sound)
        assertFalse(channel.shouldVibrate())

        val payload = ByteArray(16 * 1024) { 0x22 }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload))
                .throttleBody(2048, 25, TimeUnit.MILLISECONDS),
        )

        service.onStartCommand(
            startIntent(
                downloadUrl = server.url("/progress.apk").toString(),
                fileName = "ysiken-progress.apk",
            ),
            0,
            1,
        )

        val sawProgress = waitUntil(timeoutMs = 4_000L) {
            val state = service.updateRepository.downloadState.value
            state is UpdateDownloadState.Downloading && state.bytesRead > 0L
        }
        assertTrue("Expected Downloading state with progress updates", sawProgress)

        val shadowNotifManager = Shadows.shadowOf(notificationManager)
        val progressNotif = shadowNotifManager.getNotification(UpdateDownloadService.NOTIFICATION_ID)
        assertNotNull("Progress notification must be posted", progressNotif)
        assertTrue("Progress notification must be ongoing", (progressNotif.flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue(
            "Progress notification must expose cancel action",
            progressNotif.actions?.isNotEmpty() == true,
        )

        service.onStartCommand(cancelIntent(), 0, 2)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `ACTION_CANCEL cancels active download, deletes part files, sets Cancelled, and stops service`() {
        val slowPayload = ByteArray(256 * 1024) { 0x33 }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(slowPayload))
                .throttleBody(1024, 40, TimeUnit.MILLISECONDS),
        )

        service.onStartCommand(
            startIntent(
                downloadUrl = server.url("/cancel.apk").toString(),
                fileName = "ysiken-cancel.apk",
            ),
            0,
            1,
        )

        val partCreated = waitUntil(timeoutMs = 4_000L) {
            hasPartFiles(service.updateRepository.updatesDir())
        }
        assertTrue("Active download must create .part file before cancel", partCreated)

        service.onStartCommand(cancelIntent(), 0, 2)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(UpdateDownloadState.Cancelled, service.updateRepository.downloadState.value)
        assertTrue(
            ".part files must be deleted after ACTION_CANCEL",
            waitUntil(timeoutMs = 2_000L) { !hasPartFiles(service.updateRepository.updatesDir()) },
        )
        val shadowService = Shadows.shadowOf(service)
        assertTrue(shadowService.isForegroundStopped)
        assertTrue(shadowService.isStoppedBySelf)
    }

    @Test
    fun `M-8 onTimeout cancels active job, cleans part files, sets Failed state, and stops foreground and self`() {
        val slowPayload = ByteArray(256 * 1024) { 0x44 }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(slowPayload))
                .throttleBody(1024, 40, TimeUnit.MILLISECONDS),
        )

        val releaseUrl = "https://github.com/Karchsn05/ysiken-music/releases/tag/v1.0.4"
        service.onStartCommand(
            startIntent(
                downloadUrl = server.url("/timeout.apk").toString(),
                fileName = "ysiken-timeout.apk",
                releaseUrl = releaseUrl,
            ),
            0,
            1,
        )

        val partCreated = waitUntil(timeoutMs = 4_000L) {
            hasPartFiles(service.updateRepository.updatesDir())
        }
        assertTrue("Active download must create .part file before timeout", partCreated)

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val state = service.updateRepository.downloadState.value
        assertTrue("Expected UpdateDownloadState.Failed after onTimeout, got $state", state is UpdateDownloadState.Failed)
        assertEquals(releaseUrl, (state as UpdateDownloadState.Failed).releaseUrl)
        assertTrue(
            ".part files must be cleaned up on onTimeout",
            waitUntil(timeoutMs = 2_000L) { !hasPartFiles(service.updateRepository.updatesDir()) },
        )
        val shadowService = Shadows.shadowOf(service)
        assertTrue(shadowService.isForegroundStopped)
        assertTrue(shadowService.isStoppedBySelf)
    }

    private fun startIntent(
        downloadUrl: String,
        fileName: String,
        expectedSha256: String? = "sha256:${"a".repeat(64)}",
        releaseUrl: String = "https://github.com/Karchsn05/ysiken-music/releases/tag/v1.0.4",
    ): Intent = Intent(app, UpdateDownloadService::class.java).apply {
        action = UpdateDownloadService.ACTION_START
        putExtra(UpdateDownloadService.EXTRA_DOWNLOAD_URL, downloadUrl)
        putExtra(UpdateDownloadService.EXTRA_FILE_NAME, fileName)
        putExtra(UpdateDownloadService.EXTRA_EXPECTED_SHA256, expectedSha256)
        putExtra(UpdateDownloadService.EXTRA_RELEASE_URL, releaseUrl)
    }

    private fun cancelIntent(): Intent = Intent(app, UpdateDownloadService::class.java).apply {
        action = UpdateDownloadService.ACTION_CANCEL
    }

    private fun hasPartFiles(dir: File): Boolean =
        dir.listFiles()?.any { it.isFile && it.name.endsWith(".part", ignoreCase = true) } == true

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return true
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return predicate()
    }
}
