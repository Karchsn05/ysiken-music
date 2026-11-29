package com.ysiken.music.ui.cache
import androidx.compose.ui.res.stringResource
import com.ysiken.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.ysiken.music.core.common.formatBytes
import com.ysiken.music.ui.components.GlassCard
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassConfirmDialog
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassRow
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.theme.LocalAppTheme

/** Önbellek yönetimi (2026-10-05 kutucuk dili): SABİT cam üst bar (geri çemberi +
 *  "Önbellek" kapsülü) — içerik barın altından akar. Kullanım kartı GlassCard
 *  statik kutucuğu; şarkı satırları GlassRow dili (thumb token kırpma). */
@Composable
fun CacheScreen(
    onBack: () -> Unit,
    glassTint: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    viewModel: CacheViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val appTheme = LocalAppTheme.current
    // E6 (REV9/P2-1): "Tümünü Temizle" tek dokunuşla silmez — küçük cam onay
    // penceresi araya girer (LibraryScreen Geçmiş/Listeyi Sil ile aynı desen).
    var confirmClearAll by remember { mutableStateOf(false) }

    // Cam üst bar ölçümü: içerik tam ekran akar, ilk içerik barın HeaderOffset
    // altında başlar (SearchScreen 130-140 / HomeScreen 106-125 overlay deseni).
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    // Ortak gradyan arka plan — diğer ekranlardaki desenle aynı (Theme.kt sözleşmesi)
    Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
        ) {
            item(key = "cache_usage_card", contentType = "header_card") {
                // Kullanım kutucuğu: camsız statik kart (tema kilidi dilinde nötr)
                GlassCard(
                    backdrop = null,
                    static = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Column {
                        Text(
                            "${formatBytes(state.usedBytes)} / ${formatBytes(state.limitBytes)}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = {
                                (state.usedBytes.toFloat() / state.limitBytes.toFloat()).coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Dinlediğin şarkılar burada tutulur; tekrar dinlediğinde internet harcamaz.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "cache_header_row", contentType = "header_row") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.shelf_songs), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { confirmClearAll = true }) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = null)
                        Text(stringResource(R.string.action_clear_all))
                    }
                }
            }

            if (state.entries.isEmpty()) {
                item(key = "cache_empty") {
                    if (state.loaded) {
                        // İlk refresh bitmeden "Önbellek boş" flash yapmasın.
                        Text(
                            "Önbellek boş",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            items(state.entries, key = { it.videoId }, contentType = { "cache_entry" }) { entry ->
                GlassRow(
                    title = entry.title,
                    subtitle = formatBytes(entry.bytes),
                    thumb = {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            com.ysiken.music.ui.cover.SongCover(
                                title = entry.title,
                                artist = "",
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 8.dp,
                            )
                            if (entry.thumbnail.isNotBlank()) {
                                AsyncImage(
                                    model = entry.thumbnail,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    },
                    trailing = {
                        // "Kalıcı Kaydet" (L-rapor §2): cache'ten İndirilenler'e;
                        // yalnız tam önbelleklenmiş, indirilmemiş ve meşgul olmayan kayıtlarda görünür.
                        if (canSaveCacheEntryPermanently(entry)) {
                            IconButton(onClick = { viewModel.savePermanently(entry) }) {
                                Icon(
                                    Icons.Filled.Save,
                                    contentDescription = stringResource(R.string.action_save_permanent),
                                    tint = Color.White.copy(alpha = GlassTokens.IconAlpha),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        IconButton(onClick = { viewModel.clearEntry(entry.videoId) }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.action_clear),
                                tint = Color.White.copy(alpha = GlassTokens.IconAlpha),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                )
            }
        }

        // ---------- SABİT CAM ÜST BAR (overlay — içerik altından akar) ----------
        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(horizontal = GlassTokens.PadScreenH, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassCircleButton(
                backdrop = backdrop,
                onClick = onBack,
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.action_back),
                tint = glassTint, // üst bar tintli (kullanıcı kararı 2026-10-06)
            )
            Spacer(Modifier.width(10.dp))
            GlassHeaderCapsule(backdrop = backdrop, title = stringResource(R.string.title_cache), tint = glassTint)
        }
    }

    // E6 (REV9): onay verilmeden önbellek SİLİNMEZ.
    if (confirmClearAll) {
        GlassConfirmDialog(
            title = stringResource(R.string.dialog_clear_cache_title),
            message = "Önbellekteki tüm şarkılar silinir; tekrar dinlerken yeniden indirilir. Bu işlem geri alınamaz.",
            confirmLabel = "Temizle",
            danger = true,
            onConfirm = { viewModel.clearAll() },
            onDismiss = { confirmClearAll = false },
        )
    }
}
