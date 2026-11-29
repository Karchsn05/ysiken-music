package com.ysiken.music.data.jam

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JamSessionLogicTest {

    @Test
    fun `published invite token is required instead of room code`() {
        assertTrue(
            JamCommandAuthorization.isAuthorized(
                expectedToken = "link-secret",
                roomCode = "room1234",
                linkTokenPublished = true,
                candidateToken = "link-secret",
            ),
        )
        assertFalse(
            JamCommandAuthorization.isAuthorized(
                expectedToken = "link-secret",
                roomCode = "room1234",
                linkTokenPublished = true,
                candidateToken = "room1234",
            ),
        )
        assertTrue(
            JamCommandAuthorization.isAuthorized(
                expectedToken = "room1234",
                roomCode = "room1234",
                linkTokenPublished = false,
                candidateToken = "room1234",
            ),
        )
        assertFalse(
            JamCommandAuthorization.isAuthorized(
                expectedToken = "",
                roomCode = "room1234",
                linkTokenPublished = false,
                candidateToken = "room1234",
            ),
        )
    }

    @Test
    fun `leaving or timing out one guest preserves other guest presence`() {
        val guests = JamGuestPresence()
        guests.markSeen("guest-1", 1_000L)
        guests.markSeen("guest-2", 2_000L)
        guests.markSeen("guest-3", 5_000L)
        assertTrue(guests.isConnected())

        guests.markLeft("guest-1")
        assertTrue(guests.isConnected())

        guests.removeStale(nowMs = 92_001L, staleAfterMs = 90_000L)
        assertTrue(guests.isConnected())
        guests.markLeft("guest-3")
        assertFalse(guests.isConnected())
    }

    @Test
    fun `connect generation prevents stale client installation`() {
        val lifecycle = JamConnectionLifecycle<String>()
        val (oldGeneration, _) = lifecycle.begin()
        assertTrue(lifecycle.installIfCurrent(oldGeneration, "old"))

        val (staleGeneration, oldResource) = lifecycle.begin()
        assertEquals("old", oldResource)
        lifecycle.invalidate()
        assertFalse(lifecycle.installIfCurrent(staleGeneration, "stale"))
        assertEquals(null, lifecycle.current())

        val (currentGeneration, _) = lifecycle.begin()
        assertTrue(lifecycle.installIfCurrent(currentGeneration, "current"))
        assertEquals("current", lifecycle.current())
    }

    @Test
    fun `publish retries after an exception and can succeed later`() = runBlocking {
        val attempted = mutableListOf<Int>()
        val published = retryJamPublish(
            attempts = 3,
            initialBackoffMs = 0L,
            attempt = { number ->
                attempted += number
                if (number == 1) throw IllegalStateException("temporary publish failure")
                number == 3
            },
        )

        assertTrue(published)
        assertEquals(listOf(1, 2, 3), attempted)
    }
}
