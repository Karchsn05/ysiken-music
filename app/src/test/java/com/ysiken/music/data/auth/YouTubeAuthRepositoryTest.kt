package com.ysiken.music.data.auth

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class YouTubeAuthRepositoryTest {

    private class FakeStore(
        private var session: YouTubeSession? = null,
    ) : YouTubeSessionStore {
        var saved: YouTubeSession? = null
        var clearCalls = 0
        var clearFailure: Exception? = null

        override fun load(): YouTubeSession? = session
        override fun save(session: YouTubeSession) {
            this.session = session
            saved = session
        }
        override fun clear() {
            clearCalls++
            clearFailure?.let { throw it }
            session = null
            saved = null
        }
    }

    private class FakeAccountSource(
        var account: YouTubeAccount? = YouTubeAccount(
            name = "Hasan",
            email = "hasan@example.com",
            channelHandle = "@hasan",
        ),
        var visitor: String? = "visitor-1",
        var fail: Exception? = null,
    ) : YouTubeAccountInfoSource {
        var accountCalls = 0
        var visitorCalls = 0

        override suspend fun fetchAccountInfo(cookie: String, visitorData: String?): YouTubeAccount? {
            accountCalls++
            fail?.let { throw it }
            return account
        }

        override suspend fun fetchVisitorData(cookie: String): String? {
            visitorCalls++
            fail?.let { throw it }
            return visitor
        }
    }

    @Test
    fun `stored session is restored on repository creation`() {
        val stored = YouTubeSession(
            cookie = "SAPISID=abc123",
            accountName = "Hasan",
            accountEmail = "hasan@example.com",
        )
        val repository = YouTubeAuthRepository(FakeStore(stored), FakeAccountSource())

        assertTrue(repository.state.value is YouTubeAuthState.SignedIn)
        assertEquals("Hasan", repository.currentSession()?.accountName)
        assertEquals(stored, repository.currentSession())
    }

    @Test
    fun `valid web cookie is saved with account info and session state`() = runBlocking {
        val store = FakeStore()
        val source = FakeAccountSource()
        val repository = YouTubeAuthRepository(store, source)

        val ok = repository.completeLogin(
            rawCookie = " SAPISID=abc123; PREF=f1=1 ",
            visitorData = null,
            dataSyncId = "sync-1",
        )

        assertTrue(ok)
        val saved = store.saved
        assertNotNull(saved)
        assertEquals("SAPISID=abc123; PREF=f1=1", saved?.cookie)
        assertEquals("visitor-1", saved?.visitorData)
        assertEquals("Hasan", saved?.accountName)
        assertEquals("hasan@example.com", saved?.accountEmail)
        assertEquals("sync-1", saved?.dataSyncId)
        assertEquals(YouTubeAuthState.SignedIn(YouTubeAccount("Hasan", "hasan@example.com", "@hasan")), repository.state.value)
        assertNotNull(repository.currentSession())
    }

    @Test
    fun `cookie without sapisid is rejected without writing store`() = runBlocking {
        val store = FakeStore()
        val source = FakeAccountSource()
        val repository = YouTubeAuthRepository(store, source)

        val ok = repository.completeLogin("PREF=f1=1; VISITOR_INFO1_LIVE=v")

        assertFalse(ok)
        assertNull(store.saved)
        assertTrue(repository.state.value is YouTubeAuthState.Error)
        assertNull(repository.currentSession())
        assertEquals(0, source.accountCalls)
    }

    @Test
    fun `account menu failure still saves valid cookie`() = runBlocking {
        val store = FakeStore()
        val source = FakeAccountSource(fail = IOException("offline"))
        val repository = YouTubeAuthRepository(store, source)

        val ok = repository.completeLogin("SAPISID=abc123")

        assertTrue(ok)
        assertNotNull(store.saved)
        assertNull(store.saved?.accountName)
        assertTrue(repository.state.value is YouTubeAuthState.SignedIn)
    }

    @Test
    fun `sign out clears store and memory`() = runBlocking {
        val store = FakeStore()
        val repository = YouTubeAuthRepository(store, FakeAccountSource())
        repository.completeLogin("SAPISID=abc123")

        assertTrue(repository.signOut())

        assertEquals(1, store.clearCalls)
        assertNull(store.saved)
        assertNull(repository.currentSession())
        assertEquals(YouTubeAuthState.SignedOut, repository.state.value)
    }

    @Test
    fun `sign out reports secure store clear failure`() = runBlocking {
        val stored = YouTubeSession(cookie = "SAPISID=abc123")
        val store = FakeStore(stored).apply {
            clearFailure = IOException("commit failed")
        }
        val repository = YouTubeAuthRepository(store, FakeAccountSource())

        assertFalse(repository.signOut())

        assertNotNull(store.load())
        assertNull(repository.currentSession())
        assertTrue(repository.state.value is YouTubeAuthState.Error)
        assertTrue((repository.state.value as YouTubeAuthState.Error).message.contains("silinemedi"))
    }

    @Test
    fun `401 rejection clears session and asks for login again`() = runBlocking {
        val store = FakeStore()
        val repository = YouTubeAuthRepository(store, FakeAccountSource())
        repository.completeLogin("SAPISID=abc123")

        repository.onAuthRejected()

        assertEquals(1, store.clearCalls)
        assertNull(repository.currentSession())
        assertTrue(repository.state.value is YouTubeAuthState.Error)
    }
}
