package com.ysiken.music.data.downloader

import com.ysiken.music.core.network.OfflineException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class DownloadByteResumeContractTest {

    @Test
    fun `shouldDeletePartFilesOnFailure returns true only for CancellationException`() {
        assertTrue(shouldDeletePartFilesOnFailure(CancellationException("User cancelled")))
        assertTrue(shouldDeletePartFilesOnFailure(object : CancellationException("Subclassed cancel") {}))
    }

    @Test
    fun `shouldDeletePartFilesOnFailure returns false for network and IO failures to preserve byte-resume`() {
        assertFalse(shouldDeletePartFilesOnFailure(IOException("Connection reset by peer")))
        assertFalse(shouldDeletePartFilesOnFailure(SocketTimeoutException("Read timed out")))
        assertFalse(shouldDeletePartFilesOnFailure(OfflineException()))
        assertFalse(shouldDeletePartFilesOnFailure(IllegalStateException("Stream error")))
    }

    @Test
    fun `computeOfflineMixSelection selects candidates within remaining quota`() {
        val candidates = listOf("song1", "song2", "song3", "song4", "song5")
        val mb = 1024L * 1024L

        // 12 MB kota, 0 MB kullanım, parça başı 4 MB -> 3 şarkı seçilmeli
        val selected = computeOfflineMixSelection(
            candidates = candidates,
            quotaBytes = 12L * mb,
            currentUsedBytes = 0L,
            estimatedSongBytes = 4L * mb,
        )
        assertEquals(listOf("song1", "song2", "song3"), selected)
    }

    @Test
    fun `computeOfflineMixSelection respects currentUsedBytes and returns empty when quota exceeded`() {
        val candidates = listOf("song1", "song2", "song3")
        val mb = 1024L * 1024L

        // 20 MB kota, 15 MB mevcut kullanım -> kalan 5 MB -> 1 şarkı (4 MB)
        val oneLeft = computeOfflineMixSelection(
            candidates = candidates,
            quotaBytes = 20L * mb,
            currentUsedBytes = 15L * mb,
            estimatedSongBytes = 4L * mb,
        )
        assertEquals(listOf("song1"), oneLeft)

        // Kota zaten dolu veya aşılmış -> boş liste
        val exhausted = computeOfflineMixSelection(
            candidates = candidates,
            quotaBytes = 20L * mb,
            currentUsedBytes = 22L * mb,
            estimatedSongBytes = 4L * mb,
        )
        assertTrue(exhausted.isEmpty())
    }

    @Test
    fun `computeOfflineMixSelection reserves quota for pending songs and does not enqueue them twice`() {
        val candidates = listOf("pending", "next", "last")
        val mb = 1024L * 1024L

        val selected = computeOfflineMixSelection(
            candidates = candidates,
            quotaBytes = 12L * mb,
            currentUsedBytes = 4L * mb,
            estimatedSongBytes = 4L * mb,
            pendingCandidates = listOf("pending"),
        )

        assertEquals(listOf("next"), selected)
    }

    @Test
    fun `shouldInvalidatePartFiles returns false when config matches and part indices are valid`() {
        assertFalse(
            shouldInvalidatePartFiles(
                numStreams = 3,
                totalBytes = 9_000_000L,
                savedConfig = "3:9000000",
                existingPartIndices = listOf(0, 1, 2),
            )
        )
        assertFalse(
            shouldInvalidatePartFiles(
                numStreams = 2,
                totalBytes = 5_000_000L,
                savedConfig = "2:5000000",
                existingPartIndices = listOf(0),
            )
        )
        assertFalse(
            shouldInvalidatePartFiles(
                numStreams = 2,
                totalBytes = 5_000_000L,
                savedConfig = null,
                existingPartIndices = emptyList(),
            )
        )
    }

    @Test
    fun `shouldInvalidatePartFiles returns true when stream count or total bytes change to prevent offset drift`() {
        // Stream sayısı değiştiğinde (ör. 2 -> 3) eski parçalar geçersiz kılınmalı
        assertTrue(
            shouldInvalidatePartFiles(
                numStreams = 3,
                totalBytes = 9_000_000L,
                savedConfig = "2:9000000",
                existingPartIndices = listOf(0, 1),
            )
        )
        // Boyut değiştiğinde eski parçalar geçersiz kılınmalı
        assertTrue(
            shouldInvalidatePartFiles(
                numStreams = 2,
                totalBytes = 6_000_000L,
                savedConfig = "2:5000000",
                existingPartIndices = listOf(0, 1),
            )
        )
        // Kaydedilmiş config yokken yetim parçalar varsa geçersiz kılınmalı
        assertTrue(
            shouldInvalidatePartFiles(
                numStreams = 2,
                totalBytes = 5_000_000L,
                savedConfig = null,
                existingPartIndices = listOf(0),
            )
        )
        // Parça indeksi sınır dışındaysa geçersiz kılınmalı
        assertTrue(
            shouldInvalidatePartFiles(
                numStreams = 2,
                totalBytes = 5_000_000L,
                savedConfig = "2:5000000",
                existingPartIndices = listOf(0, 2),
            )
        )
    }
}
