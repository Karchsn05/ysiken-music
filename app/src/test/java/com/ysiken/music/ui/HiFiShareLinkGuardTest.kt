package com.ysiken.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV9 Görev D3 — Paylaş/Jam şemalı-id link guard'ı SAF kural testleri.
 *
 * Hi-Fi kaynaklı şarkıların id'leri şemalıdır:
 *  - VK:       `vk:audio:<ownerId>_<audioId>` (stream: `vk:stream:<reloadId>`)
 *  - Archive:  `archive:<identifier>/<name>`
 * Bu id'lerle `https://music.youtube.com/watch?v=<id>` üretmek bozuk bağlantı
 * verir; guard TRUE döndürünce Paylaş/Jam link üretmeden kullanıcıyı uyarır.
 * YTM videoId'leri (11 karakter, ':' içermeyen [A-Za-z0-9_-]) etkilenmez.
 */
class HiFiShareLinkGuardTest {

    // ——— Hi-Fi (şemalı) id'ler: link PAYLAŞILAMAZ ——————————————————————————

    @Test
    fun `kaynak semali id engellenir`() {
        assertTrue(isHiFiSchemaId("legacy:123456:78:abc"))
    }

    @Test
    fun `vk kaynaklı id engellenir`() {
        assertTrue(isHiFiSchemaId("vk:audio:1234_5678"))
        assertTrue(isHiFiSchemaId("vk:stream:reload-9"))
    }

    @Test
    fun `archive kaynaklı id engellenir`() {
        assertTrue(isHiFiSchemaId("archive:some-identifier/file-01.mp3"))
    }

    // ——— YTM id'leri: etkilenmez ———————————————————————————————————————————

    @Test
    fun `ytm videoId paylaşıma engel değildir`() {
        assertFalse(isHiFiSchemaId("dQw4w9WgXcQ"))
        assertFalse(isHiFiSchemaId("9bZkp7q19f0"))
        assertFalse(isHiFiSchemaId("_-aBc1d2E3f"))
    }

    @Test
    fun `şema içermeyen metin engellenmez`() {
        assertFalse(isHiFiSchemaId(""))
        assertFalse(isHiFiSchemaId("plain-text"))
        assertTrue(isHiFiSchemaId("vkx:audio:1"))
        assertTrue(isHiFiSchemaId("archived:thing"))
    }

    // ——— Uyarı metni sözleşmesi ————————————————————————————————————————————

    @Test
    fun `dürüst uyarı metni sabittir`() {
        assertEquals("HD Ses kaynaklı şarkılar linkle paylaşılamaz", HIFI_SHARE_BLOCKED_TOAST)
        assertTrue(HIFI_SHARE_BLOCKED_TOAST.isNotBlank())
    }
}
