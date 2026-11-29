package com.ysiken.music.ui.settings.sync

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TURKISH: Locale = Locale.forLanguageTag("tr-TR")
private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm", TURKISH)
private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy", TURKISH)

/**
 * Ayarlar'daki YouTube Music satırının "Son eşitleme: …" alt metni.
 *
 * Saf fonksiyon: saat dilimi ve "şimdi" parametreleri test edilebilirlik için
 * dışarıdan verilir. Henüz eşitleme yapılmadıysa null döner.
 */
fun formatLastSyncSummary(
    lastSyncAtMillis: Long,
    songCount: Int,
    playlistCount: Int,
    artistCount: Int = 0,
    partial: Boolean = false,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String? {
    if (lastSyncAtMillis <= 0L) return null

    val syncInstant = Instant.ofEpochMilli(lastSyncAtMillis).atZone(zoneId)
    val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
    val syncDate = syncInstant.toLocalDate()
    val dayLabel = when (syncDate) {
        today -> "Bugün"
        today.minusDays(1) -> "Dün"
        else -> DATE_FORMAT.format(syncDate)
    }
    val whenText = "$dayLabel ${TIME_FORMAT.format(syncInstant)}"

    val parts = buildList {
        if (songCount > 0) add("$songCount şarkı")
        if (playlistCount > 0) add("$playlistCount çalma listesi")
        if (artistCount > 0) add("$artistCount sanatçı")
    }
    val details = if (parts.isEmpty()) "değişiklik yok" else parts.joinToString(", ")
    val partialSuffix = if (partial) " (kısmi)" else ""
    return "Son eşitleme: $whenText — $details$partialSuffix"
}
