package com.ysiken.music.ui.cover

import com.ysiken.music.core.network.parser.highResThumbnail
import com.ysiken.music.core.network.parser.lowResThumbnail
import com.ysiken.music.core.player.NowPlaying
import com.ysiken.music.core.player.QueueEntry
import com.ysiken.music.domain.model.Song

internal fun isGenuineYouTubeVideoId(videoId: String): Boolean =
    videoId.isNotBlank() &&
        !videoId.startsWith("device-audio:") &&
        !videoId.startsWith("vk:") &&
        !videoId.startsWith("archive:") &&
        !videoId.startsWith("shazam:") &&
        !videoId.contains(':')

/**
 * Saf O(1) yerel kapak adayı doğrulaması: Main Thread'de senkron `File.exists()`
 * veya `stat()` çağrısı YAPMAZ; yalnızca geçerli şema/yol sözdizimini kontrol eder.
 * Gerçek dosya varlığı ve decode işlemi Coil'in IO dispatcher'ında asenkron yapılır.
 */
internal fun isReadableLocalCoverPath(path: String?): Boolean {
    val trimmed = path?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return when {
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> false
        trimmed.startsWith("content://") -> trimmed.length > "content://".length
        trimmed.startsWith("file://") -> trimmed.removePrefix("file://").isNotBlank()
        trimmed.startsWith("/") -> trimmed.length > 1
        else -> false
    }
}

internal fun normalizeThumbnailCandidate(
    rawThumbnail: String?,
    preferHighRes: Boolean,
): String? {
    val trimmed = rawThumbnail?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        trimmed.startsWith("http://") || trimmed.startsWith("https://") ->
            if (preferHighRes) highResThumbnail(trimmed) else lowResThumbnail(trimmed)
        trimmed.startsWith("content://") ->
            trimmed.takeIf { it.length > "content://".length }
        trimmed.startsWith("file://") ->
            trimmed.takeIf { it.removePrefix("file://").isNotBlank() }
        trimmed.startsWith("/") ->
            trimmed.takeIf { it.length > 1 }
        else -> null
    }
}

/**
 * Saf O(1), sıfır liste tahsisli (zero-allocation) tek-model kapak seçicisi.
 * Main Thread'de senkron `File` I/O yapmaz; Coil `ImageRequest` tek modelle beslenir
 * ve yükleme başarısız olursa `error`/`fallback` static logo `Painter` devreye girer.
 */
fun resolveSongCoverModel(
    videoId: String,
    localThumbPath: String? = null,
    localCoverPath: String? = null,
    thumbnail: String = "",
    thumbnailHigh: String? = null,
    preferHighRes: Boolean = false,
): String? {
    val firstLocal = (if (preferHighRes) localCoverPath else localThumbPath)?.trim()
    if (isReadableLocalCoverPath(firstLocal)) return firstLocal

    val secondLocal = (if (preferHighRes) localThumbPath else localCoverPath)?.trim()
    if (isReadableLocalCoverPath(secondLocal)) return secondLocal

    if (preferHighRes) {
        normalizeThumbnailCandidate(thumbnailHigh, preferHighRes = true)?.let { return it }
        normalizeThumbnailCandidate(thumbnail, preferHighRes = true)?.let { return it }
    } else {
        normalizeThumbnailCandidate(thumbnail, preferHighRes = false)?.let { return it }
        normalizeThumbnailCandidate(thumbnailHigh, preferHighRes = false)?.let { return it }
    }

    return if (isGenuineYouTubeVideoId(videoId)) {
        "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
    } else {
        null
    }
}

fun Song.coverModel(preferHighRes: Boolean = false): String? =
    resolveSongCoverModel(
        videoId = videoId,
        localThumbPath = localThumbPath,
        localCoverPath = localCoverPath,
        thumbnail = thumbnail,
        thumbnailHigh = thumbnailHigh,
        preferHighRes = preferHighRes,
    )

fun NowPlaying.coverModel(preferHighRes: Boolean = false): String? =
    resolveSongCoverModel(
        videoId = videoId,
        localThumbPath = localThumbPath,
        localCoverPath = localCoverPath,
        thumbnail = thumbnail,
        thumbnailHigh = thumbnailHigh,
        preferHighRes = preferHighRes,
    )

fun QueueEntry.coverModel(): String? =
    resolveSongCoverModel(
        videoId = videoId,
        thumbnail = thumbnail,
        preferHighRes = false,
    )
