package com.ysiken.music.core.player

import androidx.media3.common.PlaybackException
import com.ysiken.music.core.network.EffectiveNetworkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MidTrackErrorRecoveryContractTest {

    @Test
    fun `network timeout recovers in place up to retry budget before skipping`() {
        val attempt0 = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            httpResponseCode = null,
            causeMessages = listOf("timeout"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, attempt0.action)
        assertTrue(attempt0.invalidateUrl)
        assertFalse(attempt0.clearIncompleteCache)
        assertEquals(500L, attempt0.retryDelayMs)
        assertEquals(1, attempt0.nextAttemptCount)
        assertTrue(attempt0.preservePlayWhenReady)

        val attempt1 = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            httpResponseCode = null,
            causeMessages = listOf("timeout"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 1,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, attempt1.action)
        assertEquals(1_200L, attempt1.retryDelayMs)

        val attempt2 = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            httpResponseCode = null,
            causeMessages = listOf("timeout"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 2,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, attempt2.action)
        assertEquals(2_000L, attempt2.retryDelayMs)

        val exhausted = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            httpResponseCode = null,
            causeMessages = listOf("timeout"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 3,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.SKIP_NEXT, exhausted.action)
    }

    @Test
    fun `io unspecified canceled and connection failed recover in place while preserving playWhenReady`() {
        val canceled = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            httpResponseCode = null,
            causeMessages = listOf("Canceled"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = false,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, canceled.action)
        assertFalse(canceled.preservePlayWhenReady)
        assertTrue(canceled.invalidateUrl)

        val connFailed = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            httpResponseCode = null,
            causeMessages = listOf("SocketException: Connection reset"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.METERED_DATA_SAVER,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, connFailed.action)
        assertTrue(connFailed.preservePlayWhenReady)
    }

    @Test
    fun `http 416 and container malformed trigger clearIncompleteCache and in-place retry`() {
        val http416 = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            httpResponseCode = 416,
            causeMessages = listOf("Response code: 416"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, http416.action)
        assertTrue(http416.clearIncompleteCache)
        assertTrue(http416.invalidateUrl)

        val parseMalformed = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            httpResponseCode = null,
            causeMessages = listOf("Top-level atom not found"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, parseMalformed.action)
        assertTrue(parseMalformed.clearIncompleteCache)
        assertTrue(parseMalformed.invalidateUrl)
    }

    @Test
    fun `http 403 410 and 5xx recover in place with bounded attempts`() {
        val http403 = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpResponseCode = 403,
            causeMessages = listOf("Response code: 403"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, http403.action)
        assertEquals(300L, http403.retryDelayMs)

        val http403Exhausted = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpResponseCode = 403,
            causeMessages = listOf("Response code: 403"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 2,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.SKIP_NEXT, http403Exhausted.action)

        val http503 = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpResponseCode = 503,
            causeMessages = listOf("Response code: 503"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 2,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, http503.action)
    }

    @Test
    fun `resolve failure retries with tightened 500ms initial delay`() {
        val resolveErr = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            httpResponseCode = null,
            causeMessages = listOf("Akış çözümlenemedi"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.RETRY_IN_PLACE, resolveErr.action)
        assertEquals(500L, resolveErr.retryDelayMs)
        assertTrue(resolveErr.invalidateUrl)
    }

    @Test
    fun `transient OFFLINE_AUTO pauses and awaits network instead of skipping while OFFLINE_FORCED skips`() {
        val transientDrop = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            httpResponseCode = null,
            causeMessages = listOf("OfflineGateInterceptor"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.OFFLINE_AUTO,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.PAUSE_AND_AWAIT_NETWORK, transientDrop.action)

        val forcedOffline = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            httpResponseCode = null,
            causeMessages = listOf("OfflineGateInterceptor"),
            isRemoteStream = true,
            networkState = EffectiveNetworkState.OFFLINE_FORCED,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.SKIP_NEXT, forcedOffline.action)

        val localFileError = classifyMidTrackRecovery(
            errorCode = PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            httpResponseCode = null,
            causeMessages = emptyList(),
            isRemoteStream = false,
            networkState = EffectiveNetworkState.ONLINE,
            attemptCount = 0,
            maxRetries = 3,
            playWhenReady = true,
        )
        assertEquals(MidTrackRecoveryAction.SKIP_NEXT, localFileError.action)
    }
}
