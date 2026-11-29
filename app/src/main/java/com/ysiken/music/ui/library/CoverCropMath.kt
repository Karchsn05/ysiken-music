package com.ysiken.music.ui.library

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/**
 * C-AJAN / B3 — Kapak kırpma editörünün SAF (Android çalışma zamanı bağımsız,
 * dolayısıyla unit-test edilebilir) mantığı.
 *
 * Tüm koordinatlar [0,1] normalize edilmiş olup DÖNDÜRÜLÜŞ SONRASI görsel uzayında
 * ifade edilir:
 *   rotation = kullanıcının 90° artımlarıyla seçtiği dönüş (0/90/180/270)
 *   cx, cy   = kare kırpma bölgesinin merkezi
 *   hs       = normalize yarı-kenar; piksel cinsinden yarı-kenar = hs * min(genişlik, yükseklik)
 *
 * Böylece her en-boy oranında seçilen bölge PİKSEL CİNSİNDEN KAREDİR ve nihai
 * 512x512 çıktıya doğrudan eşlenebilir.
 */
const val COVER_OUTPUT_EDGE = 512   // nihai WebP kenarı (px)
const val COVER_PREVIEW_EDGE = 768  // editör ön-izleme en kısa kenarı (px)
const val COVER_HS_MIN = 0.125f     // en yakın zoom: kare kenarı min kenarın 1/4'ü
const val COVER_HS_MAX = 0.5f       // en uzak zoom: min kenar kadar büyük kare (tam kare)

/** Kullanıcı dönüşümünün sonucu: editörden CoverStorageHelper'a aktarılır. */
data class CoverTransform(
    val rotation: Int,
    val cx: Float,
    val cy: Float,
    val hs: Float,
) {
    fun clamped(): CoverTransform = copy(
        rotation = normalizeRotation(rotation),
        cx = cx.coerceIn(0f, 1f),
        cy = cy.coerceIn(0f, 1f),
        hs = hs.coerceIn(COVER_HS_MIN, COVER_HS_MAX),
    )
}

/** Dönüşü 0/90/180/270'a indirgeler (negatif / 360+ değerler güvenli). */
fun normalizeRotation(degrees: Int): Int {
    var d = ((degrees % 360) + 360) % 360
    return (d / 90) * 90
}

/** Dönüş sonrası görsel boyutları; 90/270'de genişlik/yükseklik yer değiştirir. */
fun rotatedDims(w: Int, h: Int, rotation: Int): Pair<Int, Int> =
    when (normalizeRotation(rotation)) {
        90, 270 -> h to w
        else -> w to h
    }

/** Döndürülmüş görsel uzayındaki kare bölgenin piksel Rect'ini döndürür. */
fun CoverTransform.toPixelRect(imgW: Int, imgH: Int): Rect {
    val t = clamped()
    val (rw, rh) = rotatedDims(imgW, imgH, t.rotation)
    val minEdge = rw.coerceAtMost(rh).toFloat()
    val hp = (t.hs * minEdge).coerceAtMost(rw.coerceAtMost(rh).toFloat() / 2f)
    return Rect(t.cx * rw - hp, t.cy * rh - hp, t.cx * rw + hp, t.cy * rh + hp)
}

/**
 * Kare bölgeni görsel sınırları içine alır. Merkez kaydırılır; gerekirse yarı-kenar
 * küçültülür. Bölge kare kalmaya devam eder.
 */
fun Rect.clampSquareInside(imgW: Int, imgH: Int): Rect {
    var hp = width.coerceAtMost(height) / 2f
    val limit = if (imgW < imgH) imgW.toFloat() else imgH.toFloat()
    hp = hp.coerceIn(0f, limit / 2f)
    val cx = (left + width / 2f).coerceIn(hp, imgW.toFloat() - hp)
    val cy = (top + height / 2f).coerceIn(hp, imgH.toFloat() - hp)
    return Rect(cx - hp, cy - hp, cx + hp, cy + hp)
}

/** Panktan (drag): ekran-pikselindeki delta'yı verilen ölçekle görsel uzayına döker. */
fun panCenter(center: Offset, delta: Offset, zoom: Float): Offset =
    Offset(center.x - delta.x / zoom, center.y - delta.y / zoom)

/**
 * Yakınlaştırmada odak noktasının ekrandaki konumunu sabit tutar: yeni görsel-merkezi
 * bu odak noktası aynı ekran noktasıyla eşleşecek şekilde hesaplanır.
 */
fun zoomCenter(
    center: Offset,
    focus: Offset,
    viewCenter: Offset,
    zoomOld: Float,
    zoomNew: Float,
): Offset {
    val imgFocusX = center.x + (focus.x - viewCenter.x) / zoomOld
    val imgFocusY = center.y + (focus.y - viewCenter.y) / zoomOld
    return Offset(
        imgFocusX - (focus.x - viewCenter.x) / zoomNew,
        imgFocusY - (focus.y - viewCenter.y) / zoomNew,
    )
}

/**
 * [center] noktasını [pivot] etrafında [degreesCW] kadar döndürüp, döndürülmüş görsel
 * sınırları içinde döndürür. (90°: (x,y) -> pivot + (-dy, dx) gibi.)
 */
fun rotateCenterAbout(
    center: Offset,
    pivot: Offset,
    imgW: Int,
    imgH: Int,
    degreesCW: Int,
): Offset {
    val d = normalizeRotation(degreesCW)
    if (d == 0) return center
    val dx = center.x - pivot.x
    val dy = center.y - pivot.y
    val (ndx, ndy) = when (d) {
        90 -> -dy to dx      // 90° CW: (dx,dy) -> (-dy, dx)
        180 -> -dx to -dy
        else -> dy to -dx    // 270° CW = 90° CCW: (dx,dy) -> (dy, -dx)
    }
    val (nw, nh) = rotatedDims(imgW, imgH, d)
    return Offset(
        (pivot.x + ndx).coerceIn(0f, nw.toFloat()),
        (pivot.y + ndy).coerceIn(0f, nh.toFloat()),
    )
}
