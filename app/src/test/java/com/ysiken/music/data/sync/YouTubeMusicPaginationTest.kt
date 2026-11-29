package com.ysiken.music.data.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeMusicPaginationTest {

    @Test
    fun `remaining continuation after page limit is reported instead of truncating`() {
        val error = runCatching {
            ensurePaginationComplete(
                section = "Çalma listeleri",
                continuationPending = true,
                pageLimit = 5,
            )
        }.exceptionOrNull()

        assertEquals(YouTubeMusicPaginationException::class, error!!::class)
        assertEquals(
            "Çalma listeleri sayfalama sınırı (5) aşıldı; sonuçlar kesilmedi, eşitleme durduruldu",
            error.message,
        )
    }

    @Test
    fun `completed pagination is accepted`() {
        ensurePaginationComplete(
            section = "Çalma listeleri",
            continuationPending = false,
            pageLimit = 5,
        )
    }
}
