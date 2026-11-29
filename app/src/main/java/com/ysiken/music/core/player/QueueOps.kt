package com.ysiken.music.core.player

/**
 * Kuyruk silme/taşıma için KİMLİK-ÇÖZÜMLEME çekirdeği (Görev C, REV11 2026-10-07).
 *
 * KÖK NEDEN (kanıtlı, c_repro1_komsu_silme.mp4): kuyruk satırı silmesi İNDEKS
 * tabanlıydı — `removeMediaItem(visualIndex)`. M3 SwipeToDismissBox'ın
 * confirmValueChange'i hızlı fling / eşik-jitter'ında AYNI yönlü değer için
 * bir kez daha teyit edebiliyor (emsal: PlaylistDetailScreen "ÇİFT-TETİK
 * GUARD'I", cihaz E2E bulgusu). Kuyruk satırlarında kilit YOKTU; ikinci
 * onRemove(index) ilk silmenin zaman-çizelgesini kaydırdığından AYNI index
 * artık KOMŞU satırdı → tek swipe İKİ şarkı siliyordu ("bir altındaki şarkıyı
 * da silebiliyor"). Reorder-commit senkron penceresinde görsel-index ↔
 * zaman-çizelgesi kayması da aynı sonucu üretebiliyordu.
 *
 * KÜR: silme artık KİMLİK tabanlı — (videoId, ordinal) zaman çizelgesinde
 * çözümlenir; parça listede yoksa NO-OP. Böylece çift tetik, bayat index ve
 * reorder penceresi kaçakları hangi yoldan gelirse gelsin KOMŞU ASLA
 * silinmez (en kötü yanlışlıkla silinebilecek tek şey, yoksa, aynı
 * videoId'nin istenen tekrarıdır). Saf fonksiyonlar QueueOpsTest ile
 * unit-test edilir.
 */
object QueueOps {

    /**
     * [ids] içindeki [index]. öğenin, aynı [videoId]'nin KAÇINCI tekrarı
     * olduğunu döndürür (görsel-sıra → zaman-çizelgesi ordinal köprüsü).
     * [index] sınır dışındaysa -1.
     */
    fun ordinalOf(ids: List<String>, videoId: String, index: Int): Int {
        if (index !in ids.indices) return -1
        var ordinal = 0
        for (i in 0 until index) {
            if (ids[i] == videoId) ordinal++
        }
        return ordinal
    }

    /**
     * [videoId]'nin [ordinal]. tekrarının [ids]'teki index'i; yoksa -1.
     * Silme no-op güvenliği: negatif dönüş = "zaten silinmiş", çağıran
     * removeMediaItem'a HİÇ dokunmaz → komşuya sıçrama imkânsız.
     */
    fun findRemovalIndex(ids: List<String>, videoId: String, ordinal: Int): Int {
        if (videoId.isEmpty()) return -1
        var seen = 0
        for (i in ids.indices) {
            if (ids[i] == videoId) {
                if (seen == ordinal) return i
                seen++
            }
        }
        return -1
    }

    /**
     * Taşınacak indekslerin sınırlar içinde ve birbirinden farklı olduğunu doğrular.
     */
    fun isValidMove(count: Int, from: Int, to: Int): Boolean {
        if (count <= 1) return false
        if (from == to) return false
        return from in 0 until count && to in 0 until count
    }

    /**
     * Çalan şarkının hemen sonrasına ekleme yapılacak hedef indeksi hesaplar.
     */
    fun resolvePlayNextIndex(currentIndex: Int, itemCount: Int): Int {
        if (itemCount <= 0) return 0
        return (currentIndex.coerceIn(0, itemCount - 1) + 1).coerceAtMost(itemCount)
    }

    /**
     * Mevcut çalan şarkıdan sonra kuyrukta bekleyen (upcoming) parça sayısı.
     */
    fun upcomingCount(currentIndex: Int, itemCount: Int): Int {
        if (itemCount <= 0 || currentIndex < 0) return 0
        return (itemCount - (currentIndex + 1)).coerceAtLeast(0)
    }
}
