package com.ysiken.music.data.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GitHub `/releases/latest` uç noktası prerelease yayınları yok sayar.
 * Bu proje test/önizleme kanalını prerelease olarak yayınladığı için
 * güncelleme listesi seçimi prerelease'leri GÖRMEK zorundadır.
 */
class UpdateReleaseSelectionTest {

    private fun release(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        publishedAt: String? = null,
    ) = GitHubReleaseDto(
        tagName = tag,
        prerelease = prerelease,
        draft = draft,
        publishedAt = publishedAt,
    )

    @Test
    fun `sadece prerelease yayin varsa da secilir`() {
        val selected = selectNewestRelease(
            listOf(release("v1.0.1", prerelease = true)),
        )

        assertNotNull(selected)
        assertEquals("v1.0.1", selected!!.tagName)
    }

    @Test
    fun `draft yayinlar asla secilmez`() {
        val selected = selectNewestRelease(
            listOf(
                release("v9.0.0", draft = true),
                release("v1.0.1", prerelease = true),
            ),
        )

        assertEquals("v1.0.1", selected!!.tagName)
    }

    @Test
    fun `en yuksek semver secilir liste sirasindan bagimsiz`() {
        val selected = selectNewestRelease(
            listOf(
                release("v1.0.1", prerelease = true),
                release("v1.2.0", prerelease = true),
                release("v1.1.9", prerelease = true),
            ),
        )

        assertEquals("v1.2.0", selected!!.tagName)
    }

    @Test
    fun `ayni surumde kararli yayin prerelease e tercih edilir`() {
        val selected = selectNewestRelease(
            listOf(
                release("v2.0.0", prerelease = true),
                release("v2.0.0", prerelease = false),
            ),
        )

        assertTrue(!selected!!.prerelease)
    }

    @Test
    fun `1_0_1 surumu 1_0_0-lite uzerinde secilir`() {
        val selected = selectNewestRelease(
            listOf(
                release("v1.0.0-lite", prerelease = true),
                release("v1.0.1", prerelease = true),
            ),
        )

        assertEquals("v1.0.1", selected!!.tagName)
    }

    @Test
    fun `semver ayristirilamayan yayinda ilk gecerli yayin doner`() {
        val selected = selectNewestRelease(listOf(release("nightly")))

        assertEquals("nightly", selected!!.tagName)
    }

    @Test
    fun `tamamen bos veya sadece draft ise null doner`() {
        assertNull(selectNewestRelease(emptyList()))
        assertNull(selectNewestRelease(listOf(release("v1.0.0", draft = true))))
    }
}
