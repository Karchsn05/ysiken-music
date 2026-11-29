// FIX-4/4: SongEntity SIMD serilestirmesi ve toplu UTF-8 yazimi
package com.ysiken.music.core.native
import com.ysiken.music.core.common.toSong

import android.util.Log
import com.ysiken.music.domain.model.Song
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * JNI Zero-Copy Bridge connecting Kotlin to libysiken_core.so.
 * Handles high-throughput SIMD fuzzy scoring and off-heap caching.
 */
object NativeBridge {

    private const val TAG = "NativeBridge"
    private const val INITIAL_BUFFER_CAPACITY = 64 * 1024 // 64 KB direct memory pool
    private const val MAX_RETAINED_BUFFER_CAPACITY = 128 * 1024 // 128 KB max retained thread-local buffer
    private const val MAX_RETAINED_INDEX_BUFFER_CAPACITY = 32 * 1024 // 32 KB max retained thread-local index buffer

    val isNativeAvailable: Boolean

    init {
        var loaded = false
        try {
            System.loadLibrary("ysiken_core")
            loaded = nativeInit()
            if (loaded) {
                Log.i(TAG, "ysiken_core loaded successfully. SIMD Backend: ${nativeGetSimdBackend()}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Native library load failed; falling back to Kotlin SearchRanker: ${t.message}")
            loaded = false
        }
        isNativeAvailable = loaded
    }

    // Thread-local DirectByteBuffer pool to prevent GC allocations
    private val threadLocalBuffer: ThreadLocal<ByteBuffer> = ThreadLocal.withInitial {
        ByteBuffer.allocateDirect(INITIAL_BUFFER_CAPACITY).order(ByteOrder.LITTLE_ENDIAN)
    }

    private val threadLocalIndexBuffer: ThreadLocal<ByteBuffer> = ThreadLocal.withInitial {
        ByteBuffer.allocateDirect(16 * 1024).order(ByteOrder.LITTLE_ENDIAN) // 4096 Int indices
    }

    /**
     * Scores and ranks candidate songs via native SIMD core.
     * Returns reordered list with zero object re-creation.
     */
    /**
     * Ranks List<SongEntity> via SIMD rankSongs with Turkish and accent normalization.
     * FIX-4/4: SongEntity→Song dönüşümü kaldırıldı (3.304 nesne tahsisi → 0)
     */
    fun rankSongEntities(query: String, entities: List<com.ysiken.music.core.database.SongEntity>): List<com.ysiken.music.core.database.SongEntity> {
        if (entities.isEmpty()) return entities
        if (query.isBlank()) return entities.distinctBy { it.videoId }
        if (!isNativeAvailable) {
            val songs = entities.map { it.toSong().copy(playCount = it.playCount) }
            val ranked = com.ysiken.music.data.search.SearchRanker.rankFallback(query, songs)
            return mapRankedSongsToEntities(ranked, entities)
        }
        return try {
            val idx = rankEntityIndices(query, entities)
            ArrayList<com.ysiken.music.core.database.SongEntity>(idx.size).apply { idx.forEach { add(entities[it]) } }
        } catch (t: Throwable) {
            Log.e(TAG, "rankEntityIndices failed, falling back: ${t.message}")
            // Yedek: eski yol
            val songs = entities.map { it.toSong().copy(playCount = it.playCount) }
            val ranked = rankSongs(query, songs)
            mapRankedSongsToEntities(ranked, entities)
        } finally {
            autoShrinkThreadLocalBuffers()
        }
    }

    private fun mapRankedSongsToEntities(
        ranked: List<Song>,
        entities: List<com.ysiken.music.core.database.SongEntity>,
    ): List<com.ysiken.music.core.database.SongEntity> {
        val firstEntityById = HashMap<String, com.ysiken.music.core.database.SongEntity>(entities.size)
        for (entity in entities) {
            if (entity.videoId !in firstEntityById) {
                firstEntityById[entity.videoId] = entity
            }
        }
        return ranked.mapNotNull { firstEntityById[it.videoId] }
    }

    /** FIX-4/4: Aracı Song nesnesi oluşturmadan indeksleri döndürür. */
    private fun rankEntityIndices(query: String, entities: List<com.ysiken.music.core.database.SongEntity>): IntArray {
        return try {
            val byteCount = serializeEntitiesToBuffer(entities)
            val inBuf = threadLocalBuffer.get()!!
            val requiredIndexCapacity = entities.size * 4
            var outBuf = threadLocalIndexBuffer.get()!!
            if (outBuf.capacity() < requiredIndexCapacity) {
                outBuf = ByteBuffer.allocateDirect(requiredIndexCapacity * 2).order(ByteOrder.LITTLE_ENDIAN)
                threadLocalIndexBuffer.set(outBuf)
            }
            outBuf.clear()
            val survivingCount = nativeRankBatch(
                query = query,
                inputBuffer = inBuf,
                inputSize = byteCount,
                outIndicesBuffer = outBuf,
            )
            if (survivingCount < 0) {
                Log.w(TAG, "nativeRankBatch returned error code $survivingCount")
                throw IllegalStateException("nativeRankBatch error: $survivingCount")
            }
            if (survivingCount == 0) return IntArray(0)
            outBuf.position(0)
            IntArray(survivingCount) { outBuf.getInt() }
        } finally {
            autoShrinkThreadLocalBuffers()
        }
    }

    /** FIX-4/4: SongEntity listesini doğrudan serileştirir — videoId, title, artist, playCount alanları kullanılır. */
    private fun serializeEntitiesToBuffer(entities: List<com.ysiken.music.core.database.SongEntity>): Int {
        var buf = threadLocalBuffer.get()!!
        buf.clear()
        val textBytesEstimate = entities.sumOf { (it.videoId.length + it.title.length + it.artist.length) * 3 + 32 }
        val requiredCapacity = 64 + (entities.size * 4) + textBytesEstimate
        if (buf.capacity() < requiredCapacity) {
            buf = ByteBuffer.allocateDirect(maxOf(requiredCapacity * 2, 64 * 1024)).order(ByteOrder.LITTLE_ENDIAN)
            threadLocalBuffer.set(buf)
        }
        val songCount = entities.size
        buf.putInt(0x4E4B5359) // Little-endian "YSKN"
        buf.putShort(1.toShort())
        buf.putShort(0.toShort())
        buf.putInt(songCount)
        buf.putInt(0)
        val offsetsPos = buf.position()
        buf.position(offsetsPos + songCount * 4)
        val recordsBase = buf.position()
        val offsets = IntArray(songCount)
        for (i in 0 until songCount) {
            val e = entities[i]
            offsets[i] = buf.position() - recordsBase
            val isTopic = e.artist.endsWith(" - Topic", ignoreCase = true) ||
                e.title.contains("- Topic", ignoreCase = true)
            var flags = if (isTopic) 1 else 0
            if (e.albumId?.startsWith("MPREb") == true || (!e.albumName.isNullOrBlank() && e.albumName.length > 1)) {
                flags = flags or (1 shl 1)
            }
            if (e.artistBrowseId?.startsWith("UC") == true) {
                flags = flags or (1 shl 2)
            }
            buf.putInt(flags)
            buf.putInt(e.durationSec.toInt().coerceAtLeast(0))
            buf.putLong(e.playCount.coerceAtLeast(0L))
            writeUtf8Direct(buf, e.videoId)
            writeUtf8Direct(buf, e.title)
            writeUtf8Direct(buf, e.artist)
        }
        val totalSize = buf.position()
        buf.position(offsetsPos)
        for (i in 0 until songCount) {
            buf.putInt(offsets[i])
        }
        buf.putInt(12, totalSize)
        buf.position(0)
        return totalSize
    }

    fun rankSongs(query: String, songs: List<Song>): List<Song> {
        if (!isNativeAvailable || songs.isEmpty()) {
            return com.ysiken.music.data.search.SearchRanker.rankFallback(query, songs)
        }

        return try {
            val indices = rankSongIndices(query, songs)
            if (indices.isEmpty()) {
                return emptyList()
            }

            val result = ArrayList<Song>(indices.size)
            for (origIdx in indices) {
                if (origIdx in songs.indices) {
                    result.add(songs[origIdx])
                }
            }
            result
        } catch (t: Throwable) {
            Log.e(TAG, "nativeRankBatch failed, falling back: ${t.message}")
            com.ysiken.music.data.search.SearchRanker.rankFallback(query, songs)
        } finally {
            autoShrinkThreadLocalBuffers()
        }
    }

    private fun rankSongIndices(query: String, songs: List<Song>): IntArray {
        return try {
            val byteCount = serializeSongsToBuffer(songs)
            val inBuf = threadLocalBuffer.get()!!
            val requiredIndexCapacity = songs.size * 4
            var outBuf = threadLocalIndexBuffer.get()!!
            if (outBuf.capacity() < requiredIndexCapacity) {
                outBuf = ByteBuffer.allocateDirect(requiredIndexCapacity * 2).order(ByteOrder.LITTLE_ENDIAN)
                threadLocalIndexBuffer.set(outBuf)
            }
            outBuf.clear()

            val survivingCount = nativeRankBatch(
                query = query,
                inputBuffer = inBuf,
                inputSize = byteCount,
                outIndicesBuffer = outBuf,
            )

            if (survivingCount < 0) {
                Log.w(TAG, "nativeRankBatch returned error code $survivingCount, falling back to Kotlin ranker")
                throw IllegalStateException("nativeRankBatch error: $survivingCount")
            }
            if (survivingCount == 0) {
                return IntArray(0)
            }

            outBuf.position(0)
            IntArray(survivingCount) { outBuf.getInt() }
        } finally {
            autoShrinkThreadLocalBuffers()
        }
    }

    /**
     * Serializes List<Song> into thread-local DirectByteBuffer in a single O(N) pass.
     */
    private fun serializeSongsToBuffer(songs: List<Song>): Int {
        var buf = threadLocalBuffer.get()!!
        buf.clear()

        // 1. Calculate required capacity with safe Unicode ceiling to prevent BufferOverflowException
        val textBytesEstimate = songs.sumOf { (it.videoId.length + it.title.length + it.artist.length) * 3 + 32 }
        val requiredCapacity = 64 + (songs.size * 4) + textBytesEstimate
        if (buf.capacity() < requiredCapacity) {
            buf = ByteBuffer.allocateDirect(maxOf(requiredCapacity * 2, 64 * 1024)).order(ByteOrder.LITTLE_ENDIAN)
            threadLocalBuffer.set(buf)
        }

        val songCount = songs.size
        buf.putInt(0x4E4B5359) // Little-endian "YSKN"
        buf.putShort(1.toShort()) // Version 1
        buf.putShort(0.toShort()) // Reserved flags
        buf.putInt(songCount)
        buf.putInt(0) // Total bytes placeholder (written at end)

        val offsetsPos = buf.position()
        // Atlama ofset tablosu (songCount * 4 bayt)
        buf.position(offsetsPos + songCount * 4)

        val recordsBase = buf.position()
        val offsets = IntArray(songCount)

        for (i in 0 until songCount) {
            val song = songs[i]
            offsets[i] = buf.position() - recordsBase

            var flags = 0
            val isTopic = song.artist.endsWith(" - Topic", ignoreCase = true) ||
                song.title.contains("- Topic", ignoreCase = true)
            if (isTopic) flags = flags or 1
            val isOfficialAlbum = song.albumId?.startsWith("MPREb") == true ||
                (!song.albumName.isNullOrBlank() && song.albumName.length > 1)
            if (isOfficialAlbum) flags = flags or (1 shl 1)
            if (song.artistBrowseId?.startsWith("UC") == true) flags = flags or (1 shl 2)
            if (song.kind.equals("Şarkı", ignoreCase = true) || song.kind.equals("Song", ignoreCase = true)) {
                flags = flags or (1 shl 3)
            }
            if (song.isVideo) flags = flags or (1 shl 4)

            buf.putInt(flags)
            buf.putInt(song.durationSec.toInt().coerceAtLeast(0))
            buf.putLong(song.playCount.coerceAtLeast(0L))

            writeUtf8Direct(buf, song.videoId)
            writeUtf8Direct(buf, song.title)
            writeUtf8Direct(buf, song.artist)
        }

        val totalSize = buf.position()

        // Rewind and fill offsets table
        buf.position(offsetsPos)
        for (i in 0 until songCount) {
            buf.putInt(offsets[i])
        }

        // Fill total bytes
        buf.putInt(12, totalSize)
        buf.position(0)
        return totalSize
    }

    private fun writeUtf8Direct(buf: ByteBuffer, text: String) {
        var byteCount = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.code < 0x80 -> byteCount++
                c.code < 0x800 -> byteCount += 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    byteCount += 4
                    i++
                }
                Character.isSurrogate(c) -> byteCount += 3
                else -> byteCount += 3
            }
            i++
        }
        require(byteCount <= 0xFFFF) { "Metin 64KB sinirini asamaz" }
        buf.putShort(byteCount.toShort())

        i = 0
        while (i < text.length) {
            val c = text[i]
            val codePoint = when {
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) ->
                    Character.toCodePoint(c, text[++i])
                Character.isSurrogate(c) -> 0xFFFD
                else -> c.code
            }
            when {
                codePoint < 0x80 -> buf.put(codePoint.toByte())
                codePoint < 0x800 -> {
                    buf.put((0xC0 or (codePoint shr 6)).toByte())
                    buf.put((0x80 or (codePoint and 0x3F)).toByte())
                }
                codePoint < 0x10000 -> {
                    buf.put((0xE0 or (codePoint shr 12)).toByte())
                    buf.put((0x80 or ((codePoint shr 6) and 0x3F)).toByte())
                    buf.put((0x80 or (codePoint and 0x3F)).toByte())
                }
                else -> {
                    buf.put((0xF0 or (codePoint shr 18)).toByte())
                    buf.put((0x80 or ((codePoint shr 12) and 0x3F)).toByte())
                    buf.put((0x80 or ((codePoint shr 6) and 0x3F)).toByte())
                    buf.put((0x80 or (codePoint and 0x3F)).toByte())
                }
            }
            i++
        }
    }

    private fun writeUtf8(buf: ByteBuffer, text: String) {
        writeUtf8Direct(buf, text)
    }

    /**
     * Generates Shazam signature URI via native Rust core with zero-copy DirectByteBuffer.
     * Returns null if native core is unavailable or processing fails (triggers pure Kotlin fallback).
     */
    fun generateShazamSignature(samples: ShortArray): String? {
        if (!isNativeAvailable || samples.isEmpty()) return null
        return try {
            val byteCount = samples.size * 2
            var buf = threadLocalBuffer.get()!!
            if (buf.capacity() < byteCount) {
                buf = ByteBuffer.allocateDirect(byteCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                threadLocalBuffer.set(buf)
            }
            buf.clear()
            buf.asShortBuffer().put(samples)
            buf.position(0)
            nativeGenerateShazamSignature(buf, samples.size)
        } catch (t: Throwable) {
            Log.e(TAG, "nativeGenerateShazamSignature failed: ${t.message}")
            null
        } finally {
            autoShrinkThreadLocalBuffers()
        }
    }

    /**
     * Parses base.js via zero-copy byte scanning in native Rust core.
     * Returns native PlayerScript handle (pointer) or 0L on failure.
     */
    fun parseCipherScript(jsBytes: ByteArray): Long {
        if (!isNativeAvailable || jsBytes.isEmpty()) return 0L
        return try {
            val buf = ByteBuffer.allocateDirect(jsBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(jsBytes)
            buf.position(0)
            nativeParseCipherScript(buf, jsBytes.size)
        } catch (t: Throwable) {
            Log.e(TAG, "nativeParseCipherScript failed: ${t.message}")
            0L
        }
    }

    /**
     * Applies decipher transform operations on scrambled signature in native memory.
     */
    fun decipher(scriptPtr: Long, scrambled: String): String? {
        if (!isNativeAvailable || scriptPtr == 0L || scrambled.isEmpty()) return null
        return try {
            nativeDecipher(scriptPtr, scrambled)
        } catch (t: Throwable) {
            Log.e(TAG, "nativeDecipher failed: ${t.message}")
            null
        }
    }

    /**
     * Reads signature timestamp (STS) from native PlayerScript handle.
     */
    fun getCipherSts(scriptPtr: Long): Int {
        if (!isNativeAvailable || scriptPtr == 0L) return 0
        return try {
            nativeCipherSts(scriptPtr)
        } catch (t: Throwable) {
            Log.e(TAG, "nativeCipherSts failed: ${t.message}")
            0
        }
    }

    /**
     * Frees native PlayerScript memory in Rust registry.
     */
    fun freeCipherScript(scriptPtr: Long): Boolean {
        if (!isNativeAvailable || scriptPtr == 0L) return false
        return try {
            nativeFreeCipherScript(scriptPtr)
        } catch (t: Throwable) {
            Log.e(TAG, "nativeFreeCipherScript failed: ${t.message}")
            false
        }
    }

    /**
     * Resolves obfuscated YouTube 'n' parameter via native cipher core.
     * Falls back to original string if native bridge is unavailable or an error occurs.
     */
    fun deobfuscateN(scrambled: String): String {
        if (!isNativeAvailable || scrambled.isEmpty()) return scrambled
        return try {
            nativeDeobfuscateN(scrambled)
        } catch (t: Throwable) {
            Log.w(TAG, "deobfuscateN failed: ${t.message}")
            scrambled
        }
    }


    /**
     * Extracts normalized peak waveform points (0.0..1.0) using ARM64 NEON SIMD.
     */
    fun extractWaveform(samples: ShortArray, chunkSize: Int): FloatArray? {
        if (!isNativeAvailable || samples.isEmpty() || chunkSize <= 0) return null
        return try {
            val byteCount = samples.size * 2
            var inBuf = threadLocalBuffer.get()!!
            if (inBuf.capacity() < byteCount) {
                inBuf = ByteBuffer.allocateDirect(byteCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                threadLocalBuffer.set(inBuf)
            }
            inBuf.clear()
            inBuf.asShortBuffer().put(samples)
            inBuf.position(0)

            val expectedPeaks = (samples.size + chunkSize - 1) / chunkSize
            val outBytes = expectedPeaks * 4
            var outBuf = threadLocalIndexBuffer.get()!!
            if (outBuf.capacity() < outBytes) {
                outBuf = ByteBuffer.allocateDirect(outBytes * 2).order(ByteOrder.LITTLE_ENDIAN)
                threadLocalIndexBuffer.set(outBuf)
            }
            outBuf.clear()

            val written = nativeExtractWaveform(
                samplesBuffer = inBuf,
                sampleCount = samples.size,
                chunkSize = chunkSize,
                outWaveformBuffer = outBuf,
            )

            if (written <= 0) return null
            val result = FloatArray(written)
            outBuf.position(0)
            outBuf.asFloatBuffer().get(result)
            result
        } catch (t: Throwable) {
            Log.e(TAG, "nativeExtractWaveform failed: ${t.message}")
            null
        } finally {
            autoShrinkThreadLocalBuffers()
        }
    }

    /**
     * Extracts dominant ARGB colors using ARM64 SIMD k-means.
     */
    fun extractPalette(pixels: IntArray, k: Int): IntArray? {
        if (!isNativeAvailable || pixels.isEmpty() || k <= 0) return null
        return try {
            val byteCount = pixels.size * 4
            var inBuf = threadLocalBuffer.get()!!
            if (inBuf.capacity() < byteCount) {
                inBuf = ByteBuffer.allocateDirect(byteCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                threadLocalBuffer.set(inBuf)
            }
            inBuf.clear()
            inBuf.asIntBuffer().put(pixels)
            inBuf.position(0)

            val outBytes = k * 4
            var outBuf = threadLocalIndexBuffer.get()!!
            if (outBuf.capacity() < outBytes) {
                outBuf = ByteBuffer.allocateDirect(outBytes * 2).order(ByteOrder.LITTLE_ENDIAN)
                threadLocalIndexBuffer.set(outBuf)
            }
            outBuf.clear()

            val written = nativeExtractPalette(
                pixelsBuffer = inBuf,
                pixelCount = pixels.size,
                k = k,
                outColorsBuffer = outBuf,
            )

            if (written <= 0) return null
            val result = IntArray(written)
            outBuf.position(0)
            outBuf.asIntBuffer().get(result)
            result
        } catch (t: Throwable) {
            Log.e(TAG, "nativeExtractPalette failed: ${t.message}")
            null
        } finally {
            autoShrinkThreadLocalBuffers()
        }
    }

    private fun autoShrinkThreadLocalBuffers() {
        // Büyük partiler / genişletmeler sonrası off-heap native bellek tutulmasını önlemek için auto-shrink
        val inBuf = threadLocalBuffer.get()
        if (inBuf != null && inBuf.capacity() > MAX_RETAINED_BUFFER_CAPACITY) {
            threadLocalBuffer.set(ByteBuffer.allocateDirect(INITIAL_BUFFER_CAPACITY).order(ByteOrder.LITTLE_ENDIAN))
        }
        val outBuf = threadLocalIndexBuffer.get()
        if (outBuf != null && outBuf.capacity() > MAX_RETAINED_INDEX_BUFFER_CAPACITY) {
            threadLocalIndexBuffer.set(ByteBuffer.allocateDirect(16 * 1024).order(ByteOrder.LITTLE_ENDIAN))
        }
    }

    // JNI Native Methods
    private external fun nativeInit(): Boolean
    private external fun nativeGetSimdBackend(): String
    private external fun nativeRankBatch(
        query: String,
        inputBuffer: ByteBuffer,
        inputSize: Int,
        outIndicesBuffer: ByteBuffer,
    ): Int
    external fun nativeStoreUpsert(inputBuffer: ByteBuffer, inputSize: Int): Int
    external fun nativeStoreCount(): Int
    external fun nativeStoreClear()

    private external fun nativeGenerateShazamSignature(
        samplesBuffer: ByteBuffer,
        sampleCount: Int,
    ): String?
    private external fun nativeParseCipherScript(
        jsBytes: ByteBuffer,
        jsLen: Int,
    ): Long
    private external fun nativeDecipher(
        scriptPtr: Long,
        scrambled: String,
    ): String?
    private external fun nativeCipherSts(
        scriptPtr: Long,
    ): Int
    private external fun nativeFreeCipherScript(
        scriptPtr: Long,
    ): Boolean
    private external fun nativeDeobfuscateN(scrambled: String): String

    private external fun nativeExtractWaveform(
        samplesBuffer: ByteBuffer,
        sampleCount: Int,
        chunkSize: Int,
        outWaveformBuffer: ByteBuffer,
    ): Int
    private external fun nativeExtractPalette(
        pixelsBuffer: ByteBuffer,
        pixelCount: Int,
        k: Int,
        outColorsBuffer: ByteBuffer,
    ): Int
}
