package com.ysiken.music.ui

import com.ysiken.music.data.importer.TrackMatcher
import com.ysiken.music.domain.model.Song
import kotlin.math.abs

/**
 * Görev R2 — "playlistten silinen bir şarkı başka bir playlistte yoksa
 * (geçmiş hariç) diske kayıtlıysa da silinsin" kuralının SAF çekirdeği.
 *
 * Bu dosya bilinçli olarak Android/Hilt bağımlılığı TAŞIMAZ: kural ve undo
 * yığını manipülasyonu birim testlerde (PlaylistRemovalCleanupTest) JVM'de
 * birebir doğrulanır; AppViewModel yalnız bu SAF kararları veritabanı/disk
 * aksiyonlarına çevirir.
 */

/** REV9 B4 — R2 undo penceresi (saniye·ms). Ekran-yerel sayaç zamanlayıcısı
 *  (PlaylistDetailScreen) ile AppViewModel'deki ertelenmiş disk-silme job'ı
 *  AYNI pencereyi paylaşır: pencere içinde Geri Al silmeyi iptal eder
 *  (dosya yerinde kalır, yeniden indirme YOK), pencere undo'suz kapanırsa
 *  silme gerçekleşir. */
internal const val REMOVAL_UNDO_WINDOW_MS = 2000L

/** Disk temizleme kararı — TEK doğruluk kaynağı.
 *
 *  @param otherPlaylistCount şarkının, çıkarılan playlist DIŞINDAKİ kullanıcı
 *         playlistlerindeki adedi (playlistCountOfSong sorgusu; yalnız
 *         playlist_songs tablosuna bakar → Geçmiş/Beğenilenler/Sesle
 *         Bulunanlar songs-tablosu görünümleri kapsamın DOĞAL olarak
 *         dışındadır, yani "geçmiş hariç" kuralı burada yapısal olarak garanti).
 *  @param downloaded şarkı diske kayıtlı mı (songs.downloaded = 1)?
 *  @param hasSameTrackDuplicate REV9 K2 köprüü (D raporu K-2a): aynı
 *         normalize-anahtarlı ([trackKeyOf] — TrackMatcher.normalize başlık +
 *         sanatçı, süre ±3 sn) BAŞKA bir `downloaded=1` satırı var mı? Hedef
 *         dosya adı videoId İÇERMEZ (AudioTagger.targetFile) — iki farklı
 *         videoId aynı "Sanatçı - Başlık.m4a"yı paylaşır; kopyanın dosyasını
 *         silmek diğerinin offline dosyasını da öldürür. Bu koşul mevcut
 *         otherPlaylistCount==0 koşulunun ÖNÜNDE durur. Anahtar eşleştirme
 *         KOTLIN'de yapılır (indirilen satırlar DAO'dan çekilir); SQL'de
 *         normalize OLMAZ.
 *
 *  Kural: yalnız "hiçbir başka playlistte yok + indirilmiş + aynı-müzik
 *  kopyası YOK" durumunda dosya silinir; aksi her halükârda dosya diskte kalır.
 */
fun shouldDeleteDownloadedFile(
    otherPlaylistCount: Int,
    downloaded: Boolean,
    hasSameTrackDuplicate: Boolean = false,
): Boolean = downloaded && !hasSameTrackDuplicate && otherPlaylistCount == 0

// ——— REV9 K2 köprüsü: normalize-anahtar yardımcıları (saf) ————————————————

/** K2 — normalize-anahtar: `normalize(title) + "|" + normalize(artist)`.
 *  Normalizasyon TrackMatcher.normalize'dan gelir (proje mevcudu; yeniden
 *  YAZILMAZ): küçük harf + yalnız harf/rakam, '&' → " and ". */
fun trackKeyOf(title: String, artist: String): String =
    "${TrackMatcher.normalize(title)}|${TrackMatcher.normalize(artist)}"

/** K2 — iki songs satırı aynı müzik mi? Anahtar eşitliği + süre ±3 sn
 *  toleransı. Sürelerden biri bilinmiyorsa (<= 0) yalnız anahtara bakılır —
 *  korumacı yön: şüphede dosya SİLİNMEZ. */
fun isSameTrackKey(
    titleA: String,
    artistA: String,
    durationSecA: Long,
    titleB: String,
    artistB: String,
    durationSecB: Long,
): Boolean {
    if (trackKeyOf(titleA, artistA) != trackKeyOf(titleB, artistB)) return false
    if (durationSecA <= 0 || durationSecB <= 0) return true
    return abs(durationSecA - durationSecB) <= 3
}

