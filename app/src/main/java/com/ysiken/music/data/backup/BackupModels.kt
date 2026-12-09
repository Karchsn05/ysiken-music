package com.ysiken.music.data.backup

/**
 * Tam veritabanı yedeği dışa aktarımının UI'a dönen özeti.
 *
 * [fileName] hedef [android.net.Uri]'nin yalnız dosya adıdır — tam yol
 * içermez (SAF ise `OpenableColumns.DISPLAY_NAME`, yoksa Uri'nın son yol
 * segmenti; yol bileşeni varsa kırpılır).
 * [sizeBytes] yazılan ZIP'in bayt cinsinden tam boyutudur.
 */
data class BackupInfo(
    val fileName: String,
    val createdAtMs: Long,
    val schemaVersion: Int,
    val sizeBytes: Long,
)

/** İçe aktarım sonucu: yedek ya aynen kabul edilir ya da hiç dokunulmadan reddedilir. */
sealed interface RestoreOutcome {
    /**
     * Yedek doğrulandı ve canlı veritabanı dosyasının üzerine yazıldı.
     * Room [com.ysiken.music.core.database.MusicDatabase] örneği kapatıldığı için
     * uygulamanın yeniden başlatılması gerekir; yeniden başlatmayı UI yapar.
     */
    data class Success(val schemaVersion: Int, val requiresRestart: Boolean) : RestoreOutcome

    /** Yedek reddedildi; canlı veritabanına hiç dokunulmadı. */
    data class Rejected(val reason: String) : RestoreOutcome
}
