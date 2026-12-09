package com.ysiken.music.core.player

/**
 * B5 — playback geçmişi / geri-adım modeli (SAFE sinir; Android import YOK).
 *
 * KÖK NEDEN (B5 — ping-pong): [PlayerConnection] her `onMediaItemTransition`
 * sırasında geçmişe yeni medyaId PUSH'lıyordu. Geri navigasyon
 * (`previous()`) da kendisi bir MediaItemTransition tetiklediği için hedef
 * yığına yeniden push ediliyordu → yığın [A, B, A] gibi dönüşümlü dururup
 * sonsuz A↔B osilasyonu üretiyordu.
 *
 * MODEL — tarayıcı benzeri back-stack:
 *  - `history`: çalma olayları (en eski → en yeni); bir medyaId yeniden
 *    çalınırsa yeni bir olay olarak eklenir.
 *    `previous()` bu yığında cursor-1 indisinden bir adım geri gider.
 *  - `forward`: ileri gidiş yolu. `previous()` geriye adım attığında yığın
 *    "cursor sonrası" indislerden yeniden hesaplanır; ileri gidişte
 *    ("next") bu yığın doluysa ilk hedef oynatılır, boşsa kuyruk ilerler.
 *  - İleri geçişlerde yeni current history'a PUSH'lanır (yeni oturumda
 *    geri dönüş mümkün olur); geri geçişlerde PUSH YASAK — hedef zaten
 *    history'dedir, aksi halde osilasyon oluşur.
 *  - REPEAT_ONE: Media3 aynı medyaId'i tekrarlar; `onPlaybackStarted`
 *    ayni medyaId için duplicate eklenmez. REPEAT_ALL: wrap ileri
 *    geçişi normal push'tur (yeni current history'a eklenir).
 */
class PlaybackHistoryCursor(
    /** ~100 — uzun oturumda bellek şişmesin. */
    private val capacity: Int = HISTORY_CAPACITY,
) {
    private val history = mutableListOf<String>()
    /** İleri gidiş yolu: cursor sonrası indisler (tarayıcı benzeri). */
    private val forward = mutableListOf<String>()
    private var currentId: String? = null
    /** `history` içindeki current şarkının indis. */
    private var cursor: Int = -1

    private companion object {
        const val HISTORY_CAPACITY = 100
    }

    /** Şu an çalan medyaId'si (test/rapor için). */
    val currentMediaId: String?
        get() = currentId

    /**
     * Yeni başlayan parçayı geçmişe ekler (current'a set eder).
     * - Aynı current medyaId (REPEAT_ONE tekrarı dahil) duplicate eklenmez.
     * - Forward yolundaki hedefe geçiş cursor'u ileri taşır.
     * - Diğer geçişler history'in sonuna yeni bir çalma olayı ekler; aynı
     *   medyaId daha önce görülmüş olsa da kronoloji korunur.
     * - Her push sonrası forward yığını yeniden hesaplanır: yeni current için
     *   ileri gidiş yok demektir ("ileri yığını ezer" kuralı).
     */
    fun onPlaybackStarted(mediaId: String) {
        val id = mediaId.trim()
        if (id.isEmpty()) return
        if (id == currentId) return

        if (forward.firstOrNull() == id) {
            cursor++
        } else {
            // İleri yeni parça: cursor sonrasındaki forward yığınını buda
            if (cursor in 0 until history.size - 1) {
                while (history.size > cursor + 1) {
                    history.removeAt(history.lastIndex)
                }
            }
            history.add(id)
            trimToCapacity()
            cursor = history.lastIndex
        }
        currentId = id
        rebuildForward()
    }

    /**
     * `previous()` hedefi: cursor-1 indisindeki parçayı döndürür; yığın boşsa
     * null döner. Geçiş BAĞIMLI değildir — sadece okur; state'i DEĞİŞTİRMEZ.
     * currentId'yi atla (aynı indisda duraklarsak sonsuz geri-adım olur).
     */
    fun previousTarget(): String? {
        val current = currentId ?: return null
        if (cursor <= 0) return null
        val targetIndex = cursor - 1
        if (targetIndex >= history.size) return null
        val target = history[targetIndex]
        return if (target == current) null else target
    }

    /**
     * `previous()` gerçekleştiğinde: imleci geriye taşır; PUSH YASAK;
     * forward yığını yeniden hesaplanır (tarayıcı benzeri geri adım).
     */
    fun onBackward(targetId: String) {
        val id = targetId.trim()
        if (id.isEmpty()) return
        if (id == currentId) return
        var index = cursor - 1
        while (index >= 0 && history[index] != id) index--
        if (index < 0) {
            val anyIndex = history.lastIndexOf(id)
            index = if (anyIndex >= 0) {
                anyIndex
            } else {
                history.add(0, id)
                0
            }
        }
        currentId = id
        cursor = index
        rebuildForward()
    }

    /**
     * `next()` ileri geçmiş hedefiyle gerçekleştiğinde: imleci ileriye taşır.
     */
    fun onForward(targetId: String) {
        val id = targetId.trim()
        if (id.isEmpty() || id == currentId) return
        var index = cursor + 1
        while (index < history.size && history[index] != id) index++
        if (index >= history.size) return
        currentId = id
        cursor = index
        rebuildForward()
    }

    /**
     * `next()` hedefi: ileri gidiş yolunun ilk hedefi; yoksa null (kuyruk
     * ileri adımını takip etmelidir).
     * Eğer forward.firstOrNull() == currentId ise onu listeden çıkarıp bir
     * sonrakini döndürür (aynı şarkıya takılmayı engeller).
     */
    fun forwardTarget(): String? {
        while (forward.isNotEmpty() && forward.first() == currentId) {
            forward.removeAt(0)
        }
        return forward.firstOrNull()
    }

    /** İleri geçmiş yığınını temizler (örn. shuffle modu açıldığında). */
    fun clearForward() {
        forward.clear()
    }

    /** Geçmiş yığınını ve ileri gidiş yolunu tamamen temizler (yeni oturum / çalma listesi). */
    fun clear() {
        history.clear()
        forward.clear()
        currentId = null
        cursor = -1
    }

    /** Yeni current bağlandığında ileri gidiş yığını boşaltır. */
    private fun rebuildForward() {
        forward.clear()
        val cursor = this.cursor.coerceIn(0, history.size - 1)
        for (index in cursor + 1 until history.size) {
            forward.add(history[index])
        }
    }

    private fun trimToCapacity() {
        var removedCount = 0
        while (history.size > capacity) {
            history.removeAt(0)
            removedCount++
        }
        cursor = (cursor - removedCount).coerceAtLeast(0)
        if (cursor >= history.size) cursor = history.size - 1
    }
}
