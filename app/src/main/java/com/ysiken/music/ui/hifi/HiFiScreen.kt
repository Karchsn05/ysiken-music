package com.ysiken.music.ui.hifi

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.statusBarsPadding
import com.ysiken.music.ui.components.AppBrandLogo
import com.ysiken.music.ui.components.GlassCard
import com.ysiken.music.ui.components.keyedSongRows
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.GlassSurface
import com.ysiken.music.ui.components.GlassTokens
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ysiken.music.R
import com.ysiken.music.core.common.formatBytes
import com.ysiken.music.core.common.formatDuration
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.HiFiResultItem
import com.ysiken.music.domain.model.HiFiTrack
import com.ysiken.music.ui.components.EmptyState

/**
 * Hi-Fi ekranı: Archive.org ve VKontakte
 * gibi yüksek kaliteli / kayıpsız kaynaklardan arama ve indirme imkanı sunar.
 *
 * 2026-10-03: SABİT ÜST BAR — başlık/arama/filtreler tepede sabit cam; içerik
 * camın altından akar. Filtreleri aç-kapa cam butonu eklendi. "Arama yapın"
 * placeholder'ı SİLİNDİ. İndirilen dosyalar için aktif/pasif anahtarı ve
 * dışa aktarma dosya sheet'inde.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiFiScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
        // glassTint bilinçli KULLANILMIYOR: Hi-Fi yüzeyleri nötr cam (kullanıcı kararı —
    // dinamik tint bu ekranda asla yok); MainActivity named-arg uyumu için parametre kalır.
    glassTint: Color = Color.Unspecified,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    viewModel: HiFiViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val tasks by viewModel.downloadTasks.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // Arama sonuçları yeni aramada boşalabilir: satırlar anahtar taşıyan
    // modelle beslenir, key lambda'sı `state.results[it]` OKUMAZ.
    val keyedResults = keyedSongRows(state.results.distinctBy { it.id }) { it.id }
    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val density = LocalDensity.current

    var filtersVisible by remember { mutableStateOf(false) }

    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        // ---------- İÇERİK (cam başlığın altından kesintisiz akar) ----------
        Box(Modifier.fillMaxSize()) {
            when {
                // VKontakte giriş uyarısı
                state.selectedSource == HiFiSource.VK && !settings.vkConnected -> {
                    Box(Modifier.fillMaxSize().padding(top = headerSpacing)) {
                        UnconnectedAccountCard(
                            title = "VKontakte Girişi Şart",
                            // P3-6 (REV9): siz-ton → sen-ton.
                            description = "MP3 ve FLAC aramaları yapabilmek için Ayarlar ekranından VK hesabını bağla.",
                            onOpenSettings = onOpenSettings,
                        )
                    }
                }
                // Arama veya sonuç listesi
                else -> {
                    when {
                        state.searching -> Box(
                            Modifier.fillMaxSize().padding(top = headerSpacing),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            CircularProgressIndicator(Modifier.padding(top = 40.dp))
                        }
                        // Sonuç varken hata tam ekranı devralmasın: konteyner parça hatası
                        // gibi satır-içi hatalar sonuçların ÜZERİNDE bant olarak gösterilir
                        // (aşağıdaki banner). Tam ekran hata yalnız sonuç yokken.
                        state.error != null && state.results.isEmpty() -> Box(
                            Modifier.fillMaxSize().padding(top = headerSpacing + 24.dp, start = 24.dp, end = 24.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    state.error.orEmpty(),
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                                Button(onClick = viewModel::search) {
                                    Text("Yeniden Dene")
                                }
                            }
                        }
                        state.results.isEmpty() -> {
                            if (state.searched) {
                                // Arama tamamlandı ama 0 sonuç: boş durum + kaynak-spesifik
                                // soluk ipucu (M raporu: boş-durum dili tekilleştirildi).
                                Box(Modifier.fillMaxSize().padding(top = headerSpacing)) {
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 24.dp),
                                    ) {
                                        EmptyState(
                                            "Sonuç bulunamadı — farklı bir anahtar kelime ya da kalite filtresi dene.",
                                        )
                                        state.emptyHint?.let { hint ->
                                            Spacer(Modifier.height(8.dp))
                                            Text(
                                                hint,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White.copy(alpha = 0.5f),
                                            )
                                        }
                                    }
                                }
                            }
                            // Arama yapılmadan önce bilinçli boş (kullanıcı kararı 2026-10-03).
                        }
                        else -> LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = headerSpacing, bottom = GlassTokens.BottomListPad),
                        ) {
                            if (state.error != null) {
                                item(key = "hifi_error_banner") {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp)
                                            .clip(GlassTokens.ShapeCard)
                                            .background(MaterialTheme.colorScheme.error.copy(alpha = 0.16f))
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Filled.Warning,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            state.error.orEmpty(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(
                                            onClick = viewModel::dismissError,
                                            modifier = Modifier.size(24.dp),
                                        ) {
                                            Icon(
                                                Icons.Filled.Close,
                                                contentDescription = "Kapat",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            items(
                                items = keyedResults,
                                key = { it.key },
                                contentType = { "hifi_result_card" },
                            ) { row ->
                                val item = row.item
                                // Sonuç kutusu: GlassCard(static=true) — camsız statik kutucuk
                                // (White@RowBgAlpha 0.05 + BorderAlpha 0.30 kenarlık, ShapeCard 14dp,
                                // iç padding 14/12). Kitaplık/Keşfet satırlarıyla tek dil;
                                // eski el yapımı White@0.04 + 12dp dış boşluk buna eşlendi.
                                GlassCard(
                                    backdrop = backdrop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
                                    static = true,
                                ) {
                                    if (item.isContainer) {
                                        ContainerResultItemView(
                                            item = item,
                                            expanded = state.expandedIdentifier == item.id,
                                            loadingTracks = state.loadingTracks,
                                            downloadTasks = tasks,
                                            downloadedIds = state.downloadedIds,
                                            onToggle = { viewModel.toggleContainer(item) },
                                            onDownload = viewModel::download,
                                        )
                                    } else {
                                        DirectTrackItemView(
                                            item = item,
                                            downloadTasks = tasks,
                                            downloadedIds = state.downloadedIds,
                                            onDownload = {
                                                item.directTrack?.let { viewModel.download(it) }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ---------- SABİT CAM ÜST BAR ----------
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(bottom = 6.dp),
        ) {
            // 1. Başlık: geri çemberi + cam "Hi-Fi" kapsülü + filtre & dosya butonları
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassCircleButton(
                    backdrop = backdrop,
                    onClick = onBack,
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Geri",
                    tint = glassTint, // üst bar tintli (kullanıcı kararı 2026-10-06)
                )
                Spacer(Modifier.width(10.dp))
                // "Hi-Fi" kapsülü: GlassHeaderCapsule — ShapeCapsule + 16/8 Keşfet standardı
                // (eski 16/10 el yapımı padding → token).
                GlassHeaderCapsule(
                    backdrop = backdrop,
                    title = "HD Ses",
                    tint = glassTint,
                )
                Spacer(Modifier.weight(1f))
                // Filtreleri Göster / Gizle — GlassCircleButton nötr cam; seçiliyken
                // primary@0.35 tema aksanı üst katmanla gösterilir (bu albüm tinti değil,
                // kullanıcı kararıyla kalır; GlassCircleButton tint parametresi almaz,
                // katman pointer-input'suz olduğundan tıklamalar çembere geçer).
                // Kaplama aniden belirmesin: alfa tween(200) ile yumuşar.
                val filterOverlayAlpha by animateFloatAsState(
                    targetValue = if (filtersVisible) 1f else 0f,
                    animationSpec = tween(200),
                    label = "hifiFilterOverlay",
                )
                Box {
                    GlassCircleButton(
                        backdrop = backdrop,
                        onClick = { filtersVisible = !filtersVisible },
                        icon = Icons.Filled.Tune,
                        contentDescription = if (filtersVisible) "Filtreleri Gizle" else "Filtreleri Göster",
                        tint = glassTint,
                    )
                    Box(
                        Modifier
                            .matchParentSize()
                            .clip(CircleShape)
                            .background(
                                MaterialTheme.colorScheme.primary.copy(
                                    alpha = 0.35f * filterOverlayAlpha,
                                ),
                            ),
                    )
                }
            }

            // 2. Tam genişlik cam arama çubuğu (ayrı "Ara" butonu YOK —
            // sol ikon veya klavye arar). Arama barı üst bar parçası olduğundan
            // TİNTLİ (kullanıcı kararı 2026-10-06, diğer üst bar öğeleriyle tek dil);
            // ShapeCapsule token'ı + 16/8 kapsül içi padding (SearchScreen ile tek dil).
            GlassSurface(
                backdrop = backdrop,
                shape = GlassTokens.ShapeCapsule,
                useBlur = false,
                tint = glassTint, // üst bar tintli (kullanıcı kararı 2026-10-06)
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = GlassTokens.PadCapsuleH, vertical = GlassTokens.PadCapsuleV),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = "Ara",
                        tint = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier
                            .size(18.dp)
                            .clickable {
                                keyboardController?.hide()
                                viewModel.search()
                            },
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f)) {
                        if (state.query.isEmpty()) {
                            Text(
                                "${state.selectedSource.displayName} içinde ara…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.45f),
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = state.query,
                            onValueChange = viewModel::onQueryChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                            ),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                                onSearch = {
                                    keyboardController?.hide()
                                    viewModel.search()
                                },
                            ),
                        )
                    }
                    if (state.query.isNotEmpty()) {
                        IconButton(
                            onClick = { viewModel.onQueryChange("") },
                            modifier = Modifier.size(22.dp),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Temizle",
                                tint = Color.White.copy(alpha = 0.7f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // 3. Filtre çipleri — açılıp kapanabilir (cam Tune butonuyla).
            // Süreler SearchScreen uyarı kartı deseniyle aynı (tween 200/150).
            AnimatedVisibility(
                visible = filtersVisible,
                enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(150)),
            ) {
                Column {
                    val availableSources = remember { HiFiSource.entries }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = GlassTokens.PadScreenH, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = availableSources.size,
                            key = { availableSources[it].name },
                            contentType = { "hifi_source_pill" },
                        ) { index ->
                            val source = availableSources[index]
                            val selected = state.selectedSource == source
                            // GlassPill(selected=): Arama ekranı filtre çipleriyle TEK dil.
                            // Görev C (2026-10-06): çipler glassTint alır (kullanıcı:
                            // "hifi filtrelerini tint yapmayı unutmuşsun") — içerik
                            // rengi kontrast kuralından (glassContentColor, kural 33).
                            GlassPill(
                                backdrop = backdrop,
                                selected = selected,
                                tint = glassTint,
                                onClick = { viewModel.selectSource(source) },
                            ) {
                                Text(
                                    source.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = com.ysiken.music.ui.components.LocalGlassContentColor.current
                                        .copy(alpha = if (selected) 1f else 0.7f),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = GlassTokens.PadScreenH, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = AudioFormatFilter.entries.size,
                            key = { AudioFormatFilter.entries[it].name },
                            contentType = { "hifi_format_pill" },
                        ) { index ->
                            val format = AudioFormatFilter.entries[index]
                            val selected = state.selectedFormat == format
                            GlassPill(
                                backdrop = backdrop,
                                selected = selected,
                                tint = glassTint,
                                onClick = { viewModel.selectFormat(format) },
                            ) {
                                Text(
                                    format.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = com.ysiken.music.ui.components.LocalGlassContentColor.current
                                        .copy(alpha = if (selected) 1f else 0.7f),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
/** Kaynak bağlı değilken gösterilen açıklama kartı. */
@Composable
private fun UnconnectedAccountCard(
    title: String,
    description: String,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Filled.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Button(onClick = onOpenSettings) { Text("Ayarları Aç") }
    }
}

