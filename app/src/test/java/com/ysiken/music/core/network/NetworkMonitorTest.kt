package com.ysiken.music.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkMonitorTest {

    private class FakeNetworkMonitor(initialOnline: Boolean = true) : NetworkMonitor {
        val onlineFlow = MutableStateFlow(initialOnline)
        override val isOnline: StateFlow<Boolean> = onlineFlow
    }

    @Test
    fun `fake network monitor reflects online and offline state transitions`() {
        val monitor = FakeNetworkMonitor(initialOnline = true)
        assertTrue(monitor.isOnline.value)

        monitor.onlineFlow.value = false
        assertFalse(monitor.isOnline.value)

        monitor.onlineFlow.value = true
        assertTrue(monitor.isOnline.value)
    }

    @Test
    fun `reconnect during delayed connectivity check prevents stale offline write`() = runTest {
        var currentlyOnline = true
        var reconnectDuringCheck = false
        lateinit var debouncer: OfflineDebounceController
        debouncer = OfflineDebounceController(
            scope = this,
            debounceMillis = 100L,
            isNetworkOnline = {
                if (reconnectDuringCheck) {
                    reconnectDuringCheck = false
                    debouncer.update(networkOnline = true, currentlyOnline = currentlyOnline)
                }
                false
            },
            markOnline = { currentlyOnline = true },
            markOffline = { currentlyOnline = false },
        )

        debouncer.update(networkOnline = false, currentlyOnline = currentlyOnline)
        reconnectDuringCheck = true
        advanceTimeBy(100L)
        runCurrent()

        assertTrue(currentlyOnline)
    }

    @Test
    fun `offline state is applied only after debounce expires`() = runTest {
        var currentlyOnline = true
        val debouncer = OfflineDebounceController(
            scope = this,
            debounceMillis = 100L,
            isNetworkOnline = { false },
            markOnline = { currentlyOnline = true },
            markOffline = { currentlyOnline = false },
        )

        debouncer.update(networkOnline = false, currentlyOnline = currentlyOnline)
        advanceTimeBy(99L)
        runCurrent()
        assertTrue(currentlyOnline)

        advanceTimeBy(1L)
        runCurrent()
        assertFalse(currentlyOnline)
    }

    @Test
    fun `reconnect cancels pending offline transition and a later disconnect gets a fresh debounce`() = runTest {
        var networkOnline = true
        var currentlyOnline = true
        val debouncer = OfflineDebounceController(
            scope = this,
            debounceMillis = 100L,
            isNetworkOnline = { networkOnline },
            markOnline = { currentlyOnline = true },
            markOffline = { currentlyOnline = false },
        )

        networkOnline = false
        debouncer.update(networkOnline = false, currentlyOnline = currentlyOnline)
        advanceTimeBy(50L)

        networkOnline = true
        debouncer.update(networkOnline = true, currentlyOnline = currentlyOnline)
        advanceTimeBy(100L)
        runCurrent()
        assertTrue(currentlyOnline)

        networkOnline = false
        debouncer.update(networkOnline = false, currentlyOnline = currentlyOnline)
        advanceTimeBy(99L)
        runCurrent()
        assertTrue(currentlyOnline)

        advanceTimeBy(1L)
        runCurrent()
        assertFalse(currentlyOnline)
    }

    @Test
    fun `concurrent callbacks publish snapshots in read order instead of leaving stale online state`() {
        val sequencer = NetworkStateUpdateSequencer()
        val publications = Collections.synchronizedList(mutableListOf<Boolean>())
        val firstSnapshotRead = CountDownLatch(1)
        val releaseFirstSnapshot = CountDownLatch(1)
        val secondRefreshStarted = CountDownLatch(1)

        val firstCallback = Thread {
            sequencer.refresh(
                readSnapshot = {
                    firstSnapshotRead.countDown()
                    check(releaseFirstSnapshot.await(5, TimeUnit.SECONDS))
                    NetworkStateSnapshot(isOnline = true, isMetered = false)
                },
                publish = { publications += it.isOnline },
            )
        }
        firstCallback.isDaemon = true
        firstCallback.start()
        assertTrue(firstSnapshotRead.await(5, TimeUnit.SECONDS))

        val secondCallback = Thread {
            secondRefreshStarted.countDown()
            sequencer.refresh(
                readSnapshot = { NetworkStateSnapshot(isOnline = false, isMetered = false) },
                publish = { publications += it.isOnline },
            )
        }
        secondCallback.isDaemon = true
        secondCallback.start()
        assertTrue(secondRefreshStarted.await(5, TimeUnit.SECONDS))

        try {
            val waitUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (secondCallback.state != Thread.State.BLOCKED && System.nanoTime() < waitUntil) {
                Thread.yield()
            }
            assertEquals(Thread.State.BLOCKED, secondCallback.state)
            assertTrue(publications.isEmpty())
        } finally {
            releaseFirstSnapshot.countDown()
        }
        firstCallback.join(5_000)
        secondCallback.join(5_000)

        assertFalse(firstCallback.isAlive)
        assertFalse(secondCallback.isAlive)
        assertEquals(listOf(true, false), publications)
    }
}
