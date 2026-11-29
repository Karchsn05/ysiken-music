package com.ysiken.music.data.downloader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DownloadEngineCancellationContractTest {

    @Test
    fun `ignored range response disables multi-segment downloads`() {
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 3, probeResponseCode = 200))
        assertEquals(3, streamCountForRangeSupport(requestedStreams = 3, probeResponseCode = 206))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 1, probeResponseCode = 200))
        assertEquals(1, streamCountForRangeSupport(requestedStreams = 3, probeResponseCode = null))
    }

    @Test
    fun `re-enqueue waits until cancellation cleanup finishes for same task`() {
        runBlocking {
            val locks = PerTaskOperationLocks()
            val target = File(File("build", "test-download-contract"), "cancel-reenqueue.part")
            target.parentFile?.mkdirs()
            target.writeText("old")
            val cleanupStarted = CompletableDeferred<Unit>()
            val finishCleanup = CompletableDeferred<Unit>()
            val enqueueStarted = CompletableDeferred<Unit>()
            val cancelJob = launch {
                locks.withLock("same-video") {
                    cleanupStarted.complete(Unit)
                    finishCleanup.await()
                    target.delete()
                }
            }

            cleanupStarted.await()
            val enqueueJob = async {
                enqueueStarted.complete(Unit)
                locks.withLock("same-video") {
                    target.writeText("new")
                }
            }

            enqueueStarted.await()
            assertFalse(enqueueJob.isCompleted)

            finishCleanup.complete(Unit)
            joinAll(cancelJob, enqueueJob)
            assertEquals("new", target.readText())
            target.delete()
        }
    }

    @Test
    fun `cancel during cache copy removes partial destination`() = runBlocking {
        val target = File(File("build", "test-download-contract"), "cache-copy.part")
        target.parentFile?.mkdirs()
        target.delete()
        var reads = 0
        lateinit var copyJob: Job
        copyJob = launch(start = CoroutineStart.LAZY) {
            copyToFileCancellable(
                target = target,
                bufferSize = 4,
                readChunk = { buffer ->
                    if (reads++ == 0) {
                        buffer[0] = 1
                        1
                    } else {
                        -1
                    }
                },
                onProgress = { copyJob.cancel() },
            )
        }

        copyJob.start()
        copyJob.join()
        assertTrue(copyJob.isCancelled)
        assertFalse(target.exists())
    }
}
