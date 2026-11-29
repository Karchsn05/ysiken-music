package com.ysiken.music.ui.components
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AddToQueue
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.ysiken.music.R
import com.ysiken.music.core.common.ImmutableList
import com.ysiken.music.core.common.toImmutableList
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.domain.model.Song

sealed interface SongOption {
    data object AddToQueue : SongOption
    data object PlayNext : SongOption
    data object AddToPlaylist : SongOption
    data object GoToArtist : SongOption
    data object GoToAlbum : SongOption
    data object Export : SongOption
    data object Download : SongOption
    data object DeleteDownload : SongOption
    data object Share : SongOption
    data object RemoveLiked : SongOption
    data object DislikeSong : SongOption
    data object DislikeArtist : SongOption
    data object JamSuggest : SongOption
    data object JamAddToQueue : SongOption
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsSheet(
    song: Song,
    isDownloaded: Boolean,
    isLiked: Boolean = false,
    // Görev F2: sanatçı takip satırı. null = şarkının artistBrowseId yok →
    // satır GİZLİ; true → "Sanatçıyı Takipten Çıkar", false → "Sanatçıyı Takip Et".
    artistFollowed: Boolean? = null,
    // REV10 F4 — Jam misafir modu: çalma/kuyruk-etkileyen satırlar (Radyo
    // Başlat, Sıraya Ekle) SOLUK gösterilir; tıklanırsa AppViewModel guard'ı
    // dürüst Türkçe uyarıyla cevap verir (satır sessiz-değil).
    guestMode: Boolean = false,
    onDismiss: () -> Unit,
    onAction: (SongOption) -> Unit,
    onToggleLike: () -> Unit = {},
    onToggleArtistFollow: () -> Unit = {},
    onHiFiSearch: () -> Unit = {},
    onJamShare: () -> Unit = {},
    onRadio: () -> Unit = {},
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onRemoveFromQueue: (() -> Unit)? = null,
    canRemoveFromQueue: Boolean = true,
    onOpenEq: (() -> Unit)? = null,
    onOpenSleepTimer: (() -> Unit)? = null,
    onOpenLyricsOffset: (() -> Unit)? = null,
) {
    var liked by remember(song.videoId) { mutableStateOf(isLiked) }
    val sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val sheetMaxHeight = (configuration.screenHeightDp * 0.56f).dp
    ModalBottomSheet(
        sheetState = sheetState,
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF0F0F10).copy(alpha = 0.94f),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = null,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = sheetMaxHeight)
                .padding(bottom = 16.dp)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val context = androidx.compose.ui.platform.LocalContext.current
                val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
                val localArtPath = song.localThumbPath ?: song.localCoverPath
                val hasThumb = !localArtPath.isNullOrBlank() || song.thumbnail.isNotBlank() || (song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:"))
                val thumbModel: Any = remember(localArtPath, song.thumbnail, song.videoId, isLowSpec) {
                    val modelData: Any = when {
                        !localArtPath.isNullOrBlank() -> localArtPath
                        song.thumbnail.isNotBlank() -> com.ysiken.music.core.network.parser.lowResThumbnail(song.thumbnail)
                        song.videoId.isNotBlank() && !song.videoId.startsWith("device-audio:") -> "https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg"
                        else -> ""
                    }
                    coil.request.ImageRequest.Builder(context)
                        .data(modelData)
                        .size(if (isLowSpec) 92 else 138)
                        .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                        .allowHardware(!isLowSpec)
                        .crossfade(false)
                        .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                        .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                        .build()
                }
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!hasThumb) {
                        com.ysiken.music.ui.cover.SongCover(
                            title = song.title,
                            artist = song.artist,
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 10.dp,
                        )
                    }
                    if (hasThumb) {
                        coil.compose.AsyncImage(
                            model = thumbModel,
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    // Kontrast düzeltmesi (2026-10-06): tema rengine bırakma —
                    // başlık net BEYAZ (titleMedium→titleLarge, bir kademe
                    // büyük), sanatçı White @%75. Ellipsis davranışı korundu.
                    Text(
                        text = song.title.ifBlank { "(Bilinmeyen parça)" },
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Text(
                        text = song.artist.ifBlank { "Bilinmeyen sanatçı" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                // Üstte küçük aksiyon tuşları: beğen / indir / paylaş.
                // İndir-İndirildi ikonları düz renk (White @%90 / primary);
                // Beğeni tuşu marka gradyanı (ic_brand_favorite) ile korunur ("beğeni tuşu hariç").
                IconButton(onClick = { liked = !liked; onToggleLike() }) {
                    if (liked) {
                        Icon(
                            painter = painterResource(R.drawable.ic_brand_favorite),
                            contentDescription = stringResource(R.string.action_like),
                            tint = Color.Unspecified,
                            modifier = Modifier.size(22.dp),
                        )
                    } else {
                        Icon(
                            Icons.Filled.FavoriteBorder,
                            contentDescription = stringResource(R.string.action_like),
                            tint = Color.White.copy(alpha = 0.9f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                // Header indirme aksiyonu: indirilmişse silme teklif eder, değilse indirir.
                IconButton(
                    onClick = {
                        if (isDownloaded) {
                            onAction(SongOption.DeleteDownload)
                        } else {
                            onAction(SongOption.Download)
                        }
                    },
                    enabled = true,
                ) {
                    Icon(
                        painter = painterResource(
                            if (isDownloaded) R.drawable.ic_brand_downloaded else R.drawable.ic_brand_download,
                        ),
                        contentDescription = if (isDownloaded) "İndirileni Sil" else "İndir",
                        tint = if (isDownloaded) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(onClick = { onAction(SongOption.Share) }) {
                    Icon(
                        Icons.Filled.Share,
                        contentDescription = stringResource(R.string.action_share),
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (guestMode) {
                // REV10 F4 — misafir bağlamı: soluk satırların nedeni açıkça yazılı.
                Text(
                    "Misafir modundasın — çalma ve kuyruk host'ta yönetilir",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(4.dp))
            }
            Column(
                Modifier
                    .padding(horizontal = 12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(3.dp),
            ) {
                if (onRemoveFromPlaylist != null) {
                    OptionRow(
                        label = "Listeden Çıkar",
                        leadingIcon = Icons.Filled.Delete,
                        iconTint = MaterialTheme.colorScheme.error,
                    ) {
                        onRemoveFromPlaylist()
                        onDismiss()
                    }
                }
                if (onRemoveFromQueue != null) {
                    OptionRow(
                        label = "Kuyruktan Çıkar",
                        dimmed = !canRemoveFromQueue,
                        leadingIcon = Icons.Filled.Delete,
                        iconTint = if (canRemoveFromQueue) MaterialTheme.colorScheme.error else Color.White.copy(alpha = 0.45f),
                    ) {
                        if (canRemoveFromQueue) {
                            onRemoveFromQueue()
                            onDismiss()
                        }
                    }
                }
                if (guestMode) {
                    OptionRow(
                        label = "Host'a Öner (Şimdi Çal)",
                        leadingIcon = Icons.Filled.PlayArrow,
                    ) {
                        onAction(SongOption.JamSuggest)
                    }
                    OptionRow(
                        label = "Jam Kuyruğuna Ekle",
                        leadingIcon = Icons.AutoMirrored.Filled.QueueMusic,
                    ) {
                        onAction(SongOption.JamAddToQueue)
                    }
                } else {
                    OptionRow("Radyoyu Başlat") { onRadio() }
                    OptionRow("HD Ses Versiyonunu Bul") { onHiFiSearch() }
                    OptionRow("Jam ile Paylaş") { onJamShare() }
                    OptionRow("Sıradaki Çal", leadingIcon = Icons.Filled.SkipNext) { onAction(SongOption.PlayNext) }
                    OptionRow("Sıraya Ekle", leadingIcon = Icons.AutoMirrored.Filled.QueueMusic) { onAction(SongOption.AddToQueue) }
                }
                OptionRow("Çalma Listesine Ekle", leadingIcon = Icons.AutoMirrored.Filled.PlaylistAdd) { onAction(SongOption.AddToPlaylist) }
                // Görev F2 / REV13 Görev B: Sanatçıyı takip et tuşu artistBrowseId eksik parçalarda
                // tutarsız yok-olma yerine zarif disabled / fallback görünümü sunar.
                val followLabel = when (artistFollowed) {
                    true -> "Sanatçıyı Takipten Çıkar"
                    false -> "Sanatçıyı Takip Et"
                    null -> "Sanatçıyı Takip Et"
                }
                OptionRow(
                    label = followLabel,
                    dimmed = guestMode || artistFollowed == null,
                ) {
                    if (artistFollowed != null) {
                        onToggleArtistFollow()
                    }
                }
                if (song.artist.isNotBlank() || !song.artistBrowseId.isNullOrBlank()) {
                    OptionRow("Sanatçıya Git") { onAction(SongOption.GoToArtist) }
                }
                if (song.albumId != null) {
                    OptionRow("Albüme Git") { onAction(SongOption.GoToAlbum) }
                }
                if (onOpenSleepTimer != null) {
                    OptionRow("Uyku Zamanlayıcı") {
                        onDismiss()
                        onOpenSleepTimer()
                    }
                }
                if (onOpenEq != null) {
                    OptionRow("Ekolayzer", leadingIcon = Icons.Filled.GraphicEq) {
                        onDismiss()
                        onOpenEq()
                    }
                }
                if (onOpenLyricsOffset != null) {
                    OptionRow("Söz Senkronizasyonu") {
                        onDismiss()
                        onOpenLyricsOffset()
                    }
                }

                if (isDownloaded) {
                    OptionRow("Cihaz Hafızasına Aktar") { onAction(SongOption.Export) }
                    OptionRow(
                        "İndirileni Sil",
                        leadingIcon = Icons.Filled.Delete,
                        iconTint = MaterialTheme.colorScheme.error,
                    ) { onAction(SongOption.DeleteDownload) }
                }
                OptionRow("Bu Şarkıyı Önerme", leadingIcon = Icons.Filled.Close) { onAction(SongOption.DislikeSong) }
                if (song.artist.isNotBlank()) {
                    OptionRow("Bu Sanatçıyı Önerme", leadingIcon = Icons.Filled.Close) { onAction(SongOption.DislikeArtist) }
                }
            }
        }
    }

}

/** Cam seçenek satırı (A4-3 minimal ikonlama): YALNIZ yıkıcı + 2 ana eylem ikonlu,
 *  zemin ŞEFFAF (sheet camı görünür), yuvarlak köşeli. */
@Composable
private fun OptionRow(
    label: String,
    dimmed: Boolean = false,
    leadingIcon: ImageVector? = null,
    iconTint: Color = Color.White.copy(alpha = 0.75f),
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            // REV10 F4 — misafirde çalma/kuyruk satırları soluk (hâlâ tıklanır:
            // guard dürüst uyarıyla cevap verir, sessiz-no-op değil).
            color = Color.White.copy(alpha = if (dimmed) 0.45f else 1f),
        )
    }
}

/** Çalma listesine ekle penceresi (2026-10-03 cam redesign): başlıksız, ekranı
 *  ortalayan cam pencere; yuvarlak köşeli metin kutusu + altında kaydırılabilir
 *  mevcut listeler. Kapat butonu YOK — boşluğa tıklama / geri jest kapatır.
 *  REV9/P1-5: pencere artık ORTAK GlassDialog kabuğunda — fadeIn+scaleIn(0.92→1)
 *  açılış, fade çıkış; cam zemin GlassDialogPanel'e taşındı (aynı dil).
 *  REV10 C (K9) — ÇOKLU varyant: OptionsSheet TEKİL kalır (K9); seçim modundan
 *  gelen çağrılar multiCount != null + multi callback'lerle AYNI gövdeyi
 *  kullanır (UI birebir ortak; tekil çağıranlarda hiçbir davranış değişmez). */
@Composable
fun AddToPlaylistDialog(
    playlists: ImmutableList<PlaylistEntity>,
    onDismiss: () -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onSelect: (PlaylistEntity) -> Unit,
    // REV10 C (K9) — null = TEKİL mod (eski davranış); n ≥ 0 verildiyse ÇOKLU
    // mod: Ekle/liste-satırı dokunuşları multi callback'leri çağırır.
    multiCount: Int? = null,
    onCreateAndAddMulti: ((String) -> Unit)? = null,
    onSelectMulti: ((PlaylistEntity) -> Unit)? = null,
) {
    var newName by remember { mutableStateOf("") }
    val isMulti = multiCount != null

    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                .heightIn(max = 500.dp),
        ) {
            // ═══ A4-4 KAPATMA STANDARDI (2026-10-13 mutabakat) ═══
            GlassDialogHeader(
                title = if (isMulti) "$multiCount şarkı için seç" else "Çalma Listesine Ekle",
                onClose = requestClose,
            )
            Spacer(Modifier.height(14.dp))
            // Yuvarlak köşeli cam metin kutusu: yeni liste adı
            // (REV11 E: ORTAK GlassTextField — kapsül dili tek kaynağa bağlandı)
            GlassTextField(
                value = newName,
                onValueChange = { newName = it },
                placeholder = stringResource(R.string.hint_new_playlist_name),
                modifier = Modifier.fillMaxWidth(),
                trailing = {
                    if (newName.isNotBlank()) {
                        TextButton(onClick = {
                            if (isMulti) onCreateAndAddMulti?.invoke(newName.trim())
                            else onCreateAndAdd(newName.trim())
                            requestClose()
                        }) { Text(stringResource(R.string.action_add)) }
                    }
                },
            )
            Spacer(Modifier.height(14.dp))
            // Mevcut listeler — kaydırılabilir cam liste
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f, fill = false)) {
                items(
                    items = playlists,
                    key = { it.id },
                    contentType = { "playlist_picker_row" },
                ) { playlist ->
                    Text(
                        playlist.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .clickable(onClick = {
                                if (isMulti) onSelectMulti?.invoke(playlist)
                                else onSelect(playlist)
                                requestClose()
                            })
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                    )
                }
            }
        }
    }
}

/** Görev F2 — Aynı-isim takip çakışması diyaloğu (kullanıcı: "böyle bir sanatçıyı
 *  zaten takip ediyorum — hangisi?" seçimi): aynı ADLA mevcut takip kaydı(lar)
 *  listelenir; [Mevcutta Kal] hiçbir şey yapmaz (yeni kayıt eklenmez),
 *  [Bunu Takip Et (Birleştir)] eski kayıtları kaldırıp YENİ browseId'li TEK
 *  kaydı ekler (AppViewModel.resolveFollowConflict). Cam pencere dili
 *  AddToPlaylistDialog ile aynı (300dp bant, yuvarlak köşe, koyu cam).
 *  REV9/P1-5: ORTAK GlassDialog kabuğu (fadeIn+scaleIn açılış, fade çıkış). */
@Composable
fun ArtistFollowConflictDialog(
    artistName: String,
    existing: ImmutableList<com.ysiken.music.core.database.FollowedArtistEntity>,
    onKeepExisting: () -> Unit,
    onMergeFollowNew: () -> Unit,
) {
    GlassDialog(onDismiss = onKeepExisting) { requestClose ->
        GlassDialogPanel(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth(),
        ) {
            // ═══ A4-4 KAPATMA STANDARDI (2026-10-13 mutabakat) ═══
            GlassDialogHeader(
                title = stringResource(R.string.artist_already_followed, artistName),
                onClose = requestClose,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Bu ada ait başka takip kaydı var. Tek kayıtta birleştirilsin mi?",
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.fillMaxWidth(),
                softWrap = true,
            )
            Spacer(Modifier.height(14.dp))
            existing.forEach { entry ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(9.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!entry.thumbnail.isNullOrBlank()) {
                            coil.compose.AsyncImage(
                                model = entry.thumbnail,
                                contentDescription = null,
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.size(34.dp),
                            )
                        } else {
                            Icon(
                                Icons.Filled.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = entry.name.ifBlank { "Bilinmeyen sanatçı" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Takip • " + formatFollowDate(entry.followedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.55f),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(onClick = requestClose)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Mevcutta Kal",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                    )
                }
                val primaryColor = MaterialTheme.colorScheme.primary
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(primaryColor.copy(alpha = 0.25f))
                        .border(1.dp, primaryColor.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .clickable {
                            onMergeFollowNew()
                            requestClose()
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Birleştir",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = primaryColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private val followDateFormatter = ThreadLocal.withInitial {
    java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault())
}

private fun formatFollowDate(timeMs: Long): String =
    followDateFormatter.get().format(java.util.Date(timeMs))
