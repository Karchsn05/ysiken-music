package com.ysiken.music.ui.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.common.toSong
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.core.database.PlaylistEntity
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.data.downloader.DownloadEngine
import com.ysiken.music.domain.model.DownloadRequest
import com.ysiken.music.domain.model.DownloadStatus
import com.ysiken.music.domain.model.DownloadTask
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.ui.toggleSelectionId
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlaylistDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    // Görev P — playlist toplu indirmesini durdurma: engine'in filtreli iptal
    // API'si (cancelPendingFor) doğrudan buradan çağrılır.
    private val downloadEngine: DownloadEngine,
    // FAZ 3 — özel kapak: Photo Picker URI'si CoverStorageHelper ile uygulama
    // içine kopyalanır (AppViewModel/SettingsViewModel @ApplicationContext deseni).
    @ApplicationContext private val appContext: Context,
    val playerConnection: PlayerConnection,
) : ViewModel() {

    companion object {
        const val PAGE_SIZE = 60
        const val PAGE_STEP = 60
    }

    // Nav arg may arrive as Long (NavType.LongType) or String depending on the
    // route declaration; accept both so a wrong manifest cannot crash the screen.
    // Process Death or missing arg defaults safely to -1L without crashing.
    val playlistId: Long = savedStateHandle.get<Long>("playlistId")
        ?: savedStateHandle.get<String>("playlistId")?.toLongOrNull()
        ?: -1L

    // ─── Windowing State & Cascade Lock ─────────────────────────────────────
    private val songLimit = MutableStateFlow(PAGE_SIZE)
    @Volatile private var requestPending = false

    /** Pencere akışı: İlk 60 satırla başlar, kaydırdıkça 60'ar genişler (120 FPS akıcılık). */
    val songs: StateFlow<List<SongEntity>> = if (playlistId <= 0L) {
        MutableStateFlow(emptyList())
    } else {
        songLimit
            .flatMapLatest { limit ->
                libraryRepository.playlistSongWindow(playlistId, limit)
                    .onEach { requestPending = false }
            }
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    }

    /** Gerçek toplam şarkı sayısı (başlık ve hasMore için). */
    val totalCount: StateFlow<Int> = if (playlistId <= 0L) {
        MutableStateFlow(0)
    } else {
        libraryRepository.playlistSongCountFlow(playlistId)
            .stateIn(viewModelScope, SharingStarted.Lazily, 0)
    }

    fun requestMore() {
        if (playlistId <= 0L || requestPending) return
        if (songs.value.size >= totalCount.value) return
        requestPending = true
        songLimit.value += PAGE_STEP
    }

    val playlist: StateFlow<PlaylistEntity?> = if (playlistId <= 0L) {
        MutableStateFlow(null)
    } else {
        libraryRepository.playlists()
            .map { list -> list.firstOrNull { it.id == playlistId } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    }

    val downloadedIds: StateFlow<Set<String>> = libraryRepository.downloadedVideoIds()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())

    val downloadTasks: StateFlow<List<DownloadTask>> = downloadRepository.tasks

    /** O(1) satır sorgusu için aktif görev eşlemesi. */
    val activeTasksMap: StateFlow<Map<String, DownloadTask>> = downloadTasks
        .map { tasks ->
            tasks.filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING }
                .associateBy { it.videoId }
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyMap())

    // ═══ REV10 Görev C — toplu seçim durumu (K8: ev deseni Set-in-StateFlow) ═══
    // Emsal: likedIds (AppViewModel.kt) + downloadedIds (aşağıda). Seçim kümesi
    // EKRAN ViewModel'inde yaşar: arka/ön geçişte korunur, geri dönüşte yok olur.
    // Satırlar set'i DOĞRUDAN okumaz (tüm-liste recomposition riski) — PlaylistDetailScreen
    // satır-başına remember(videoId)+derivedStateOf izolasyonu kullanır; sayaç
    // kapsülü ayrı [selectionCount] akışından okur (liste satırları sayıdan etkilenmez).
    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()
    private val batchDownloadIds = MutableStateFlow<Set<String>>(emptySet())

    val selectionCount: StateFlow<Int> = _selection
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Satır seçimini toggler (K8 SAF çekirdeği [toggleSelectionId] —
     *  LibraryViewModel ile ORTAK). Uzun-bas ile seçim moduna GİRİŞ de budur:
     *  boş kümeden ilk toggle seçim modunu açar (mod = küme boş değil); son
     *  satırın seçimi kalkınca mod kendiliğinden kapanır. */
    fun toggleSelect(videoId: String) {
        _selection.value = toggleSelectionId(_selection.value, videoId)
    }

    /** Şerit "Tümünü Seç": listedeki TÜM şarkılar (arama yok — liste tamamdır). */
    fun selectAll() {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            _selection.value = libraryRepository.playlistSongs(playlistId)
                .first()
                .playlistSelectionIds()
        }
    }

    /** Şerit "İptal" / aksiyon sonrası çıkış / back: seçim temizlenir. */
    fun clearSelection() {
        _selection.value = emptySet()
    }

    /** AUDIT-02: Seçili ID'lerin Song nesnelerini 60 şarkılık UI penceresine takılmadan tüm çalma listesinden çözer. */
    fun getSelectedSongs(selectedIds: Set<String>, onResolved: (List<Song>) -> Unit) {
        if (playlistId <= 0L || selectedIds.isEmpty()) return
        viewModelScope.launch {
            val all = libraryRepository.playlistSongs(playlistId).first()
            val selected = all.filter { selectedIds.contains(it.videoId) }.map { it.toSong() }
            onResolved(selected)
        }
    }


    // ═══════════════════════════════════════════════════════════════════════════
    // KRİTİK MİMARİ KURALI (AUDIT & PERFORMANCE GUARD — ASLA DEĞİŞTİRMEYİN):
    // UI Pencereli Yükleme (PAGE_SIZE = 60 / songLimit), YALNIZCA ekrandaki
    // LazyColumn kaydırma performansını korumak içindir.
    // Oynatma kuyruğu (playAll / shufflePlay) her zaman veritabanındaki TÜM
    // şarkıları (playlistSongs) çekmek ZORUNDADIR!
    // 'Performans ayarı' bahanesiyle bu fonksiyonları 'songs.value'ya veya
    // pencereli listeye bağlamak, 60 şarkılık çalma listesi regresyonuna yol açar!
    // 500 şarkılık meta veriyi IO dispatcher ile Room'dan çekmek <3ms sürer.
    // ═══════════════════════════════════════════════════════════════════════════

    fun playAll(startIndex: Int = 0) {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            val all = libraryRepository.fullPlaylistQueue(playlistId)
            if (all.isNotEmpty()) {
                playerConnection.play(
                    all,
                    startIndex.coerceIn(0, all.lastIndex),
                    playlist.value?.name ?: "Çalma Listesi",
                )
            }
        }
    }

    /** FAZ 3 — "Karışık Çal": LibraryViewModel.shufflePlaylist ile AYNI hat
     *  (rastgele başlangıç + shuffle modu açık). Kaynak TAM listedir: ekran
     *  penceresi (60'lık pencere) değil, repo'nun tüm playlist akışının ilk
     *  değeri alınır — kullanıcı "karışık" derken listeyi bütün olarak bekler. */
    fun shufflePlay() {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            val all = libraryRepository.fullPlaylistQueue(playlistId)
            if (all.isNotEmpty()) playerConnection.shufflePlay(all, "Karışık Oynatma")
        }
    }

    /** REV10 C — "Tümünü İndir" artık seçim-bilinçli çekirdeğin TAM Liste
     *  kümesiyle çağrısıdır (downloadAll parametrelendirmesi — C raporu §3.3). */
    fun downloadAll() {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            val all = libraryRepository.playlistSongs(playlistId).first()
            val ids = all.playlistSelectionIds()
            batchDownloadIds.value = ids
            enqueuePlaylistDownloads(all, ids)
        }
    }

    /** Verilen kimlikleri tam playlist kaynağında çözümler; indirme korumaları
     *  uygulanınca kuyruğa alınan adedi [onDone] ile ekrana bildirir. */
    fun downloadSelected(videoIds: Set<String>, onDone: (Int) -> Unit) {
        if (playlistId <= 0L || videoIds.isEmpty()) {
            onDone(0)
            return
        }
        viewModelScope.launch {
            val all = libraryRepository.playlistSongs(playlistId).first()
            batchDownloadIds.value = videoIds
            onDone(enqueuePlaylistDownloads(all, videoIds))
        }
    }

    private suspend fun enqueuePlaylistDownloads(
        entities: List<SongEntity>,
        videoIds: Set<String>,
    ): Int {
        val downloaded = libraryRepository.downloadedVideoIds().first().toSet()
        val active = downloadTasks.value
            .filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING }
            .map { it.videoId }
            .toSet()
        var enqueued = 0
        entities.forEach { entity ->
            if (entity.videoId in videoIds && entity.videoId !in downloaded && entity.videoId !in active) {
                downloadRepository.enqueue(entity.toPlaylistDownloadRequest())
                enqueued++
            }
        }
        return enqueued
    }

    fun downloadSong(entity: SongEntity) {
        downloadRepository.enqueue(entity.toPlaylistDownloadRequest())
    }

    // ---------------- Görev P — çember-çarpı durdurma ----------------

    /** Bu playlistin TOPLU indirmesi sürüyor mu: playlistin videoId'lerinden
     *  herhangi biri kuyrukta/indirilmekte (QUEUED/RUNNING). PlaylistDetail
     *  İndir tuşu bu durumda dönen-çember çarpıya dönüşür. Türetme SAF fonksiyon
     *  [isPlaylistBatchDownloading] ile yapılır (unit test kontratı). */
    val isBatchDownloading: StateFlow<Boolean> = combine(songs, batchDownloadIds, downloadTasks) { list, batchIds, tasks ->
        isPlaylistBatchDownloading(list.map { it.videoId }.toSet() + batchIds, tasks)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Görev P — iptal bilgisi (tek atımlık, Toast ile gösterilir). */
    private val _stopNotice = MutableStateFlow<String?>(null)
    val stopNotice: StateFlow<String?> = _stopNotice.asStateFlow()

    fun consumeStopNotice() {
        _stopNotice.value = null
    }

    /** Çember-çarpıya dokunuş: bu playliste ait BEKLEYEN + AKTİF indirme görevleri
     *  kesilir — İNDİRİLENLER SİLİNMEZ (COMPLETED görevlere ve diskteki dosyalara
     *  dokunulmaz; zaten inmiş satırlar kütüphanede kalır). */
    fun stopBatchDownload() {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            val ids = batchDownloadIds.value.ifEmpty {
                libraryRepository.playlistSongs(playlistId).first().map { it.videoId }.toSet()
            }
            val stopped = downloadEngine.cancelPendingFor(ids)
            if (stopped.isNotEmpty()) {
                _stopNotice.value = "İndirme durduruldu — indirilenler korundu"
            }
        }
    }

    // ═══ FAZ 3 — özel kapak (Photo Picker → kalıcı WebP dosyası) ═════════════
    // Akış: URI GEÇİCİDİR; CoverStorageHelper görseli kareye kırpar, 512px'e
    // küçültür ve filesDir/playlist_covers altına yazar → DB'ye yalnız DOSYA
    // YOLU işlenir. Room akışı (playlist StateFlow) güncel satırı yayar; ekran
    // kapak kartını kendiliğinden tazeler.

    /** Kapak işlemi geri bildirimi (stopNotice deseni — Toast'u ekran gösterir). */
    private val _coverNotice = MutableStateFlow<String?>(null)
    val coverNotice: StateFlow<String?> = _coverNotice.asStateFlow()

    fun consumeCoverNotice() {
        _coverNotice.value = null
    }

    /**
     * Kullanıcının seçtiği görseli kalıcı kapağa çevirir + playlist satırına yazar.
     * [transform] C-AJAN / B3 kırpma editöründen gelen döndürme/pan/zoom dönüşümü;
     * null ise eski merkez-kırpma davranışı korunur.
     *
     * Eski kapak dosyası yeni dosya BAŞARIYLA yazıldıktan sonra helper'da silinir;
     * kayıt başarısızsa DB'ye dokunulmaz ve eski kapak AYNEN kalır.
     */
    fun setCustomCover(uri: Uri, transform: CoverTransform? = null) {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            // Eski yol TAZE okunur: silinecek dosyanın akış değerinden bayat
            // seçilmesi (yanlış dosyayı silmek) bu şekilde imkânsızdır.
            val oldPath = libraryRepository.playlistById(playlistId)?.customCoverPath
            val newPath = CoverStorageHelper.saveCover(appContext, playlistId, uri, oldPath, transform)
            if (newPath != null) {
                libraryRepository.updateCustomCover(playlistId, newPath)
                _coverNotice.value = "Kapak güncellendi"
            } else {
                _coverNotice.value = "Kapak resmi kaydedilemedi"
            }
        }
    }

    /** Özel kapağı kaldır: işaret null'lanır (otomatik kapak döner) + dosya silinir.
     *  DB önce güncellenir; silme başarısız olsa bile akış otomatik kapağa döner. */
    fun removeCustomCover() {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            val oldPath = libraryRepository.playlistById(playlistId)?.customCoverPath
            libraryRepository.updateCustomCover(playlistId, null)
            CoverStorageHelper.deleteCover(oldPath)
        }
    }

    /** Playlist başlığını yeniden adlandır (3-nokta menü aksiyonu). */
    fun renamePlaylist(name: String) {
        if (playlistId <= 0L || name.isBlank()) return
        viewModelScope.launch {
            libraryRepository.renamePlaylist(playlistId, name.trim())
        }
    }

    /** Listedeki tüm parçaları kuyruğa ekler. */
    fun addAllToQueue() {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            val all = libraryRepository.fullPlaylistQueue(playlistId)
            all.forEach { playerConnection.addToQueue(it) }
        }
    }

    /** Otomatik indirme ayarını aç/kapat. */
    fun toggleAutoDownload() {
        val current = playlist.value ?: return
        viewModelScope.launch {
            libraryRepository.setPlaylistAutoDownload(current.id, !current.autoDownload)
        }
    }

    /** Çalma listesini siler ve geri dönüş callback'ini tetikler. */
    fun deletePlaylist(onDeleted: () -> Unit) {
        if (playlistId <= 0L) return
        viewModelScope.launch {
            libraryRepository.deletePlaylist(playlistId)
            onDeleted()
        }
    }
}

