package com.ysiken.music.core.native

import com.ysiken.music.core.database.SongEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * M1-CHALLENGE-CORE — Alan 5 (kasma / off-heap sızıntı) adversarial testleri:
 * [NativeBridge] thread-local direct buffer yaşam döngüsü.
 *
 * Kırma hedefleri (F02 off-heap leak düzeltmesi):
 *  - Büyük parti serileştirmesi buffer'ı ~MB'lar boyuta büyütür;
 *    `autoShrinkThreadLocalBuffers` retained kapasiteyi 128 KB üst sınırına
 *    (fiilen 64 KB INITIAL) geri düşürmezse test KIRAR (kalıcı sızıntı).
 *  - İndeks buffer'ı 32 KB üst sınırı ile aynı şekilde sınırlandırılır.
 *  - `writeUtf8Direct` 64 KB (0xFFFF) metin tavanı: 65535 geçer, 65536 reddi;
 *    eşlenmemiş surrogate (lone) U+FFFD'ye düşer — krash YOK.
 *
 * JVM unit testi: native .so yüklenmez (fallback yolu); buffer mantığı
 * Kotlin tarafında gerçek üretim kodu üzerinde reflection ile çalışır.
 */
class M1ChallengeNativeBufferAdversarialTest {

    private fun bufferField(name: String): ThreadLocal<ByteBuffer> {
        val field = NativeBridge::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return field.get(NativeBridge) as ThreadLocal<ByteBuffer>
    }

    private fun invokeAutoShrink() {
        val method = NativeBridge::class.java.getDeclaredMethod("autoShrinkThreadLocalBuffers")
            .apply { isAccessible = true }
        method.invoke(NativeBridge)
    }

    private fun invokeSerialize(entities: List<SongEntity>): Int {
        val method = NativeBridge::class.java
            .getDeclaredMethod("serializeEntitiesToBuffer", List::class.java)
            .apply { isAccessible = true }
        return method.invoke(NativeBridge, entities) as Int
    }

    private fun invokeWriteUtf8(buf: ByteBuffer, text: String) {
        val method = NativeBridge::class.java
            .getDeclaredMethod("writeUtf8Direct", ByteBuffer::class.java, String::class.java)
            .apply { isAccessible = true }
        try {
            method.invoke(NativeBridge, buf, text)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            // Reflection sarmalamasını aç: üretim kodunun GERÇEK istisnası görünür.
            throw e.cause ?: e
        }
    }

    private fun bigEntities(count: Int): List<SongEntity> = (0 until count).map { i ->
        SongEntity(
            videoId = "vid_$i",
            title = "T".repeat(60),
            artist = "A".repeat(60),
            durationSec = 210L,
            thumbnail = "",
        )
    }

    // =========================================================================
    // 1. Off-heap büyüme → shrink (F02 regression)
    // =========================================================================

    @Test
    fun `buyuk parti bufferi buyutur ve autoShrink retained kapasiteyi geri dusurur`() {
        val dataBuffer = bufferField("threadLocalBuffer")
        invokeAutoShrink() // temiz başlangıç durumu

        val initialCapacity = dataBuffer.get()!!.capacity()
        assertTrue(
            "başlangıç kapasitesi üst sınır içinde olmalı: $initialCapacity",
            initialCapacity <= 128 * 1024,
        )

        // ~2 MB serileştirme: buffer MB boyutuna büyümek ZORUNDADIR.
        val totalSize = invokeSerialize(bigEntities(5_000))
        assertTrue("serileştirme boyutu pozitif olmalı: $totalSize", totalSize > 0)
        val grown = dataBuffer.get()!!.capacity()
        assertTrue(
            "büyük parti buffer'ı büyütmeli (gerçekleşen: $grown bayt)",
            grown > 128 * 1024,
        )

        // F02: çağrı sonrası shrink → kalıcı off-heap tutulmamalı.
        invokeAutoShrink()
        val shrunk = dataBuffer.get()!!.capacity()
        assertTrue(
            "shrink sonrası retained kapasite 128 KB üstünde olmamalı (gerçekleşen: $shrunk)",
            shrunk <= 128 * 1024,
        )
    }

