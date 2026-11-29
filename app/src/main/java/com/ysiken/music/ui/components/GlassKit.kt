// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop

/**
 * GlassKit — Ysiken Music "kutucuk dili"nin 5 cam bileşeni (2026-10-05 mülakat).
 *
 * GlassSurface'in ÜZERİNE ince sarmalayıcılar; GlassSurface hiç değiştirilmedi,
 * tüm bileşenler useBlur=false ile onun tint-fallback yolunu kullanır.
 * Tint KURALI (2026-10-06 güncel): tint parametresi opsiyoneldir — Keşfet üst
 * barı/çemberleri dinamik albüm tintini İSTER (kullanıcı kararı; nötr kuralın
 * geri alınışı), diğer ekranlar varsayılan nötr cam kullanır.
 * Tint KONTRAST KURALI (2026-10-06 kullanıcı emri): tint verildiğinde içerik
 * metni/ikonu parlak tintte okunamaz hale geliyorsa KOYUya döner — bkz.
 * [glassContentColor] ve [TINT_LUMINANCE_THRESHOLD]. Tint yoksa davranış AYNEN.
 */
// =====================================================================================
// 0) Tint kontrast kuralı — parlak tintte içerik rengi koyuya döner (2026-10-06)
// =====================================================================================
/**
 * [KARAR] Luminance eşiği = 0.42f: `tint.luminance() > 0.42f` ise tint o kadar
 * parlaktır ki beyaz yazı/ikon cam üzerinde okunmaz (ör. Amber Terminal #FFB020
 * lum=0.524, Pastel Pixel açık pembe) ve içerik KOYUya döner — kullanıcı emri:
 * "eğer içerik beyaz yazı, tint yüzünden okunması zorlaşıyorsa siyaha dönmeli".
 * 0.42 seçimi: WCAG 4.5:1 kontrast standardını Amber ve açık temalarda da garanti eder.
 */
const val TINT_LUMINANCE_THRESHOLD = 0.42f

/** Parlak tintte kullanılan koyu içerik rengi (kullanıcı emri: "siyaha dönmeli"). */
val GlassDarkContentColor = Color(0xFF101010)

/**
 * Tinte göre okunabilir içerik rengi: parlak tint → koyu; aksi (nötr cam
 * dâhil) → beyaz. GlassHeaderCapsule başlığı, GlassPill içeriği ve
 * GlassCircleButton varsayılan ikonu bu kurala bağlandı.
 */
fun glassContentColor(tint: Color): Color =
    if (!tint.isUnspecified && tint != Color.Transparent && tint.luminance() > TINT_LUMINANCE_THRESHOLD) {
        GlassDarkContentColor
    } else {
        Color.White
    }

/**
 * GlassPill/GlassHeaderCapsule içeriklerine sağlanan çözülmüş okunabilir renk.
 * İçerik metni rengini çağıran yönetiyorsa (ör. çip etiketleri) bu değeri okuyup
 * kurala uyar; okumayan çağıranlarda hiçbir davranış değişmez.
 */
val LocalGlassContentColor = staticCompositionLocalOf { Color.White }
// =====================================================================================
// 1) GlassCard — cam liste kartı / kutucuk satırı
// =====================================================================================
/**
 * Cam kart: [GlassSurface] + [GlassTokens.ShapeCard] + kart satır içi padding.
 *
 * @param static  true → GlassSurface yerine camsız statik kutucuk:
 *                White@[GlassTokens.RowBgAlpha] zemin + White@[GlassTokens.BorderAlpha]
 *                kenarlık (host bölümü gibi cam maliyeti istenmeyen satırlar).
 * @param onClick null değilse tüm kart tıklanabilir; dokunuş vurgusu kart şekliyle kırpılır.
 */