/** Kalite rozeti çipi (FLAC/MP3/WAV). */
@Composable
private fun QualityBadge(badge: String) {
    Text(
        badge.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Track indirme durumu: ilerleyen/indirilmiş/indirilebilir rozet. */
@Composable
private fun TrackDownloadBadge(
    taskId: String,
    downloadTasks: List<com.ysiken.music.domain.model.DownloadTask>,
    downloadedIds: Set<String>,
    onDownload: () -> Unit,
) {
    val task = downloadTasks.firstOrNull { it.videoId == taskId }
    // ═══ REV11 Görev E (2026-10-07) — İkon birliği + hizalama: İndir/İndirildi
    // marka ailesinden (ic_brand_download / ic_brand_downloaded, gradyanlı,
    // tint = Unspecified — SongItem/OptionsSheet ile aynı dil); üç durum da
    // 48dp slotta merkezde hizalanır (eski "İndirildi" çıplak Icon → sağa kayık).
    when {
        downloadedIds.contains(taskId) || task?.status == DownloadStatus.COMPLETED -> Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_brand_downloaded),
                contentDescription = "İndirildi",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
        task != null && (task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED) -> Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(
                progress = { (task?.progress ?: 0) / 100f },
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        else -> IconButton(onClick = onDownload) {
            Icon(
                painter = painterResource(R.drawable.ic_brand_download),
                contentDescription = "İndir",
                tint = Color.White.copy(alpha = 0.75f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** Konteyner sonuç (albüm/arsiv): satır; genişleyince parçalar + tek-tek indirme. */
@Composable
private fun ContainerResultItemView(
    item: HiFiResultItem,
    expanded: Boolean,
    loadingTracks: Boolean,
    downloadTasks: List<com.ysiken.music.domain.model.DownloadTask>,
    downloadedIds: Set<String>,
    onToggle: () -> Unit,
    onDownload: (com.ysiken.music.domain.model.HiFiTrack) -> Unit,
) {
    // İç padding GlassCard contentPadding'inden (14/12) gelir — burada tekrar edilmez.
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            QualityBadge(item.qualityBadge.ifBlank { "ARSIV" })
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "Kapat" else "Aç",
                tint = Color.White.copy(alpha = 0.6f),
            )
        }

        // Açılır/kapanır geçiş animasyonu — arama çipleriyle aynı süreler (tween 200/150).
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(150)),
        ) {
            Column {
                if (loadingTracks && item.tracks.isEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) { CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp) }
                }
                item.tracks.forEach { track ->
                    val task = downloadTasks.firstOrNull { it.videoId == track.id }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = GlassTokens.PadRowH, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(track.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val info = buildString {
                                append(track.artist.ifBlank { track.sourceDetails })
                                if (track.durationSec > 0) append(" • ${formatDuration(track.durationSec)}")
                                if (track.sizeBytes > 0) append(" • ${formatBytes(track.sizeBytes)}")
                            }
                            Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        TrackDownloadBadge(
                            taskId = track.id,
                            downloadTasks = downloadTasks,
                            downloadedIds = downloadedIds,
                            onDownload = { onDownload(track) },
                        )
                    }
                }
            }
        }
    }
}

/** Doğrudan track sonucu: rozet + başlık + indirme rozeti. */
@Composable
private fun DirectTrackItemView(
    item: HiFiResultItem,
    downloadTasks: List<com.ysiken.music.domain.model.DownloadTask>,
    downloadedIds: Set<String>,
    onDownload: () -> Unit,
) {
    val track = item.directTrack
    val taskId = track?.id ?: item.id
    // İç padding GlassCard contentPadding'inden (14/12) gelir — burada tekrar edilmez.
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QualityBadge(item.qualityBadge)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val info = buildString {
                append(track?.artist?.ifBlank { item.subtitle } ?: item.subtitle)
                val dur = track?.durationSec ?: 0
                if (dur > 0) append(" • ${formatDuration(dur)}")
                val size = track?.sizeBytes ?: 0
                if (size > 0) append(" • ${formatBytes(size)}")
            }
            Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        TrackDownloadBadge(
            taskId = taskId,
            downloadTasks = downloadTasks,
            downloadedIds = downloadedIds,
            onDownload = onDownload,
        )
    }
}
