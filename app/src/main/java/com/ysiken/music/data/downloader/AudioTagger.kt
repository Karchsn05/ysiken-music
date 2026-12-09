package com.ysiken.music.data.downloader

import android.content.Context
import android.os.Environment
import com.ysiken.music.core.common.safeFileName
import com.ysiken.music.core.network.InnertubeClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.mp4.Mp4FileReader
import org.jaudiotagger.audio.mp4.Mp4FileWriter
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.AndroidArtwork
import org.jaudiotagger.tag.images.Artwork
import org.jaudiotagger.tag.mp4.Mp4Tag
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tags downloaded .m4a files (title / artist / album / cover art) and owns the
 * flat private music directory: <external-files>/Music/Songs/Artist - Title.m4a
 */
@Singleton
class AudioTagger @Inject constructor(
    @ApplicationContext private val context: Context,
    private val innertubeClient: InnertubeClient,
) {

    val musicDir: File
        get() = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir,
            "songs",
        ).apply { if (!exists()) mkdirs() }

    val coversDir: File
        get() = File(context.filesDir, "covers").apply { if (!exists()) mkdirs() }

    init {
        configureTagOptions()
    }

    private fun configureTagOptions() {
        val opt = org.jaudiotagger.tag.TagOptionSingleton.getInstance()
        opt.isAndroid = true
        // ID3v1 zorlamasını kaldır: ISO-8859-1 karakter kümesi Türkçe karakterleri ('ş', 'ğ', 'ı')
        // desteklemediğinden mojibake bozulmasını engeller; ID3v2 UTF-16/UTF-8 kullanılır.
        opt.isId3v1Save = false
        opt.id3v23DefaultTextEncoding = org.jaudiotagger.tag.id3.valuepair.TextEncoding.UTF_16
        opt.id3v24DefaultTextEncoding = org.jaudiotagger.tag.id3.valuepair.TextEncoding.UTF_8
        opt.id3v24UnicodeTextEncoding = org.jaudiotagger.tag.id3.valuepair.TextEncoding.UTF_8
        opt.isResetTextEncodingForExistingFrames = true
    }

    fun targetFile(artist: String, title: String, extension: String = "m4a"): File {
        val cleanExt = extension.trim().trimStart('.').lowercase().ifBlank { "m4a" }
        return File(musicDir, "${safeFileName(artist)} - ${safeFileName(title)}.$cleanExt")
    }

    internal enum class AudioContainerFormat(val extension: String) {
        MP4("m4a"),
        WEBM("webm"),
        OGG("ogg"),
        FLAC("flac"),
        MP3("mp3"),
        WAV("wav"),
    }

    private companion object {
        const val TAG = "AudioTagger"
        const val MIN_VALID_HEADER_BYTES = 12
        val INVALID_COVER_STEM_CHARS = Regex("""[\\/:*?"<>|]""")
        val VALID_MP4_TOP_LEVEL_ATOMS = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "styp", "pdin", "uuid")
        val TAG_SUPPORTED_FORMATS = setOf(
            AudioContainerFormat.MP4,
            AudioContainerFormat.FLAC,
            AudioContainerFormat.OGG,
            AudioContainerFormat.MP3,
        )
    }

    internal fun safeCoverStem(videoId: String): String =
        videoId.replace(INVALID_COVER_STEM_CHARS, "_").ifBlank { "unknown" }

    fun extractEmbeddedArtwork(file: File): ByteArray? {
        if (!file.exists() || !file.isFile || file.length() < MIN_VALID_HEADER_BYTES) {
            return null
        }
        val mmrBytes = runCatching {
            val mmr = android.media.MediaMetadataRetriever()
            try {
                mmr.setDataSource(file.absolutePath)
                mmr.embeddedPicture?.takeIf { it.isNotEmpty() }
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrNull()
        if (mmrBytes != null) return mmrBytes

        return runCatching {
            val format = detectContainerFormat(file) ?: return@runCatching null
            val ext = file.extension.lowercase()
            if (format !in TAG_SUPPORTED_FORMATS || !isExtensionCompatible(format, ext)) {
                return@runCatching null
            }
            configureTagOptions()
            val tag = if (format == AudioContainerFormat.MP4) {
                Mp4FileReader().read(file).tag
            } else {
                val useOggAlias = format == AudioContainerFormat.OGG && ext == "opus"
                if (useOggAlias) {
                    org.jaudiotagger.audio.AudioFileIO.readAs(file, "ogg").tag
                } else {
                    org.jaudiotagger.audio.AudioFileIO.read(file).tag
                }
            }
            tag?.firstArtwork?.binaryData?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    internal fun detectContainerFormat(file: File): AudioContainerFormat? {
        if (!file.exists() || !file.isFile || file.length() < MIN_VALID_HEADER_BYTES) {
            return null
        }
        val header = ByteArray(MIN_VALID_HEADER_BYTES)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(-1)
        if (read < MIN_VALID_HEADER_BYTES) return null
        return detectContainerFormat(header, read)
    }

    internal fun detectContainerFormat(header: ByteArray, length: Int = header.size): AudioContainerFormat? {
        if (length < MIN_VALID_HEADER_BYTES || header.size < MIN_VALID_HEADER_BYTES) return null

        val isEbmlWebm = header[0] == 0x1A.toByte() &&
            header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() &&
            header[3] == 0xA3.toByte()
        if (isEbmlWebm) return AudioContainerFormat.WEBM

        val isOgg = header[0] == 'O'.code.toByte() &&
            header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() &&
            header[3] == 'S'.code.toByte()
        if (isOgg) return AudioContainerFormat.OGG

        val isFlac = header[0] == 'f'.code.toByte() &&
            header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() &&
            header[3] == 'C'.code.toByte()
        if (isFlac) return AudioContainerFormat.FLAC

        val isWav = header[0] == 'R'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        if (isWav) return AudioContainerFormat.WAV

        val isId3 = header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        val isMp3Sync = header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0
        if (isId3 || isMp3Sync) return AudioContainerFormat.MP3

        val atomType = String(header, 4, 4, Charsets.US_ASCII)
        if (atomType in VALID_MP4_TOP_LEVEL_ATOMS) return AudioContainerFormat.MP4

        return null
    }

    internal fun validateAudioFile(file: File): AudioContainerFormat {
        if (!file.exists() || !file.isFile) {
            throw java.io.IOException("Ses dosyası bulunamadı: ${file.absolutePath}")
        }
        val length = file.length()
        if (length <= 0L) {
            throw java.io.IOException("Ses dosyası boş (0 bayt): ${file.name}")
        }
        if (length < MIN_VALID_HEADER_BYTES) {
            throw java.io.IOException("Ses dosyası çok kısa ($length bayt): ${file.name}")
        }
        return detectContainerFormat(file)
            ?: throw java.io.IOException("Geçersiz veya bozuk ses konteyner başlığı (${file.extension.lowercase()}): ${file.name}")
    }

    private fun isExtensionCompatible(format: AudioContainerFormat, extension: String): Boolean = when (format) {
        AudioContainerFormat.MP4 -> extension in setOf("m4a", "mp4")
        AudioContainerFormat.FLAC -> extension == "flac"
        AudioContainerFormat.OGG -> extension in setOf("ogg", "opus")
        AudioContainerFormat.MP3 -> extension == "mp3"
        AudioContainerFormat.WEBM -> extension == "webm"
        AudioContainerFormat.WAV -> extension == "wav"
    }

    suspend fun tag(
        file: File,
        artist: String,
        title: String,
        album: String?,
        thumbnailUrl: String?,
        artworkBytes: ByteArray? = null,
    ): File = withContext(Dispatchers.IO) {
        val detectedFormat = validateAudioFile(file)
        val ext = file.extension.lowercase()
        if (detectedFormat !in TAG_SUPPORTED_FORMATS || !isExtensionCompatible(detectedFormat, ext)) {
            android.util.Log.i(
                TAG,
                "Skipping JAudioTagger for ${file.name} (detected=$detectedFormat, ext=$ext); file kept intact",
            )
            scanMediaFile(file)
            return@withContext file
        }

        val rawBytes = artworkBytes ?: if (!thumbnailUrl.isNullOrBlank()) {
            val upgradedUrl = com.ysiken.music.core.network.parser.highResThumbnail(thumbnailUrl)
            // WP-09 (sınıf 1): kapak indirmede CE yutulmaz; diğer hatalarda kapaksız etiketleme sürer.
            runCatching { innertubeClient.getBytes(upgradedUrl) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .getOrNull()
        } else null
        val bytes = rawBytes?.let { scaleArtworkIfNeeded(it) }

        // Stage 1 writes text tags + artwork; if the rewrite fails (jaudiotagger
        // offset bug on some files), stage 2 retries text-only so metadata survives.
        // Each attempt re-reads the pristine file and swaps in a temp file on success.
        val fullWrite = runCatching { writeTags(file, detectedFormat, artist, title, album, bytes) }
        if (fullWrite.isSuccess) {
            android.util.Log.i(TAG, "Successfully tagged: $title by $artist")
        } else if (bytes != null) {
            android.util.Log.w(TAG, "Artwork write failed (${fullWrite.exceptionOrNull()?.message}); retrying text-only tags")
            runCatching { writeTags(file, detectedFormat, artist, title, album, null) }
                .onFailure { android.util.Log.w(TAG, "Tagging error for $title (file kept intact): ${it.message}") }
                .onSuccess { android.util.Log.i(TAG, "Tagged without artwork: $title by $artist") }
        } else {
            android.util.Log.w(TAG, "Tagging error for $title (file kept intact): ${fullWrite.exceptionOrNull()?.message}")
        }
        file
    }

    private fun scanMediaFile(file: File) {
        runCatching {
            android.media.MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                null,
                null,
            )
        }
    }

    private fun scaleArtworkIfNeeded(rawBytes: ByteArray): ByteArray {
        return runCatching {
            val original = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
            val dim = minOf(original.width, original.height)
            val cropX = (original.width - dim) / 2
            val cropY = (original.height - dim) / 2
            val square = if (cropX > 0 || cropY > 0 || original.width != original.height) {
                android.graphics.Bitmap.createBitmap(original, cropX, cropY, dim, dim)
            } else original

            val scaled = if (dim != 500) {
                android.graphics.Bitmap.createScaledBitmap(square, 500, 500, true)
            } else square

            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
            if (scaled !== square && scaled !== original) scaled.recycle()
            if (square !== original) square.recycle()
            original.recycle()
            out.toByteArray()
        }.getOrDefault(rawBytes)
    }

    private fun writeTags(
        file: File,
        detectedFormat: AudioContainerFormat,
        artist: String,
        title: String,
        album: String?,
        artworkBytes: ByteArray?,
    ) {
        configureTagOptions()
        val ext = file.extension.lowercase()
        if (detectedFormat == AudioContainerFormat.MP4) {
            val audioFile = Mp4FileReader().read(file)
            val tag: Mp4Tag = (audioFile.tag as? Mp4Tag) ?: Mp4Tag().also { audioFile.tag = it }
            tag.setField(FieldKey.TITLE, title)
            tag.setField(FieldKey.ARTIST, artist)
            if (!album.isNullOrBlank()) tag.setField(FieldKey.ALBUM, album)

            if (artworkBytes != null && artworkBytes.isNotEmpty()) {
                runCatching { tag.deleteArtworkField() }
                val artwork: Artwork = AndroidArtwork().apply {
                    binaryData = artworkBytes
                    mimeType = "image/jpeg"
                    pictureType = 3
                }
                tag.setField(tag.createArtworkField(artwork.binaryData))
                android.util.Log.i(TAG, "Embedded HD album art (${artworkBytes.size} bytes)")
            }
            Mp4FileWriter().write(audioFile)
        } else {
            val useOggAlias = detectedFormat == AudioContainerFormat.OGG && ext == "opus"
            val audioFile = if (useOggAlias) {
                org.jaudiotagger.audio.AudioFileIO.readAs(file, "ogg")
            } else {
                org.jaudiotagger.audio.AudioFileIO.read(file)
            }
            val tag = audioFile.tag ?: audioFile.createDefaultTag().also { audioFile.tag = it }
            tag.setField(FieldKey.TITLE, title)
            tag.setField(FieldKey.ARTIST, artist)
            if (!album.isNullOrBlank()) tag.setField(FieldKey.ALBUM, album)

            if (artworkBytes != null && artworkBytes.isNotEmpty()) {
                runCatching { tag.deleteArtworkField() }
                when (tag) {
                    is org.jaudiotagger.tag.flac.FlacTag -> {
                        // Jaudiotagger 3.0.1 AndroidArtwork.setImageFromData() UnsupportedOperationException hatasını aş:
                        // MetadataBlockDataPicture doğrudan oluşturulup FlacTag'e eklenir (byte-level FLAC picture block).
                        val mbdp = org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture(
                            artworkBytes,
                            3, // Front cover
                            "image/jpeg",
                            "",
                            0,
                            0,
                            0,
                            0,
                        )
                        tag.addField(mbdp)
                        android.util.Log.i(TAG, "Embedded HD album art into FLAC (${artworkBytes.size} bytes)")
                    }
                    is org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag -> {
                        tag.setArtworkField(artworkBytes, "image/jpeg")
                        android.util.Log.i(TAG, "Embedded HD album art into Vorbis (${artworkBytes.size} bytes)")
                    }
                    else -> {
                        val artwork: Artwork = AndroidArtwork().apply {
                            binaryData = artworkBytes
                            mimeType = "image/jpeg"
                            pictureType = 3
                        }
                        tag.setField(artwork)
                        android.util.Log.i(TAG, "Embedded HD album art (${artworkBytes.size} bytes)")
                    }
                }
            }
            if (useOggAlias) {
                org.jaudiotagger.audio.AudioFileIO.writeAs(audioFile, "ogg")
            } else {
                audioFile.commit()
            }
        }
        scanMediaFile(file)
    }
}