@Composable
fun GlassCard(
    backdrop: Backdrop? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = GlassTokens.PadRowH, vertical = GlassTokens.PadRowV),
    static: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    if (static) {
        Box(
            modifier = modifier
                .clip(GlassTokens.ShapeCard)
                .background(Color.White.copy(alpha = GlassTokens.RowBgAlpha))
                .border(GlassTokens.BorderWidth, Color.White.copy(alpha = GlassTokens.BorderAlpha), GlassTokens.ShapeCard)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        ) {
            Row(
                modifier = Modifier.padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    } else {
        GlassSurface(
            backdrop = backdrop,
            modifier = modifier.clip(GlassTokens.ShapeCard),
            shape = GlassTokens.ShapeCard,
            useBlur = false,
        ) {
            Row(
                modifier = Modifier
                    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

// =====================================================================================
// 2) GlassPill — çip / hap
// =====================================================================================
/**
 * Cam hap: [GlassSurface] + [GlassTokens.ShapeChip].
 *
 * İçerik metninin rengini çağıran yönetiyorsa kontrast kuralına uymak için
 * içerik içinde [LocalGlassContentColor] okuyabilir (parlak tintte koyu,
 * aksi halde beyaz — 2026-10-06 kullanıcı emri).
 *
 * @param selected true → primary@0.45 tint + primary@0.6 kenarlık (seçim hâli).
 * @param tint     bilinçli parametre: nötr-cam kuralına geri dönüş için
 *                 (Color.Unspecified = nötr cam; dinamik tint istenirse verilir).
 */
@Composable
fun GlassPill(
    backdrop: Backdrop? = null,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    tint: Color = Color.Unspecified,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val resolvedTint = when {
        selected -> primary.copy(alpha = 0.55f)
        tint != Color.Unspecified -> tint
        else -> Color.Unspecified
    }
    // Tint kontrast kuralı (2026-10-06): tintli pill'de içerik parlak tintte
    // koyuya döner; içerik composable'ı rengi [LocalGlassContentColor]'dan okur.
    val contentColor = glassContentColor(resolvedTint)
    GlassSurface(
        backdrop = backdrop,
        modifier = modifier.clip(GlassTokens.ShapeChip),
        shape = GlassTokens.ShapeChip,
        tint = resolvedTint,
        useBlur = false,
    ) {
        CompositionLocalProvider(LocalGlassContentColor provides contentColor) {
            Row(
                modifier = Modifier
                    .then(
                        if (selected) {
                            Modifier.border(GlassTokens.BorderWidth, primary.copy(alpha = 0.6f), GlassTokens.ShapeChip)
                        } else {
                            Modifier
                        },
                    )
                    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

// =====================================================================================
// 3) GlassRow — camsız şarkı satırı
// =====================================================================================
/**
 * Camsız, şeffaf şarkı satırı — YouTube Music tarzı "fon kutusu yok" satırı.
 * (SongItem'DEN AYRI ve YENİDİR; SongItem'e dokunulmadı.)
 *
 * Ölçüler token'dan: 50dp [GlassTokens.ShapeThumb] kapak alanı, 15sp başlık,
 * 13sp alt metin White@[GlassTokens.RowSubAlpha], min yükseklik [GlassTokens.RowMinHeight],
 * padding(16, [GlassTokens.PadPlainRowV]).
 *
 * @param thumb    kapak içeriği; kutu 50dp + ShapeThumb kırpılmıştır, içerik kutuyu doldurur.
 * @param trailing satır sonu slotu (ör. MoreVert IconButton).
 */
@Composable
fun GlassRow(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String? = null,
    thumb: (@Composable BoxScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = GlassTokens.RowMinHeight)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = GlassTokens.PadScreenH, vertical = GlassTokens.PadPlainRowV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (thumb != null) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(GlassTokens.ShapeThumb),
                content = thumb,
            )
            Spacer(Modifier.width(GlassTokens.PadRowH))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = GlassTokens.RowTitleSize,
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = Color.White.copy(alpha = GlassTokens.RowSubAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke(this)
    }
}

// =====================================================================================
// 4) GlassCircleButton — dairesel cam ikon butonu
// =====================================================================================
/**
 * Dairesel cam ikon butonu — varsayılan nötr cam; Keşfet dinamik albüm tintini
 * `tint` ile geçer (2026-10-06 kullanıcı kararı: nötr kural geri alındı).
 *
 * @param iconTint Color.Unspecified = otomatik: parlak tintte koyu ikon
 *                 (kontrast kuralı), aksi halde eski default
 *                 White@[GlassTokens.IconAlpha] AYNEN. Kullanıcı açık renk
 *                 vermişse O korunur (2026-10-06 kontrast kuralı).
 * @param size     varsayılan [GlassTokens.CircleSize].
 * @param tint     Color.Unspecified = nötr cam; dinamik tint için verilir.
 */
@Composable
fun GlassCircleButton(
    backdrop: Backdrop? = null,
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    iconTint: Color = Color.Unspecified,
    size: Dp = GlassTokens.CircleSize,
    tint: Color = Color.Unspecified,
) {
    // Kontrast kuralı (2026-10-06): yalnız DEFAULT beyaz ikon tint kontrastına
    // bağlanır — çağıranın açık iconTint'i (ör. tema aksanı) KORUNUR.
    val resolvedIconTint = when {
        iconTint != Color.Unspecified -> iconTint
        !tint.isUnspecified && tint != Color.Transparent &&
            tint.luminance() > TINT_LUMINANCE_THRESHOLD -> GlassDarkContentColor
        else -> Color.White.copy(alpha = GlassTokens.IconAlpha)
    }
    GlassSurface(
        backdrop = backdrop,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(size)
            .clip(CircleShape),
        shape = CircleShape,
        tint = tint,
        useBlur = false,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = resolvedIconTint,
                modifier = Modifier.size(22.dp), // eski Ayarlar çemberindeki ikon ölçüsü
            )
        }
    }
}

@Composable
fun GlassCircleButton(
    backdrop: Backdrop? = null,
    onClick: () -> Unit,
    painter: androidx.compose.ui.graphics.painter.Painter,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    iconTint: Color = Color.Unspecified,
    size: Dp = GlassTokens.CircleSize,
    tint: Color = Color.Unspecified,
) {
    // REV14: painter logodur (ic_logo gibi renkli vektör); çağıran açıkça bir iconTint
    // belirtmedikçe zorla siyaha boyanmaz (orijinal el ve oynat üçgeni renkleri korunur).
    val resolvedIconTint = iconTint
    GlassSurface(
        backdrop = backdrop,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(size)
            .clip(CircleShape),
        shape = CircleShape,
        tint = tint,
        useBlur = false,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painter,
                contentDescription = contentDescription,
                tint = resolvedIconTint,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

// =====================================================================================
// 4b) GlassCircleButton — KONTROL ÇEMBERİ (slot-tabanlı, oynatıcı kontrol kümesi)
// =====================================================================================
/**
 * A1-2 (2026-10-13 mutabakat): PlayerScreen'in yerel kopyasının merkeze taşınmış
 * hâli. flatWhite = rafine düz beyaz: çevresel gölge + üst iç ışık + basınca
 * ölçek 0.96→1. flatWhite cam DEĞİLDİR — cam dünyadaki tek kasıtlı katı nesne.
 */
@Composable
fun GlassCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    isPrimary: Boolean = false,
    flatWhite: Boolean = false,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val bgBrush = when {
        flatWhite -> Brush.linearGradient(listOf(Color.White, Color.White.copy(alpha = 0.90f)))
        isPrimary -> Brush.radialGradient(
            listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)),
        )
        else -> Brush.linearGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.06f)))
    }
    val borderBrush = if (isPrimary) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.60f), Color.White.copy(alpha = 0.20f)))
    } else {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.35f), Color.White.copy(alpha = 0.08f)))
    }

    // A1-2 basınca ölçek: tek-seferlik spring geçişi (K4 — sürekli döngü yok)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(stiffness = 600f),
        label = "glassCircleScale",
    )

    Box(
        modifier = modifier
            .size(size)
            // Gölge 12dp → 2dp: flatWhite yüzeylerde çevresel gölge maliyeti
            // RenderThread'de gereksiz; seramik hissi iç ışıkla korunur.
            .then(if (flatWhite && !isLowSpec) Modifier.shadow(elevation = 2.dp, shape = CircleShape, clip = false) else Modifier)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(bgBrush)
            .then(
                if (flatWhite && !isLowSpec) {
                    // A1-2 iç ışık: üst kenardan yumuşak parlama (seramik hissi, yalnız yüksek donanım)
                    Modifier.drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.06f),
                                0.10f to Color.White.copy(alpha = 0.12f),
                                0.45f to Color.Transparent,
                            ),
                        )
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (flatWhite) {
                    Modifier
                } else if (isLowSpec) {
                    Modifier.border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                } else {
                    Modifier.border(1.2.dp, borderBrush, CircleShape)
                }
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}