internal fun SongEntity.toPlaylistDownloadRequest(): DownloadRequest =
    DownloadRequest(toSong())

internal fun List<SongEntity>.playlistSelectionIds(): Set<String> =
    mapTo(mutableSetOf()) { it.videoId }

/** RR-UI-FIX1 — OYNATMA TAM-KUYRUK KONTRATI: playAll / shufflePlay /
 *  addAllToQueue kuyruğu DAİMA veritabanındaki TAM playlist listesinden
 *  ([LibraryRepository.playlistSongs]) çözer; 60'lık UI penceresiyle
 *  ([PlaylistDetailViewModel.songs] / playlistSongWindow) İLGİSİZDİR.
 *  Kontrat testi: PlaylistFullQueueContractTest (300 şarkılı fake playlist —
 *  pencere metodunun oynatma yolunda ÇAĞRILMADIĞI da doğrulanır). */
internal suspend fun LibraryRepository.fullPlaylistQueue(playlistId: Long): List<Song> =
    playlistSongs(playlistId).first().map { it.toSong() }

/** Görev P — toplu indirme durumu türetme (saf; unit test kontratı):
 *  playlistin videoId'lerinden herhangi biri QUEUED/RUNNING'deyse toplu indirme
 *  SÜRÜYOR sayılır. COMPLETED/FAILED/CANCELLED sayılmaz — "durdur ama indirilenleri
 *  sil" sözünün türetme tarafı budur. DownloadTask'ta playlist bağlamı taşınmadığı
 *  için eşleşme playlistin KENDİ videoId kümesiyle yapılır (tekil satır indirmeleri
 *  de aynı kuyruğu kullandığından aynı tuş onları da durdurabilir — kuyruk bağlamı
 *  tekildir, bu bilinçli bir sadeleştirmedir). */
internal fun isPlaylistBatchDownloading(
    playlistSongIds: Set<String>,
    tasks: List<DownloadTask>,
): Boolean = tasks.any {
    it.videoId in playlistSongIds &&
        (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING)
}