    @Test
    fun `indeks bufferi 32 KB ust sinirina kadar kucultulur`() {
        val indexBuffer = bufferField("threadLocalIndexBuffer")
        invokeAutoShrink()

        // 32 KB'ı AŞAN bir indeks buffer'ı (büyük partilerde 4096+ şarkı için
        // üretilir) shrink'te INITIAL boyuta dönmeli.
        indexBuffer.set(ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN))
        invokeAutoShrink()
        val shrunk = indexBuffer.get()!!.capacity()
        assertTrue(
            "indeks buffer'ı 32 KB üst sınırına inmiş olmalı (gerçekleşen: $shrunk)",
            shrunk <= 32 * 1024,
        )
    }

    // =========================================================================
    // 2. writeUtf8Direct — 64 KB tavanı ve bozuk Unicode
    // =========================================================================

    @Test
    fun `65535 baytlik metin tavana kadar yazilir 65536 reddedilir`() {
        // 65535: SON geçerli bayt sayısı (0xFFFF).
        val bufMax = ByteBuffer.allocateDirect(70_000).order(ByteOrder.LITTLE_ENDIAN)
        invokeWriteUtf8(bufMax, "a".repeat(65_535))
        assertEquals(2 + 65_535, bufMax.position())
        assertEquals(65_535, bufMax.getShort(0).toInt() and 0xFFFF)

        // 65536: tavanın 1 fazlası → IllegalArgumentException, buffer'a hiç yazılmaz.
        val bufOver = ByteBuffer.allocateDirect(70_000).order(ByteOrder.LITTLE_ENDIAN)
        assertThrows(IllegalArgumentException::class.java) {
            invokeWriteUtf8(bufOver, "a".repeat(65_536))
        }
        assertEquals("reddedilen metin buffer'a dokunmamalı", 0, bufOver.position())
    }

    @Test
    fun `eslenmemis surrogate U+FFFD ye guvenli duser ve eslenmis surrogate 4 bayt yazilir`() {
        // Tek (lone) yüksek surrogate: UTF-8'e doğrudan yazılamaz — üretim
        // kodu U+FFFD (EF BF BD) yazar; krash/bozuk durum YOK.
        val bufLone = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN)
        invokeWriteUtf8(bufLone, "\uD800")
        assertEquals(5, bufLone.position()) // 2 (uzunluk) + 3 (U+FFFD)
        assertEquals(3, bufLone.getShort(0).toInt())
        assertEquals(0xEF.toByte(), bufLone.get(2))
        assertEquals(0xBF.toByte(), bufLone.get(3))
        assertEquals(0xBD.toByte(), bufLone.get(4))

        // Doğru eşlenmiş surrogate çifti (emoji): 4 baytlık UTF-8 kod noktası.
        val bufPair = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN)
        invokeWriteUtf8(bufPair, "a\uD83D\uDE00")
        assertEquals(7, bufPair.position()) // 2 + 1 ('a') + 4 (emoji)
        assertEquals(5, bufPair.getShort(0).toInt())
        assertEquals('a'.code.toByte(), bufPair.get(2))
        assertEquals(0xF0.toByte(), bufPair.get(3))
        assertEquals(0x9F.toByte(), bufPair.get(4))
        assertEquals(0x98.toByte(), bufPair.get(5))
        assertEquals(0x80.toByte(), bufPair.get(6))
    }

    // =========================================================================
    // 3. Boş parti serileştirmesi — başlık iskeleti tek başına deterministik
    // =========================================================================

    @Test
    fun `bos parti serileştirmesi yalnizca başlik iskeletini yazar`() {
        val empty = invokeSerialize(emptyList())
        // 16 baytlık sabit başlık: magic(4) + version(2) + flags(2) + count(4)
        // + totalSize placeholder(4); + 0 kayıt: deterministik, büyüme YOK.
        assertEquals(16, empty)
        val dataBuffer = bufferField("threadLocalBuffer")
        assertNotNull(dataBuffer.get())
        invokeAutoShrink()
        assertTrue(dataBuffer.get()!!.capacity() <= 128 * 1024)
    }
}
