package com.ysiken.music.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Pre-computed zero-allocation ARGB Color constants for glass surfaces.
 * Prevents JVM boxing overhead of Color.copy(alpha = ...) in hot Compose draw and layout passes.
 */
object GlassColors {
    val White05 = Color(0x0DFFFFFF)
    val White08 = Color(0x14FFFFFF)
    val White24 = Color(0x3DFFFFFF)
    val White25 = Color(0x40FFFFFF)
    val White30 = Color(0x4DFFFFFF)
    val White40 = Color(0x66FFFFFF)
    val White45 = Color(0x73FFFFFF)
    val White50 = Color(0x80FFFFFF)
    val White10 = Color(0x1AFFFFFF)
    val White14 = Color(0x24FFFFFF)
    val White55 = Color(0x8CFFFFFF)
    val White60 = Color(0x99FFFFFF)
    val White65 = Color(0xA6FFFFFF)
    val White70 = Color(0xB3FFFFFF)
    val White85 = Color(0xD9FFFFFF)
    val Black05 = Color(0x0D000000)
    val Black32 = Color(0x52000000)
    val Black35 = Color(0x59000000)
    val Black38 = Color(0x61000000)
    val Black55 = Color(0x8C000000)
}

/**
 * Ysiken Music "kutucuk dili" — TEK doğruluk kaynağı (2026-10-05 mülakat, U1 envanteri,
 * Keşfet referans ölçüleri).
 *
 * Kural: cam yüzeyler bu token'larla kurulur; el yapımı yarıçap/alfa/padding değerleri
 * buraya çekilir. Dinamik albüm tinti yalnız İÇERİK kartlarında/minibarda kalır;
 * başlık kapsülü, çember buton gibi yapısal yüzeyler NÖTR camdır.
 *
 * DOKUNULMAZ: OptionsSheet'in beyaz kenarlık alfası (0.38) bilinçli olarak buraya
 * bağlanmadı — o değer lead'in dosyasında kalır.
 */
object GlassTokens {
    // --- Şekiller ---
    val ShapeCapsule = RoundedCornerShape(22.dp)   // başlık kapsülü + tam genişlik arama barı
    val ShapeCard = RoundedCornerShape(14.dp)      // liste kartı / kutucuk satır
    val ShapeChip = RoundedCornerShape(18.dp)      // çip/hap
    val ShapeThumb = RoundedCornerShape(8.dp)      // 50dp şarkı kapağı
    val ShapeTile = RoundedCornerShape(10.dp)      // 44dp ikon kutusu

    // --- Zemin / kenarlık ---
    val RowBgAlpha = 0.05f                         // statik kutucuk zemini
    val ChipBgAlpha = 0.07f                        // çip zemini
    val BorderWidth = 1.dp
    val BorderAlpha = 0.30f                        // beyaz kenarlık (OptionsSheet'in 0.38'i DOKUNULMAZ)

    // --- Boşluklar ---
    val PadScreenH = 16.dp
    val PadRowH = 14.dp
    val PadRowV = 12.dp                            // kart satır içi
    val PadPlainRowV = 6.dp                        // camsız şarkı satırı dikey
    val PadCapsuleH = 16.dp
    val PadCapsuleV = 8.dp                         // Keşfet standardı (16/10'lar buna çekilir)
    val HeaderOffset = 10.dp                       // cam üst bar altı içerik açığı

    // REV9 Görev H (2026-10-06) — BottomListPad YATAYDA KÜÇÜLÜR. 240dp sabiti
    // dikeyde mini player + alt bar için gerekli; yatayda (yükseklik ~360dp)
    // ekranın 2/3'ünü yiyip listenin "bitecek gibi değil" hissi veriyordu
    // (H raporu §1.1). @Composable getter: 12+ çağrı noktası DEĞİŞMEDEN tümü
    // koşullu değeri okur. Dikey davranış AYNEN 240dp.
    val BottomListPad: Dp
        @Composable get() {
            val configuration = LocalConfiguration.current
            return if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                160.dp
            } else {
                240.dp
            }
        }

    // --- Ölçüler ---
    val CircleSize = 42.dp                         // ikon çemberleri (40/46 olanlar buna çekilir)
    val RowMinHeight = 62.dp
    val CapsuleMinHeight = 44.dp
    val ActionPillHeight = 40.dp                   // Kitaplık aksiyon hapsi (Çalma Listesi/Aktar): İNCE hap dili

    // --- Tipografi / ikon ---
    val RowTitleSize = 15.sp
    val RowSubAlpha = 0.60f
    val IconAlpha = 0.70f
}
