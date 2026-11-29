package com.ysiken.music.ui.library

import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassColors
import com.ysiken.music.ui.components.GlassTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * C-AJAN / B3 — Kapak kırpma editörü (tam ekran dialog).
 *
 * 1:1 kare çerçeve içinde sürükle (pan) + kıvılcım-zoom (pinch) + çift dokunma (1x/2x)
 * + 90° döndürme + sıfırlama + zoom slider kontrolleri.
 *
 * Estetik: GlassTokens + GlassCircleButton; sabit RoundedCornerShape veya hardcoded
 * renk yok. Üst ve alt barlar sabit (status/navigation bars padding); orta alan
 * weight(1f) ile ölçeklenir, döndürmede ASLA zıplama yapmaz.
 */
@Composable
fun CoverCropEditor(
    uri: Uri,
    onSave: (CoverTransform) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var previewSize by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    var rotation by remember { mutableIntStateOf(0) }
    var cx by remember { mutableFloatStateOf(0.5f) }
    var cy by remember { mutableFloatStateOf(0.5f) }
    var hs by remember { mutableFloatStateOf(0.5f) }

    // EXIF-düzeltmeli ön-izleme (IO'da); URI değiştiğinde yeniden çözülür.
    LaunchedEffect(uri) {
        preview = null
        previewSize = null
        scope.launch {
            withContext(Dispatchers.IO) {
                val bitmap = CoverStorageHelper.decodePreviewBitmap(context, uri)
                withContext(Dispatchers.Main) {
                    preview = bitmap
                    previewSize = bitmap?.let { it.width to it.height }
                }
            }
        }
    }

    // Kullanıcı döndürmesi ile ön-izleme bitmap'i döndürülür (rotasyon değiştiğinde).
    val rotatedPreview = remember(preview, rotation) {
        preview?.let { rotateBitmap(it, rotation) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0D0D0E)),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ---------- 1. ÜST BAR: Sabit [X] Kapat | Başlık | [✓] Kaydet ----------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                GlassCircleButton(
                    backdrop = null,
                    onClick = onCancel,
                    icon = Icons.Filled.Close,
                    contentDescription = "İptal",
                    size = 38.dp,
                )
                Text(
                    text = "Kapak Düzenle",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = Color.White,
                )
                GlassCircleButton(
                    backdrop = null,
                    onClick = {
                        onSave(CoverTransform(rotation, cx, cy, hs).clamped())
                    },
                    icon = Icons.Filled.Check,
                    contentDescription = "Kaydet",
                    size = 38.dp,
                    tint = MaterialTheme.colorScheme.primary,
                    iconTint = MaterialTheme.colorScheme.onPrimary,
                )
            }

            // ---------- 2. ORTA ALAN: 1:1 Sabit Kırpma Çerçevesi + Viewport ----------
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                val currentPreview = rotatedPreview
                val currentSize = previewSize

                if (currentPreview == null || currentSize == null) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(36.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 3.dp,
                        )
                    }
                    return@BoxWithConstraints
                }

                val viewW = constraints.maxWidth.toFloat()
                val viewH = constraints.maxHeight.toFloat()
                val viewCenter = Offset(viewW / 2f, viewH / 2f)

                // 1:1 kare kırpma çerçeve boyutu (orta alanın %78'i, min 220dp, max 420dp)
                val frameDp = with(density) {
                    val minEdgeDp = minOf(viewW, viewH) / density.density
                    (minEdgeDp * 0.78f).coerceIn(220f, 420f).dp
                }
                val framePx = with(density) { frameDp.toPx() }

                val (pw, ph) = currentSize
                val (rw, rh) = rotatedDims(pw, ph, rotation)
                val minEdge = minOf(rw, rh).toFloat()
                val curHs = hs.coerceIn(COVER_HS_MIN, COVER_HS_MAX)
                val hpix = (curHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                val centerPix = Offset(cx.coerceIn(0f, 1f) * rw, cy.coerceIn(0f, 1f) * rh)
                val zoom = framePx / (2 * hpix)

                /** Merkez ve yarı-kenarı görsel sınırları içine alıp state'e yazar. */
                fun commitTo(newCx: Float = cx, newCy: Float = cy, newHs: Float = hs) {
                    val targetHs = newHs.coerceIn(COVER_HS_MIN, COVER_HS_MAX)
                    val hpix2 = (targetHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                    cx = newCx.coerceIn(hpix2 / rw, 1f - hpix2 / rw)
                    cy = newCy.coerceIn(hpix2 / rh, 1f - hpix2 / rh)
                    hs = targetHs
                }

                val fl = viewCenter.x - framePx / 2f
                val ft = viewCenter.y - framePx / 2f
                val fr = viewCenter.x + framePx / 2f
                val fb = viewCenter.y + framePx / 2f

                val currentViewCenter by rememberUpdatedState(viewCenter)
                val currentFramePx by rememberUpdatedState(framePx)

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(currentSize, rotation) {
                            detectTapGestures(
                                onDoubleTap = { tapOffset ->
                                    val (rw, rh) = rotatedDims(pw, ph, rotation)
                                    val minEdge = minOf(rw, rh).toFloat()
                                    val curHs = hs.coerceIn(COVER_HS_MIN, COVER_HS_MAX)
                                    val curHpix = (curHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                                    val curCenter = Offset(cx.coerceIn(0f, 1f) * rw, cy.coerceIn(0f, 1f) * rh)
                                    val curZoom = currentFramePx / (2 * curHpix)

                                    if (curHs < 0.35f) {
                                        // Zaten yakınlaşılmış, 1x tam görünüme sıfırla
                                        commitTo(newHs = COVER_HS_MAX)
                                    } else {
                                        // 2x yakınlaştır ve tıklanan noktayı merkeze al
                                        val targetHs = 0.25f
                                        val hpix2 = (targetHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                                        val zoomNew = currentFramePx / (2 * hpix2)
                                        val newCenterZ = zoomCenter(
                                            center = curCenter,
                                            focus = tapOffset,
                                            viewCenter = currentViewCenter,
                                            zoomOld = curZoom,
                                            zoomNew = zoomNew,
                                        )
                                        commitTo(
                                            newCx = newCenterZ.x / rw,
                                            newCy = newCenterZ.y / rh,
                                            newHs = targetHs,
                                        )
                                    }
                                },
                            )
                        }
                        .pointerInput(currentSize, rotation) {
                            detectTransformGestures { centroid, pan, gestureZoom, _ ->
                                val (rw, rh) = rotatedDims(pw, ph, rotation)
                                val minEdge = minOf(rw, rh).toFloat()

                                // Her gesture tick'inde güncel State değerlerini oku (asla bayat kalmaz)
                                val curHs = hs.coerceIn(COVER_HS_MIN, COVER_HS_MAX)
                                val curHpix = (curHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                                val curCenter = Offset(cx.coerceIn(0f, 1f) * rw, cy.coerceIn(0f, 1f) * rh)
                                val curZoom = currentFramePx / (2 * curHpix)

                                var targetHs = curHs
                                var targetCenter = curCenter

                                if (gestureZoom != 1f) {
                                    targetHs = (curHs / gestureZoom).coerceIn(COVER_HS_MIN, COVER_HS_MAX)
                                    val targetHpix = (targetHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                                    val zoomNew = currentFramePx / (2 * targetHpix)
                                    targetCenter = zoomCenter(
                                        center = curCenter,
                                        focus = centroid,
                                        viewCenter = currentViewCenter,
                                        zoomOld = curZoom,
                                        zoomNew = zoomNew,
                                    )
                                }

                                if (pan != Offset.Zero) {
                                    val effectiveZoom = if (gestureZoom != 1f) {
                                        val targetHpix = (targetHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                                        currentFramePx / (2 * targetHpix)
                                    } else {
                                        curZoom
                                    }
                                    targetCenter = panCenter(targetCenter, pan, effectiveZoom)
                                }

                                if (gestureZoom != 1f || pan != Offset.Zero) {
                                    commitTo(
                                        newCx = targetCenter.x / rw,
                                        newCy = targetCenter.y / rh,
                                        newHs = targetHs,
                                    )
                                }
                            }
                        },
                ) {
                    val w = size.width
                    val h = size.height

                    // 1) Görsel (çerçevenin arkasında, tam odak ve ölçekle)
                    withTransform({
                        translate(viewCenter.x, viewCenter.y)
                        scale(zoom, zoom, Offset.Zero)
                        translate(-centerPix.x, -centerPix.y)
                    }) {
                        drawImage(
                            image = currentPreview.asImageBitmap(),
                            filterQuality = FilterQuality.Medium,
                        )
                    }

                    // 2) Çerçevenin DIŞI: %60 karartılmış (scrim overlay)
                    val scrimColor = Color.Black.copy(alpha = 0.60f)
                    if (ft > 0f) drawRect(scrimColor, topLeft = Offset.Zero, size = Size(w, ft))
                    if (fb < h) drawRect(scrimColor, topLeft = Offset(0f, fb), size = Size(w, h - fb))
                    if (fl > 0f) drawRect(scrimColor, topLeft = Offset(0f, ft), size = Size(fl, framePx))
                    if (fr < w) drawRect(scrimColor, topLeft = Offset(fr, ft), size = Size(w - fr, framePx))

                    // 3) Çerçevenin KENARI: 1.5dp parlak beyaz sınır (GlassColors.White85)
                    val borderStroke = 1.5.dp.toPx()
                    drawRect(
                        color = GlassColors.White85,
                        topLeft = Offset(fl, ft),
                        size = Size(framePx, framePx),
                        style = Stroke(width = borderStroke),
                    )

                    // 4) Çerçevenin İÇİ: 3x3 ızgara çizgileri (GlassColors.White40, 1dp)
                    val gridColor = GlassColors.White40
                    val gridStroke = 1.dp.toPx()
                    val step = framePx / 3f
                    // Dikey çizgiler
                    drawLine(gridColor, Offset(fl + step, ft), Offset(fl + step, fb), strokeWidth = gridStroke)
                    drawLine(gridColor, Offset(fl + 2 * step, ft), Offset(fl + 2 * step, fb), strokeWidth = gridStroke)
                    // Yatay çizgiler
                    drawLine(gridColor, Offset(fl, ft + step), Offset(fr, ft + step), strokeWidth = gridStroke)
                    drawLine(gridColor, Offset(fl, ft + 2 * step), Offset(fr, ft + 2 * step), strokeWidth = gridStroke)

                    // 5) 4 Köşede L şeklinde köşe tutamaçları (3dp kalınlık, GlassColors.White85)
                    val cornerLen = 22.dp.toPx()
                    val cornerStroke = 3.dp.toPx()
                    val cornerColor = GlassColors.White85
                    // Sol-Üst
                    drawLine(cornerColor, Offset(fl, ft), Offset(fl + cornerLen, ft), strokeWidth = cornerStroke)
                    drawLine(cornerColor, Offset(fl, ft), Offset(fl, ft + cornerLen), strokeWidth = cornerStroke)
                    // Sağ-Üst
                    drawLine(cornerColor, Offset(fr, ft), Offset(fr - cornerLen, ft), strokeWidth = cornerStroke)
                    drawLine(cornerColor, Offset(fr, ft), Offset(fr, ft + cornerLen), strokeWidth = cornerStroke)
                    // Sol-Alt
                    drawLine(cornerColor, Offset(fl, fb), Offset(fl + cornerLen, fb), strokeWidth = cornerStroke)
                    drawLine(cornerColor, Offset(fl, fb), Offset(fl, fb - cornerLen), strokeWidth = cornerStroke)
                    // Sağ-Alt
                    drawLine(cornerColor, Offset(fr, fb), Offset(fr - cornerLen, fb), strokeWidth = cornerStroke)
                    drawLine(cornerColor, Offset(fr, fb), Offset(fr, fb - cornerLen), strokeWidth = cornerStroke)
                }
            }

            // ---------- 3. ALT BAR: Zoom Slider & Aksiyon Butonları ----------
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Zoom Slider: [-] Slider [+]
                val sliderFraction = ((COVER_HS_MAX - hs) / (COVER_HS_MAX - COVER_HS_MIN)).coerceIn(0f, 1f)
                val currentSize = previewSize
                val (pw, ph) = currentSize ?: (1 to 1)
                val (rw, rh) = rotatedDims(pw, ph, rotation)
                val minEdge = minOf(rw, rh).toFloat()

                fun commitHs(newHs: Float) {
                    val targetHs = newHs.coerceIn(COVER_HS_MIN, COVER_HS_MAX)
                    val hpix2 = (targetHs * minEdge).coerceAtMost(minOf(rw, rh) / 2f)
                    cx = cx.coerceIn(hpix2 / rw, 1f - hpix2 / rw)
                    cy = cy.coerceIn(hpix2 / rh, 1f - hpix2 / rh)
                    hs = targetHs
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = { commitHs(hs + 0.05f) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Remove,
                            contentDescription = "Uzaklaştır",
                            tint = GlassColors.White70,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Slider(
                        value = sliderFraction,
                        onValueChange = { frac ->
                            val targetHs = COVER_HS_MAX - frac * (COVER_HS_MAX - COVER_HS_MIN)
                            commitHs(targetHs)
                        },
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = GlassColors.White24,
                        ),
                    )

                    IconButton(
                        onClick = { commitHs(hs - 0.05f) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "Yakınlaştır",
                            tint = GlassColors.White70,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Aksiyon Butonları: 90° Döndür & Sıfırla
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 90° Döndür
                    Row(
                        modifier = Modifier
                            .clip(GlassTokens.ShapeChip)
                            .background(Color.White.copy(alpha = GlassTokens.ChipBgAlpha))
                            .border(GlassTokens.BorderWidth, Color.White.copy(alpha = GlassTokens.BorderAlpha), GlassTokens.ShapeChip)
                            .clickable {
                                if (currentSize != null) {
                                    val newRot = normalizeRotation(rotation + 90)
                                    val (ow, oh) = rotatedDims(pw, ph, rotation)
                                    val oldCenter = Offset(cx * ow, cy * oh)
                                    val pivot = Offset(ow / 2f, oh / 2f)
                                    val newCenter = rotateCenterAbout(oldCenter, pivot, ow, oh, newRot)
                                    val (nw, nh) = rotatedDims(pw, ph, newRot)
                                    rotation = newRot
                                    cx = newCenter.x / nw
                                    cy = newCenter.y / nh
                                    val minEdgeN = minOf(nw, nh).toFloat()
                                    val hpixN = (hs * minEdgeN).coerceAtMost(minOf(nw, nh) / 2f)
                                    cx = cx.coerceIn(hpixN / nw, 1f - hpixN / nw)
                                    cy = cy.coerceIn(hpixN / nh, 1f - hpixN / nh)
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RotateRight,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "90° Döndür",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = Color.White,
                        )
                    }

                    Spacer(Modifier.width(16.dp))

                    // Sıfırla
                    Row(
                        modifier = Modifier
                            .clip(GlassTokens.ShapeChip)
                            .background(Color.White.copy(alpha = GlassTokens.ChipBgAlpha))
                            .border(GlassTokens.BorderWidth, Color.White.copy(alpha = GlassTokens.BorderAlpha), GlassTokens.ShapeChip)
                            .clickable {
                                rotation = 0
                                cx = 0.5f
                                cy = 0.5f
                                hs = COVER_HS_MAX
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RestartAlt,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Sıfırla",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

private fun rotateBitmap(bm: Bitmap, degrees: Int): Bitmap {
    val d = normalizeRotation(degrees)
    return if (d == 0) bm else {
        Bitmap.createBitmap(
            bm,
            0,
            0,
            bm.width,
            bm.height,
            Matrix().apply { postRotate(d.toFloat(), bm.width / 2f, bm.height / 2f) },
            true,
        )
    }
}
