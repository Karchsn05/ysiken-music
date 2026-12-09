package com.ysiken.music.core.player

import com.ysiken.music.testutil.ProjectPaths
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Android Auto genişletme yolunda iptal güvenliği kontratı (WP-09):
 * `PlaybackService.expandAutoMediaItem`, `libraryRepository.songById`
 * (suspend) çağrısını `runCatching` ile SARMAZ; `CancellationException`
 * yeniden fırlatılır, diğer tüm hatalar eski davranıştaki gibi `null`
 * (yerel eşleşme yok) olarak çözülür. İptal edilen bir kütüphane yüklemesi
 * yeni MediaItem üretmeye devam edemez.
 *
 * `expandAutoMediaItem` private suspend bir fonksiyondur; doğrudan koşmak
 * servis örneği + Robolectric gerektirirdi. CE'nin yeniden fırlatılması
 * kaynak düzeyinde zorunlu catch sırası + `throw c` ile doğrulanır.
 */
class AutoEnrichCancellationContractTest {

    private fun expandAutoMediaItemBody(): String {
        val source = ProjectPaths
            .appFile("src/main/java/com/ysiken/music/core/player/PlaybackService.kt")
            .readText()
        val start = source.indexOf("private suspend fun expandAutoMediaItem")
        assertTrue("expandAutoMediaItem bulunamadi", start >= 0)
        val end = source.indexOf("private var widgetProgressJob", startIndex = start)
        return if (end > start) source.substring(start, end) else source.substring(start)
    }

    @Test
    fun `expandAutoMediaItem icinde songById runCatching ile yutulmamalidir`() {
        val body = expandAutoMediaItemBody()

        assertTrue(
            "expandAutoMediaItem libraryRepository.songById(item.mediaId) cagirmalidir",
            body.contains("libraryRepository.songById(item.mediaId)"),
        )
        assertFalse(
            "expandAutoMediaItem govdesinde runCatching kalmamalidir " +
                "(CancellationException yutulur)",
            Regex("""runCatching\s*\{""").containsMatchIn(body),
        )
    }

    @Test
    fun `expandAutoMediaItem CancellationExceptioni yeniden firlatip diger hatalarda null donmelidir`() {
        val body = expandAutoMediaItemBody()

        val cancellationCatch = Regex(
            """catch\s*\(\s*c\s*:\s*CancellationException\s*\)\s*\{\s*throw\s+c\s*\}""",
        )
        val throwableCatch = Regex(
            """catch\s*\(\s*_\s*:\s*Throwable\s*\)\s*\{\s*null\s*\}""",
        )

        val cancellationMatch = cancellationCatch.find(body)
        val throwableMatch = throwableCatch.find(body)

        assertTrue(
            "catch (c: CancellationException) { throw c } kalibi bulunamadi",
            cancellationMatch != null,
        )
        assertTrue(
            "catch (_: Throwable) { null } kalibi bulunamadi",
            throwableMatch != null,
        )
        // CancellationException, Throwable'den once yakalanmalidir (alt sinif sirasi).
        assertTrue(
            "CancellationException catch blogu Throwable catch blogundan once gelmelidir",
            cancellationMatch!!.range.first < throwableMatch!!.range.first,
        )
    }
}
