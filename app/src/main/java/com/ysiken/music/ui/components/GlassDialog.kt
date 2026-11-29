package com.ysiken.music.ui.components
import androidx.compose.ui.res.stringResource
import com.ysiken.music.R

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * REV9 E paketi (P1-5) — özel Compose Dialog'lar için ORTAK CAM KABUK.
 *
 * Çözülen ihlal: uygulamadaki 6 özel pencere (AddToPlaylist, ArtistFollowConflict,
 * CreatePlaylist, VK girişi, İçe Aktar ×4) hiçbir giriş/çıkış
 * animasyonu olmadan açılıyordu — "her açılır/kapanır geçişte animasyon beklenir"
 * kuralı custom Dialog'larda boştu.
 *
 * Davranış:
 *  - AÇILIŞ: fadeIn + scaleIn(0.92 → 1, ~200ms).
 *  - KAPANIŞ: fadeOut (+ hafif scale küçülme, ~150ms). `requestClose` çağrıldığında
 *    pencere ANINDA kapanmaz; çıkış animasyonu oynar, bittiğinde gerçek
 *    `onDismiss` tetiklenir (arama tarafındaki state'i kapatır).
 *  - Boşluğa dokunma / sistem geri tuşu → `requestClose` (animasyonlu).
 *  - Pencere içi dokunuş kapatmaz (AddToPlaylistDialog 2026-10-03 kararının aynısı).
 *
 * Zemin dilini [GlassDialogPanel] verir: koyu cam 0xFF141416 @ 0.94 + beyaz 0.35
 * kenarlık, r20 (AddToPlaylistDialog 2026-10-03 cam dili). İsteyen pencere kendi
 * yüzeyini kullanabilir (ör. CreatePlaylistDialog GlassSurface + glassTint kalır);
 * kabuk yalnız animasyon + merkezlendirme + boşluk-kapatma sağlar.
 */
@Composable
fun GlassDialog(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
    ),
    dismissOnClickOutside: Boolean = true,
    content: @Composable (requestClose: () -> Unit) -> Unit,
) {
    val visibleState = remember { MutableTransitionState(false).apply { targetState = true } }
    var exitPending by remember { mutableStateOf(false) }

    // Animasyonlu kapanış isteği: çıkış geçişi başlar; bitince gerçek onDismiss.
    val requestClose: () -> Unit = {
        if (!exitPending) {
            exitPending = true
            visibleState.targetState = false
        }
    }

    Dialog(
        onDismissRequest = { requestClose() },
        properties = properties,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .then(modifier)
                .then(
                    if (dismissOnClickOutside) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = requestClose,
                        )
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visibleState = visibleState,
                enter = fadeIn(animationSpec = tween(200)) +
                    scaleIn(initialScale = 0.92f, animationSpec = tween(200)),
                exit = fadeOut(animationSpec = tween(150)) +
                    scaleOut(targetScale = 0.95f, animationSpec = tween(150)),
            ) {
                // Pencere içine dokunmak kabuğu KAPATMAZ (tıklama burada yutulur).
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    content(requestClose)
                }
            }
        }
    }

    // Çıkış animasyonu bitti → arama tarafına gerçek kapanışı bildir.
    // (isIdle: currentState == targetState — hedef false'a çekildi ve geçiş
    //  tamamlandıysa pencere görünmez durumdadır.)
    LaunchedEffect(exitPending, visibleState.isIdle, visibleState.targetState) {
        if (exitPending && visibleState.isIdle && !visibleState.targetState) onDismiss()
    }
}

/**
 * Ortak koyu cam pencere zemini (parametreli): 0xFF141416 @ 0.94 + beyaz 0.35
 * kenarlık + r22 — AddToPlaylistDialog dilinin tek doğruluk kaynağı.
 * VK girişi gibi büyük pencereler shape/radyatı parametreyle değiştirebilir.
 * [contentPadding] (varsayılan 20.dp) içteki Column elemanlarına uygulanır; clip, background ve border en dışta çizilir.
 */
