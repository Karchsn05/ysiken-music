package com.ysiken.music

import android.app.Application
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class MusicAppStartupNonBlockingTest {

    private fun createAttachedMusicApp(baseContext: android.content.Context): MusicApp {
        val app = MusicApp()
        val attach = android.app.Application::class.java.getDeclaredMethod(
            "attach",
            android.content.Context::class.java,
        )
        attach.isAccessible = true
        attach.invoke(app, baseContext)
        return app
    }

    @Test
    fun `MusicApp onCreate defers NativeBridge warm-up off Main Thread without blocking startup`() {
        val baseContext = RuntimeEnvironment.getApplication()
        val app = createAttachedMusicApp(baseContext)

        val warmUpStarted = CountDownLatch(1)
        val allowWarmUpFinish = CountDownLatch(1)
        val executionCount = AtomicInteger(0)
        val executionThreadName = AtomicReference<String?>(null)
        val mainThreadName = Thread.currentThread().name

        app.nativeWarmUpDispatcher = Dispatchers.IO
        app.nativeWarmUpTask = {
            executionCount.incrementAndGet()
            executionThreadName.set(Thread.currentThread().name)
            warmUpStarted.countDown()
            allowWarmUpFinish.await(5, TimeUnit.SECONDS)
            false
        }

        // onCreate() runs on Main Thread and MUST return immediately even while native warm-up is blocked
        app.onCreate()
        assertEquals(
            "MusicApp.onCreate must remain on Main Thread",
            Looper.getMainLooper().thread,
            Thread.currentThread(),
        )
        val job = app.nativeWarmUpJob
        assertNotNull("Native warm-up coroutine job should be scheduled", job)

        // Wait for background IO worker to enter warm-up task while Main Thread already returned
        assertTrue(
            "Native warm-up should start asynchronously on Dispatchers.IO",
            warmUpStarted.await(5, TimeUnit.SECONDS),
        )
        val bgThread = executionThreadName.get()
        assertNotNull(bgThread)
        assertFalse(
            "Native warm-up must NOT run on Main Thread '$mainThreadName', ran on '$bgThread'",
            bgThread == mainThreadName || bgThread!!.startsWith("main", ignoreCase = true),
        )

        // Release warm-up and verify single-flight guard prevents duplicate runs
        allowWarmUpFinish.countDown()
        val deadline = System.currentTimeMillis() + 5_000L
        while (job!!.isActive && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertFalse("Warm-up job should finish once unblocked", job.isActive)

        app.scheduleNativeWarmUp()
        assertEquals("Warm-up guard must run task at most once", 1, executionCount.get())

        app.onTerminate()
    }

    @Test
    fun `MusicApp onTerminate cancels pending native warm-up cleanly without leak`() {
        val baseContext = RuntimeEnvironment.getApplication()
        val app = createAttachedMusicApp(baseContext)

        val entered = CountDownLatch(1)
        app.nativeWarmUpDispatcher = Dispatchers.IO
        app.nativeWarmUpTask = {
            entered.countDown()
            try {
                Thread.sleep(5_000L)
            } catch (_: InterruptedException) {
                // Expected cancellation
            }
            false
        }

        app.onCreate()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val job = app.nativeWarmUpJob
        assertNotNull(job)

        app.onTerminate()
        assertTrue("onTerminate must cancel pending native warm-up job", job!!.isCancelled)
    }
}