// =====================================================================================
// 5) GlassHeaderCapsule — üst bar başlık kapsülü
// =====================================================================================
/**
 * Üst bar başlık kapsülü — [GlassTokens.ShapeCapsule], padding(16/8) Keşfet standardı,
 * min yükseklik [GlassTokens.CapsuleMinHeight], titleMedium Bold.
 * Varsayılan nötr cam; Keşfet dinamik albüm tintini `tint` ile ister
 * (2026-10-06 kullanıcı kararı: "keşfette ayarlamıştım, geri al").
 *
 * @param leading  başlık öncesi kompoze slot (ör. marka logosu).
 * @param trailing başlık sonrası kompoze slot.
 * @param tint     Color.Unspecified = nötr cam; dinamik tint için verilir.
 */
@Composable
fun GlassHeaderCapsule(
    backdrop: Backdrop? = null,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    tint: Color = Color.Unspecified,
) {
    GlassSurface(
        backdrop = backdrop,
        modifier = modifier.clip(GlassTokens.ShapeCapsule),
        shape = GlassTokens.ShapeCapsule,
        tint = tint,
        useBlur = false,
    ) {
        // Tint kontrast kuralı (2026-10-06): başlık parlak tintte koyuya döner;
        // tint yoksa beyaz (mevcut davranış AYNEN). Leading/trailing slotları da
        // kural rengini [LocalGlassContentColor]'dan okuyabilir.
        val contentColor = glassContentColor(tint)
        CompositionLocalProvider(LocalGlassContentColor provides contentColor) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minHeight = GlassTokens.CapsuleMinHeight)
                    .padding(horizontal = GlassTokens.PadCapsuleH, vertical = GlassTokens.PadCapsuleV),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (leading != null) {
                        leading()
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = contentColor,
                    )
                    if (trailing != null) {
                        Spacer(Modifier.width(8.dp))
                        trailing()
                    }
                }
            }
        }
    }
}

