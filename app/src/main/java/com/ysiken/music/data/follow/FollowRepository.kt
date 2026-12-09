package com.ysiken.music.data.follow

import com.ysiken.music.core.database.FollowedArtistDao
import com.ysiken.music.core.database.FollowedArtistEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Takip Edilenler" deposu (Görev F): kullanıcının takip ettiği YTM sanatçılarının
 * KALICI listesi (RecognitionHistoryRepository deseni — DAO'nun ince sarmalayıcısı).
 *
 * Sözleşme:
 *  - follow: aynı sanatçıyı yeniden takip etmek satırı tazeler (REPLACE —
 *    followedAt güncellenir, tekilleşme olmaz).
 *  - isFollowed: Browse ekranındaki "Takip Et / Takipte" tuşunun reaktif kaynağı.
 *  - followedAll: Kitaplık 5. sistem satırı ("Takip Edilenler") akışı; en yeni
 *    takip üstte.
 *  - followedOnce: Keşfet "Takip Ettiklerin" rafı için tek seferlik okuma.
 *  - findByName/sameNameExisting (Görev F2): aynı-İSİM takip kayıtları —
 *    3-nokta/oynatıcı takip tuşunun çakışma diyaloğu ve birleştirmesi için.
 */
@Singleton
class FollowRepository @Inject constructor(
    private val dao: FollowedArtistDao,
) {

    val followedAll: Flow<List<FollowedArtistEntity>> = dao.followedAll()

    suspend fun follow(artistId: String, name: String, thumbnail: String?) {
        if (artistId.isBlank()) return
        runCatchingCancellable {
            dao.follow(
                FollowedArtistEntity(
                    artistId = artistId,
                    name = name,
                    thumbnail = thumbnail,
                    followedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun unfollow(artistId: String) {
        runCatchingCancellable { dao.unfollow(artistId) }
    }

    fun isFollowed(artistId: String): Flow<Boolean> = dao.isFollowed(artistId)

    suspend fun followedOnce(limit: Int = 8): List<FollowedArtistEntity> =
        runCatchingCancellable { dao.followedOnce(limit) }.getOrDefault(emptyList())

    // ——— Görev F2: aynı-isim kontrolü / birleştirme desteği ———

    /** Aynı ADLA takip edilen kayıtlar (reaktif). İsim eşitliği: trim +
     *  büyük/küçük harf duyarsız ("Ayle" ≠ "Aylee" ama "ayle" = "Ayle").
     *  F2 birleştirme diyaloğunun kayıt listesi bununla beslenir. */
    fun findByName(name: String): Flow<List<FollowedArtistEntity>> {
        val wanted = name.trim()
        return followedAll.map { list -> filterSameName(list, wanted) }
    }

    /** Tek seferlik aynı-isim sorgusu: [excludeId] (yeni takip edilecek
     *  browseId) HARİÇ, aynı adlı mevcut takip kayıtları. Boş liste =
     *  çakışma yok → direkt follow; dolu = AppViewModel diyaloğu açar. */
    suspend fun sameNameExisting(
        name: String,
        excludeId: String? = null,
    ): List<FollowedArtistEntity> {
        val wanted = name.trim()
        if (wanted.isEmpty()) return emptyList()
        return runCatchingCancellable { followedAll.first() }.getOrDefault(emptyList())
            .let { filterSameName(it, wanted, excludeId) }
    }
}

/** Görev F2 — SAF BİRLEŞTİRME KURALI (unit-test edilebilir, Android'siz):
 *  [records] içinden [wanted] adıyla eşleşen (trim + büyük/küçük harf duyarsız)
 *  ve [excludeId] OLMAYAN kayıtlar. "aynı sanatçı mı?" sorusunun tek
 *  doğru-yanlış kaynağı — OptionsSheet/oynatıcı/çakışma diyaloğu bunu paylaşır. */
internal fun filterSameName(
    records: List<FollowedArtistEntity>,
    wanted: String,
    excludeId: String? = null,
): List<FollowedArtistEntity> {
    val target = wanted.trim()
    if (target.isEmpty()) return emptyList()
    return records.filter { entity ->
        entity.artistId != excludeId &&
            entity.name.trim().equals(target, ignoreCase = true)
    }
}

// WP-09 (sınıf 1): suspend DAO/flow çağrılarında CancellationException yutulmaz;
// diğer hatalar eski runCatching davranışıyla yutulur/default döner.
private inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