@Composable
fun GlassDialogPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    background: Color = Color(0xFF141416).copy(alpha = 0.94f),
    borderColor: Color = Color.White.copy(alpha = 0.28f),
    glassTint: Color = Color.Unspecified,
    contentPadding: PaddingValues = PaddingValues(20.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val resolvedBorder = if (glassTint != Color.Unspecified && glassTint != Color.Transparent) {
        glassTint.copy(alpha = 0.40f)
    } else {
        borderColor
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(background)
            .border(1.dp, resolvedBorder, shape)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * A4-4 (2026-10-13 mutabakat): Cam diyalog kapatma standardı — sağ üst 28dp Close.
 * Tüm cam diyaloglarda (AddToPlaylist, ArtistFollowConflict, CreatePlaylist,
 * İçe Aktar, VK) tek standarttır; requestClose() çağırır.
 */
@Composable
fun GlassDialogCloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.close_btn),
                tint = Color.White.copy(alpha = 0.75f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * A4-4: Başlık + sağ üst 28dp Close standart satırı.
 */
@Composable
fun GlassDialogHeader(
    title: String = "",
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (title.isNotEmpty()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 22.sp,
                ),
                color = Color.White,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        GlassDialogCloseButton(onClick = onClose)
    }
}

/**
 * REV11 Görev E (2026-10-07) — CAM PENCERE METİN ALANI (tek kaynak):
 * AddToPlaylistDialog'un 2026-10-03 kapsül dili (beyaz %8 zemin + beyaz %25
 * 1dp kenarlık + r14 + White placeholder) bileşene bağlandı. M3
 * OutlinedTextField cam zeminde yabancı duruyordu (kullanıcı şikayeti:
 * "mini dialog pencereleri berbat tasarlanmış — içe aktar, yeniden adlandır
 * vb."); artık tüm cam pencereler bu alanı kullanır.
 *
 * [trailing]: alanın sağına opsiyonel aksiyon (ör. AddToPlaylistDialog "Ekle").
 * [onDone]: klavye "Bitti" aksiyonu (ör. Yeni Liste penceresinde oluştur).
 */
@Composable
fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    onDone: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val effectiveActions = if (onDone != null) KeyboardActions(onDone = { onDone() }) else keyboardActions
    Column(modifier = modifier) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = GlassColors.White70,
                modifier = Modifier.padding(bottom = 4.dp, start = 4.dp),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = keyboardOptions,
            keyboardActions = effectiveActions,
            visualTransformation = visualTransformation,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassColors.White08)
                        .border(
                            1.dp,
                            GlassColors.White25,
                            RoundedCornerShape(14.dp),
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                    ) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                placeholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = GlassColors.White45,
                            )
                        }
                        inner()
                    }
                    if (trailing != null) trailing()
                }
            },
        )
    }
}

/**
 * Yıkım tuşları için ortak KÜÇÜK CAM ONAY penceresi (REV9 E6 / P2-1, P2-2):
 * "Tümünü Temizle", "Geçmişi Temizle", "Listeyi Sil" artık tek dokunuşla
 * silmez — kısa başlık + tek cümlelik uyarı + Vazgeç/Onay. `danger = true`
 * onay tuşunu hata rengine boyar (yıkım sinyali).
 */
@Composable
fun GlassConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Vazgeç",
    danger: Boolean = false,
    glassTint: Color = Color.Unspecified,
) {
    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            glassTint = glassTint,
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth(),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 22.sp,
                ),
                color = Color.White,
                modifier = Modifier.fillMaxWidth(),
                softWrap = true,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.72f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                softWrap = true,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassColors.White08)
                        .clickable(onClick = requestClose)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        dismissLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = GlassColors.White85,
                        maxLines = 1,
                    )
                }
                val confirmBg = if (danger) {
                    MaterialTheme.colorScheme.error.copy(alpha = 0.22f)
                } else if (glassTint != Color.Unspecified && glassTint != Color.Transparent) {
                    glassTint.copy(alpha = 0.25f)
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                }
                val confirmBorder = if (danger) {
                    MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
                } else if (glassTint != Color.Unspecified && glassTint != Color.Transparent) {
                    glassTint.copy(alpha = 0.65f)
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                }
                val confirmTextColor = if (danger) {
                    MaterialTheme.colorScheme.error
                } else if (glassTint != Color.Unspecified && glassTint != Color.Transparent) {
                    Color.White
                } else {
                    MaterialTheme.colorScheme.primary
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(confirmBg)
                        .border(1.dp, confirmBorder, RoundedCornerShape(14.dp))
                        .clickable {
                            onConfirm()
                            requestClose()
                        }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    Text(
                        confirmLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = confirmTextColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