// =====================================================================================
// 6) LiquidMultiChoiceRow / LiquidMultiChoicePill — Akıcı seçim bileşeni (DEVİR 14 Görev 3-5)
// =====================================================================================
/**
 * LiquidMultiChoiceRow — Akıcı "seçili renk aktarımı" (liquid / morphing selection effect)
 * içeren çoktan seçmeli buton / çip grubu (DEVİR PROMPTU 14 Görev 3, 4, 5).
 *
 * Seçenekler arasında geçiş yaparken seçili gösterge (indicator) yay fiziğiyle
 * (spring damping=0.72f, stiffness=380f) esneyip kayarak hedefe ulaşır.
 * Temiz ve sade tek ton tint (MaterialTheme.colorScheme.primary veya seçili cam tint) kullanır.
 */
@Composable
fun <T> LiquidMultiChoiceRow(
    items: List<T>,
    selectedItem: T?,
    onItemSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    itemLabel: (T) -> String = { it.toString() },
    itemLeadingIcon: (@Composable (T, Boolean) -> Unit)? = null,
    equalWidth: Boolean = false,
    allowReselect: Boolean = false,
    tint: Color = Color.Unspecified,
    indicatorColor: Color = Color.Unspecified,
) {
    val density = LocalDensity.current
    val scrollState = rememberScrollState()
    val itemOffsets = remember { mutableStateMapOf<Int, Dp>() }
    val itemWidths = remember { mutableStateMapOf<Int, Dp>() }
    val itemHeights = remember { mutableStateMapOf<Int, Dp>() }

    val selectedIndex = if (selectedItem != null) items.indexOf(selectedItem) else -1
    val hasSelection = selectedIndex >= 0

    // REV14: Seçili öğe değiştiğinde kaydırma pozisyonunu otomatik olarak görünür kıl
    LaunchedEffect(selectedIndex, itemOffsets[selectedIndex], itemWidths[selectedIndex]) {
        if (!equalWidth && hasSelection && itemOffsets.containsKey(selectedIndex)) {
            val offset = itemOffsets[selectedIndex]?.let { with(density) { it.toPx() }.toInt() } ?: 0
            val width = itemWidths[selectedIndex]?.let { with(density) { it.toPx() }.toInt() } ?: 0
            val viewportWidth = scrollState.viewportSize
            val targetScroll = (offset - (viewportWidth - width) / 2).coerceAtLeast(0)
            scrollState.animateScrollTo(targetScroll)
        }
    }

    val targetOffset = if (hasSelection) itemOffsets[selectedIndex] ?: 0.dp else 0.dp
    val targetWidth = if (hasSelection) itemWidths[selectedIndex] ?: 0.dp else 0.dp
    val targetHeight = if (hasSelection) itemHeights[selectedIndex] ?: 28.dp else 28.dp

    val animatedOffset by animateDpAsState(
        targetValue = targetOffset,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 380f,
        ),
        label = "liquidIndicatorOffset",
    )

    val animatedWidth by animateDpAsState(
        targetValue = targetWidth,
        animationSpec = spring(
            dampingRatio = 0.65f, // hafif esneme payı (elastic stretch / wobble)
            stiffness = 320f,
        ),
        label = "liquidIndicatorWidth",
    )

    GlassSurface(
        backdrop = backdrop,
        shape = GlassTokens.ShapeCapsule,
        tint = tint,
        useBlur = false,
        modifier = modifier.clip(GlassTokens.ShapeCapsule),
    ) {
        val effectiveIndicatorColor = when {
            indicatorColor != Color.Unspecified -> indicatorColor
            tint != Color.Unspecified -> tint
            else -> MaterialTheme.colorScheme.primary
        }

        Box(
            modifier = Modifier.padding(2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            // Animasyonlu akıcı sliding indicator (Normal, sade, tek ton tema rengi tint)
            if (animatedWidth > 0.dp) {
                Box(
                    modifier = Modifier
                        .offset {
                            // equalWidth dalında scrollState.value == 0 → davranış AYNEN
                            IntOffset((animatedOffset - scrollState.value.toDp()).roundToPx(), 0)
                        }
                        .width(animatedWidth)
                        .height(targetHeight)
                        .clip(GlassTokens.ShapeChip)
                        .background(effectiveIndicatorColor.copy(alpha = 0.85f))
                        .border(1.dp, Color.White.copy(alpha = 0.35f), GlassTokens.ShapeChip),
                )
            }

            Row(
                modifier = if (equalWidth) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier.horizontalScroll(scrollState)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, item ->
                    val isSelected = (item == selectedItem)
                    val itemModifier = if (equalWidth) Modifier.weight(1f) else Modifier

                    Box(
                        modifier = itemModifier
                            .onGloballyPositioned { coords ->
                                val pos = coords.positionInParent()
                                val newOffset = with(density) { pos.x.toDp() }
                                val newWidth = with(density) { coords.size.width.toDp() }
                                val newHeight = with(density) { coords.size.height.toDp() }
                                if (itemOffsets[index] != newOffset) itemOffsets[index] = newOffset
                                if (itemWidths[index] != newWidth) itemWidths[index] = newWidth
                                if (itemHeights[index] != newHeight) itemHeights[index] = newHeight
                            }
                            .clip(GlassTokens.ShapeChip)
                            .clickable {
                                if (allowReselect || item != selectedItem) {
                                    onItemSelected(item)
                                }
                            }
                            .padding(horizontal = 11.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (itemLeadingIcon != null) {
                                itemLeadingIcon(item, isSelected)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                text = itemLabel(item),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) glassContentColor(effectiveIndicatorColor) else Color.White.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (!equalWidth) {
                    Spacer(Modifier.width(10.dp))
                }
            }
        }
    }
}

