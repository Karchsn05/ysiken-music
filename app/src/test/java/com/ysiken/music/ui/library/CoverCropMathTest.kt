package com.ysiken.music.ui.library

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-AJAN / B3 — kapak kırpma editörü saf mantığı kontratı
 * ([CoverCropMath]; `CoverStorageHelper.sampleSizeFor` iki-geçiş OOM koruması).
 * Android çalışma zamanına bağımsız (sadece javac/ Robolectric android.jar).
 */
class CoverCropMathTest {

    @Test
    fun `dönüş normalizasyonu 0 90 180 270ya indirgelenir`() {
        assertEquals(0, normalizeRotation(0))
        assertEquals(90, normalizeRotation(90))
        assertEquals(180, normalizeRotation(180))
        assertEquals(270, normalizeRotation(270))
        assertEquals(0, normalizeRotation(360))
        assertEquals(0, normalizeRotation(720))
        assertEquals(270, normalizeRotation(-90))
        assertEquals(180, normalizeRotation(-100)) // -100+360=260 -> 180
        assertEquals(90, normalizeRotation(450))   // 450%360=90
        assertEquals(270, normalizeRotation(-450)) // -450+720=270
    }

    @Test
    fun `döndürülmüş boyutlar 90 ve 270de yer değiştirir`() {
        assertEquals(100 to 200, rotatedDims(100, 200, 0))
        assertEquals(100 to 200, rotatedDims(100, 200, 180))
        assertEquals(200 to 100, rotatedDims(100, 200, 90))
        assertEquals(200 to 100, rotatedDims(100, 200, 270))
        assertEquals(200 to 100, rotatedDims(100, 200, -90))
    }

    @Test
    fun `kare bölgenin piksel rect'i her zaman kaledir`() {
        // 400x300, merkez (%50,%50), hs=0.25 => piksel yarı-kenar = 0.25*300 = 75
        val rect = CoverTransform(0, 0.5f, 0.5f, 0.25f).toPixelRect(400, 300)
        assertEquals(1f, rect.width / rect.height, 0f)
        assertEquals(150f, rect.width, 0f)
        assertEquals(125f, rect.left, 0f)
        assertEquals(75f, rect.top, 0f)

        // 90° döndürülmüş uzay: 400x300 -> 300x400, ortamız (150,200)
        val rect90 = CoverTransform(90, 0.5f, 0.5f, 0.25f).toPixelRect(400, 300)
        assertEquals(1f, rect90.width / rect90.height, 0f)
        assertEquals(75f, rect90.left, 0f)
        assertEquals(125f, rect90.top, 0f)
    }

    @Test
    fun `bölge görsel sınırı dışına çıkınca kırpılır ve kaledir`() {
        val r = Rect(-50f, -50f, 150f, 150f).clampSquareInside(100, 100)
        assertEquals(100f, r.width, 0f)
        assertEquals(100f, r.height, 0f)
        assertEquals(0f, r.left, 0f)
        assertEquals(0f, r.top, 0f)

        // bölüm çok küçük: yarı-kenar daraltılır, merkez korunmaya çalışılır
        val r2 = Rect(10f, 10f, 90f, 90f).clampSquareInside(40, 40)
        assertEquals(1f, r2.width / r2.height, 0f)
        assertTrue(r2.left >= 0f && r2.right <= 40f)
        assertTrue(r2.top >= 0f && r2.bottom <= 40f)
    }

    @Test
    fun `panktan delta gecmesi`() {
        val c = panCenter(Offset(100f, 100f), Offset(20f, 10f), 2f)
        assertEquals(90f, c.x, 0f)
        assertEquals(95f, c.y, 0f)
    }

    @Test
    fun `yakınlastirma odak noktasini ekranda sabit tutar`() {
        // odak zaten ekran merkezindeyse merkez degismez
        val zc1 = zoomCenter(Offset(100f, 100f), Offset(100f, 100f), Offset(100f, 100f), 1f, 2f)
        assertEquals(100f, zc1.x, 0f)
        assertEquals(100f, zc1.y, 0f)
        // odak 50px sagda, 2x zoom -> imaj-focused konumunu geri otele
        val zc2 = zoomCenter(Offset(100f, 100f), Offset(150f, 100f), Offset(100f, 100f), 1f, 2f)
        assertEquals(125f, zc2.x, 0f)
        assertEquals(100f, zc2.y, 0f)
    }

    @Test
    fun `90 dogurmede merkezi gorsel merkezi etrafinda esler`() {
        // 100x100, merkez (30,40), pivot (50,50), 90 CW: dx=-20,dy=-10 -> (-dy,dx)=(10,-20) -> (60,30)
        val nc = rotateCenterAbout(Offset(30f, 40f), Offset(50f, 50f), 100, 100, 90)
        assertEquals(60f, nc.x, 0f)
        assertEquals(30f, nc.y, 0f)

        // 180 -> (70,60); 270 CW = 90 CCW -> (dy,-dx)=(-10,20) -> (40,70)
        val n180 = rotateCenterAbout(Offset(30f, 40f), Offset(50f, 50f), 100, 100, 180)
        assertEquals(70f, n180.x, 0f)
        assertEquals(60f, n180.y, 0f)
        val n270 = rotateCenterAbout(Offset(30f, 40f), Offset(50f, 50f), 100, 100, 270)
        assertEquals(40f, n270.x, 0f)
        assertEquals(70f, n270.y, 0f)

        // non-kare: 200x100, merkez (150,40), pivot (100,50), 90 CW: dx=50,dy=-10 -> (-dy,dx)=(10,50) -> (110,100) -> x sinira daralir
        val nc2 = rotateCenterAbout(Offset(150f, 40f), Offset(100f, 50f), 200, 100, 90)
        assertEquals(100f, nc2.x, 0f)
        assertEquals(100f, nc2.y, 0f)
    }

    @Test
    fun `sampleSizeFor iki-gecis ORUM korumasi degerleri`() {
        assertEquals(1, CoverStorageHelper.sampleSizeFor(1000, 1000, 512))
        assertEquals(1, CoverStorageHelper.sampleSizeFor(512, 512, 512))
        assertEquals(2, CoverStorageHelper.sampleSizeFor(1024, 1024, 512))
        assertEquals(4, CoverStorageHelper.sampleSizeFor(2048, 2048, 512))
        assertEquals(4, CoverStorageHelper.sampleSizeFor(4000, 3000, 512))
        assertEquals(1, CoverStorageHelper.sampleSizeFor(100, 100, 512))
        assertEquals(32, CoverStorageHelper.sampleSizeFor(20000, 20000, 512))
    }

    @Test
    fun `coverTransform clamped sinirlari surekli tutar`() {
        val t = CoverTransform(400, 1.5f, -0.5f, 0.9f).clamped()
        assertEquals(0, t.rotation)
        assertEquals(1f, t.cx, 0f)
        assertEquals(0f, t.cy, 0f)
        assertEquals(COVER_HS_MAX, t.hs, 0f)

        val t2 = CoverTransform(270, 0.5f, 0.5f, 0.05f).clamped()
        assertEquals(COVER_HS_MIN, t2.hs, 0f)
    }
}
