package com.ysiken.music.core.network

import com.ysiken.music.core.network.potoken.NoopPoTokenProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Innertube PoToken dikişi: varsayılan NoopPoTokenProvider (davranış değişmez);
 * `player()` token'ı `client.post("player", ...)` çağrısından önce hesaplar.
 */
class InnertubePoTokenContractTest {

    @Test
    fun `default poTokenProvider is NoopPoTokenProvider and returns null`() = runBlocking {
        val client = InnertubeClient(null)
        val innertube = Innertube(client, CipherResolver(client))

        assertSame(NoopPoTokenProvider, innertube.poTokenProvider)
        assertNull(innertube.poTokenProvider.poToken("abc123"))
        assertNull(NoopPoTokenProvider.poToken(null))
    }

    @Test
    fun `player computes poToken before client post`() {
        val source = innertubeSource()
        val playerStart = source.indexOf("suspend fun player(")
        assertTrue("player() bulunamadı", playerStart >= 0)
        val playerSource = source.substring(playerStart)

        val tokenIndex = playerSource.indexOf("poTokenProvider.poToken(videoId)")
        val postIndex = playerSource.indexOf("client.post(")

        assertTrue("poTokenProvider.poToken(videoId) bulunamadı", tokenIndex >= 0)
        assertTrue("client.post( bulunamadı", postIndex >= 0)
        assertTrue(
            "poToken, client.post öncesinde hesaplanmalıdır",
            tokenIndex < postIndex,
        )
        assertTrue(
            "player post çağrısı poToken parametresini iletmelidir",
            playerSource.contains("poToken = poToken"),
        )
        assertTrue(
            "varsayılan provider NoopPoTokenProvider olmalıdır",
            source.contains(
                "internal var poTokenProvider: PoTokenProvider = NoopPoTokenProvider",
            ),
        )
    }

    private fun innertubeSource(): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            val candidates = listOf(
                File(dir, "app/src/main/java/com/ysiken/music/core/network/Innertube.kt"),
                File(dir, "src/main/java/com/ysiken/music/core/network/Innertube.kt"),
            )
            candidates.firstOrNull { it.isFile }?.let { return it.readText(Charsets.UTF_8) }
            dir = dir.parentFile
        }
        error("Innertube.kt bulunamadı; user.dir=${System.getProperty("user.dir")}")
    }
}