/** REV10 D5 — şemalı-komşu guard'ı (saf çekirdek): aynı müziğin Hi-Fi kopyası
 *  (şemalı kaynak kimliği — [isHiFiSchemaId]) DİSKTE ise YTM videoId'si için
 *  oto-indirme kuyruğa ALINMAZ. D raporu D5: oto-indirme yolu id-bazlı
 *  baktığından Hi-Fi kopyası diskteyken YTM kopyası yeniden indiriliyordu.
 *  K-2 ruhu: yüksek efor yasak — normalize-eşleşme ([isSameTrackKey]: başlık +
 *  sanatçı, süre ±3 sn) + dosyanın GERÇEKTEN diskte olması şartı (K2
 *  korumacı yönü burada terstir: şüphede İNDİR — guard yalnız kanıtlı kopyada
 *  durur, böylece yanlış-skip ile sessiz indirilememe riski kalmaz). */
fun hasHiFiNeighborOnDisk(
    candidates: List<com.ysiken.music.core.database.SongEntity>,
    songTitle: String,
    songArtist: String,
    songDurationSec: Long,
): Boolean = candidates.any { candidate ->
    isHiFiSchemaId(candidate.videoId) &&
        isSameTrackKey(
            titleA = candidate.title,
            artistA = candidate.artist,
            durationSecA = candidate.durationSec,
            titleB = songTitle,
            artistB = songArtist,
            durationSecB = songDurationSec,
        ) &&
        !candidate.filePath.isNullOrBlank() &&
        java.io.File(candidate.filePath).exists()
}

/** Undo yığını girişi: playlistten çıkarılan şarkı. REV9 B4 ile anlam netleşti:
 *  `diskDeleteScheduled=true` → dosya silme undo penceresine ERTELENDİ
 *  (iptal-edilebilir job). Geri alırken job İPTAL edilir — dosya yerinde
 *  olduğundan yeniden indirme GEREKMEZ (eski "undo'da otomatik yeniden
 *  indirme" davranışı B4 ile kaldırıldı).
 *
 *  REV10 C (K3) — `batchId`: TEK çıkarma OLAYINI kimlikler. Tekil swipe'ta
 *  her girişe YENİ bir batchId üretilir ([newRemovalBatchId]); toplu
 *  çıkarmada (bulkRemoveFromPlaylist) TÜM girişler AYNI batchId taşır —
 *  "sonuncuyu geri al" (↶) artık üst girişin batchId'sine ait TÜM girişleri
 *  geri koyar ([popBatchOfLastFor]): n şarkılık TEK olay, TEK dokunuşta bütünüyle
 *  geri gelir (kapsül "n şarkı çıkarıldı" sayacıyla çelişki biter). */
data class RemovedPlaylistEntry(
    val playlistId: Long,
    val song: Song,
    val diskDeleteScheduled: Boolean,
    val batchId: Long = newRemovalBatchId(),
    val position: Int? = null,
)

/** REV10 C (K3) — çıkarma-olayı kimliği üreteci: proses-özgü, monoton artan
 *  sayaç (AtomicLong). UUID.mostSignificantBits yerine sayaç: deterministik,
 *  çakışmasız ve testte doğrulanabilir. */
private val removalBatchCounter = java.util.concurrent.atomic.AtomicLong(0L)

fun newRemovalBatchId(): Long = removalBatchCounter.incrementAndGet()

/** REV10 C (K3) — batch geri alma: yığının EN ÜSTTEKİ girişi BU playliste
 *  aitse, O girişin batchId'sine ait TÜM girişleri yığından düşürüp ekleme
 *  (= çıkarma zamanı) sırasıyla döndürür. Tekil olayda batch TEK giriştir →
 *  eski [popSingleLastFor] sözleşmesinin birebir üst kümesidir (o yüzden
 *  popSingleLastFor KALDIRILDI — aynı işin ikinci sahibi kalmasın). Üstteki
 *  giriş başka playliste aitse YALNIZ o playlist için hiçbir şey yapılmaz
 *  (boş liste) — yığın dokunulmaz. */
fun popBatchOfLastFor(
    stack: ArrayDeque<RemovedPlaylistEntry>,
    playlistId: Long,
): List<RemovedPlaylistEntry> {
    val last = stack.lastOrNull() ?: return emptyList()
    if (last.playlistId != playlistId) return emptyList()
    val batch = last.batchId
    val mine = stack.filter { it.batchId == batch }
    stack.removeAll { it.batchId == batch }
    return mine
}

/** Tümünü geri alma: yığındaki BU playliste ait TÜM girişleri çıkararma
 *  (ekleme = çıkarma zamanı) sırasıyla döndürür; başka playlistlere ait
 *  girişler yığında KALIR. Ekleme sırasıyla döndürmek, ilk çıkarılanın ilk
 *  geri konmasını sağlar → listenin sonu orijinal göreli sıraya en yakın
 *  haliyle toparlanır (appendSongToPlaylist sona eklediğinden en iyi çaba). */
fun popAllFor(
    stack: ArrayDeque<RemovedPlaylistEntry>,
    playlistId: Long,
): List<RemovedPlaylistEntry> {
    val mine = stack.filter { it.playlistId == playlistId }
    stack.removeAll { it.playlistId == playlistId }
    return mine
}
