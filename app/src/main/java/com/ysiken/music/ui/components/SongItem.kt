// FIX-4/5.2: isLowSpecDevice statik remember yerine gozlemlenebilir tier state
package com.ysiken.music.ui.components
import androidx.compose.ui.res.stringResource
import com.ysiken.music.R

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.ysiken.music.core.common.formatDuration
import com.ysiken.music.domain.model.Song

private val ThumbPlaceholderBg = Color(0xFF1E1E1E)
private val SelectionOverlayScrim = Color(0x59000000) // Black @ 35% alpha — zero-allocation constant
private val SongItemThumbnailShape = RoundedCornerShape(8.dp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongItem(
    song: Song,
    isDownloaded: Boolean,
    isDownloading: Boolean,
    downloadProgress: Int,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onOptions: () -> Unit,
    modifier: Modifier = Modifier,
    // ═══ REV10 Görev C — ortak toplu-seçim kancası (C raporu §3.1, K1/K8) ═══
    // Default'lar KAPALI olduğundan mevcut 5 çağrı noktası (PlaylistDetail /
    // Library SpecialListView / Browse / Search / Home) hiçbir davranış
    // değişikliği yaşamaz — yalnız seçim bağlayan ekranlar parametre verir.
    // K1: seçime giriş jesti UZUN-BAS (satırlarda boşta; onToggleSelect null
    // olduğunda uzun-bas hiçbir şey yapmaz — combinedClickable nullable load).
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: (() -> Unit)? = null,
    // ═══ REV11 Görev A — satır-altı dinlenme sayısı (yalnız arama ekranı verir) ═══
    // "1,9 Mr kez dinlendi" biçimli hazır metin; null/boş → hiç render edilmez.
    // Diğer çağrı noktaları (PlaylistDetail / Library / Browse / Home) parametre
    // vermediği için default null ile hiçbir görsel değişim yaşamaz (ADDİTİF).
    viewCountText: String? = null,
) {
    val isOffline = LocalOfflineMode.current
    val isPlayableOffline = isDownloaded || (isOffline && LocalPlayableOfflineIds.current.contains(song.videoId))
    val isDimmed = isOffline && !isPlayableOffline

    val baseModifier = modifier
        .fillMaxWidth()
        .height(68.dp)
        // Kimlik (alpha=1) katmanı açmıyoruz: her satır için ekstra RenderNode
        // oluşturmak zayıf GPU'da kaydırma sırasında ölçülebilir maliyet.
        .then(
            if (isDimmed) {
                Modifier.graphicsLayer { alpha = 0.38f }
            } else {
                Modifier
            },
        )

    var lastRowClickTime by remember { mutableLongStateOf(0L) }
    val debouncedClick: () -> Unit = remember(onClick) {
        {
            val now = SystemClock.uptimeMillis()
            if (now - lastRowClickTime >= 350L) {
                lastRowClickTime = now
                onClick()
            }
        }
    }

    val combinedClickHandler: () -> Unit = remember(selectionMode, onToggleSelect, debouncedClick) {
        {
            if (selectionMode) {
                onToggleSelect?.invoke()
                Unit
            } else {
                debouncedClick()
            }
        }
    }

    val rowModifier = if (onToggleSelect != null) {
        baseModifier
            .combinedClickable(
                onClick = combinedClickHandler,
                onLongClick = onToggleSelect,
            )
            .padding(horizontal = 16.dp, vertical = 6.dp)
    } else {
        baseModifier
            .clickable(onClick = debouncedClick)
            .padding(horizontal = 16.dp, vertical = 6.dp)
    }

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val context = LocalContext.current
        val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
        val localArtPath = song.localThumbPath ?: song.localCoverPath
        val hasThumb = !localArtPath.isNullOrBlank() || song.thumbnail.isNotBlank() || (song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:"))
        val imageRequest = remember(song.videoId, localArtPath, song.thumbnail, isLowSpec) {
            val modelData: Any = when {
                !localArtPath.isNullOrBlank() -> localArtPath
                song.thumbnail.isNotBlank() -> com.ysiken.music.core.network.parser.lowResThumbnail(song.thumbnail)
                song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:") -> "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg"
                else -> ""
            }
            // B1 — düşük segmentte 100px decode (50dp kutu için yeterli): heap/GPU kazancı
            val thumbPx = if (isLowSpec) 100 else 150
            ImageRequest.Builder(context)
                .data(modelData)
                .size(thumbPx, thumbPx)
                .bitmapConfig(if (com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps) android.graphics.Bitmap.Config.HARDWARE else android.graphics.Bitmap.Config.RGB_565)
                .allowHardware(com.ysiken.music.core.util.DevicePerformanceManager.canUseHardwareBitmaps)
                .crossfade(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }

        val primaryColor = MaterialTheme.colorScheme.primary
        val fallbackIconTint = remember(primaryColor) { primaryColor.copy(alpha = 0.75f) }

        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(SongItemThumbnailShape),
            contentAlignment = Alignment.Center,
        ) {
            // Kapak görseli varsa marka logosu + gradyan fallback'i hiç çizme:
            // görselin altında kalan bu vektör/gradyan katmanı her satırda
            // GPU overdraw ve BoxWithConstraints subcomposition maliyeti üretiyordu.
            if (!hasThumb) {
                com.ysiken.music.ui.cover.SongCover(
                    title = song.title,
                    artist = song.artist,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 8.dp,
                )
            }
            if (hasThumb) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // ═══ REV10 C — seçim modunda kapak üzerine daire-checkbox ═══
            // GlassPill.selected dili (GlassKit.kt): seçili → dolu primary + Check;
            // değil → White@0.25 halka (EmptyState halka deseniyle uyumlu). Kapak
            // karartması thumbnail üstünde halkayı okunur kılar (YTM checkbox dili).
            if (selectionMode) {
                Box(Modifier.fillMaxSize().background(SelectionOverlayScrim))
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .then(
                            if (isSelected) {
                                Modifier.background(primaryColor)
                            } else {
                                Modifier
                                    .background(SelectionOverlayScrim)
                                    .border(1.dp, GlassColors.White25, CircleShape)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = stringResource(R.string.cd_selected),
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            val displayTitle = remember(song.title) {
                song.title.ifBlank { "(Bilinmeyen parça)" }
            }
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val formattedDuration = remember(song.durationSec) {
                if (song.durationSec > 0) formatDuration(song.durationSec) else ""
            }
            val subtitle = remember(song.artist, formattedDuration, song.playCount, viewCountText) {
                buildString {
                    append(song.artist.ifBlank { "Bilinmeyen sanatçı" })
                    if (formattedDuration.isNotEmpty()) append(" • $formattedDuration")
                    if (!viewCountText.isNullOrBlank()) {
                        append(" • $viewCountText")
                    } else if (song.playCount > 0) {
                        append(" • ${com.ysiken.music.core.network.parser.formatPlayCount(song.playCount)} dinlendi")
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isDimmed) {
                    Icon(
                        imageVector = Icons.Filled.CloudOff,
                        contentDescription = stringResource(R.string.status_offline_unavailable),
                        tint = GlassColors.White60,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassColors.White60,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        // REV10 C — seçim modunda sağ İndir/İndirildi/3-nokta ikonları GİZLENİR
        // (satır net kalır; aksiyonlar alt şeride taşınır — C raporu §3.1).
        // ═══ REV11 Görev E (2026-10-07) — İKON BİRLİĞİ + HİZALAMA DÜZELTMESİ ═══
        // İndir/İndirildi artık 3-nokta menüsündeki MARKA ailesinden (aapt
        // gradyanlı ic_brand_download / ic_brand_downloaded — OptionsSheet
        // 2026-10-03 emsali, tint = Unspecified): jenerik Material
        // DownloadForOffline/DownloadDone karışımı kalktı.
        // KAYIK HİZALAMA KÖK NEDENİ: eski kodda "İndir" 48dp IconButton içinde,
        // "İndirildi" ise çıplak 24dp Icon'tu → İndirildi ikonu sağa kayıyordu
        // (kullanıcı şikayeti). Artık ÜÇ durum da AYNI 48dp slot + merkezde
        // 22dp ikon hizasındadır (IconButton varsayılan 48dp dokunma alanı).
        if (!selectionMode) {
            when {
                isDownloaded -> Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_brand_downloaded),
                        contentDescription = stringResource(R.string.status_downloaded),
                        tint = primaryColor,
                        modifier = Modifier.size(22.dp),
                    )
                }
                isDownloading -> Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        progress = { downloadProgress / 100f },
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = primaryColor,
                    )
                }
                else -> {
                    var lastDownloadClickTime by remember { mutableLongStateOf(0L) }
                    val debouncedDownload = remember(onDownload) {
                        {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastDownloadClickTime >= 350L) {
                                lastDownloadClickTime = now
                                onDownload()
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = remember { ripple(bounded = false, radius = 24.dp) },
                                onClick = debouncedDownload,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_brand_download),
                            contentDescription = "İndir",
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = remember { ripple(bounded = false, radius = 24.dp) },
                        onClick = onOptions,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Seçenekler",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
fun SectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = maxLines,
        overflow = overflow,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val bgBrush = remember(primaryColor) {
        Brush.linearGradient(
            listOf(
                primaryColor.copy(alpha = 0.18f),
                GlassColors.White05,
            ),
        )
    }
    val borderColor = remember(primaryColor) { primaryColor.copy(alpha = 0.25f) }
    val iconTint = remember(primaryColor) { primaryColor.copy(alpha = 0.7f) }

    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(bgBrush)
                .border(1.dp, borderColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.LibraryMusic,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}


