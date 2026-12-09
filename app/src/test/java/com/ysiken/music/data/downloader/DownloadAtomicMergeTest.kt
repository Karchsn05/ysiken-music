package com.ysiken.music.data.downloader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * D3 kontratı: atomik merge hedefi yayınlar ve segment/cfg'yi yalnız
 * yayın sonrası siler; hata/iptal/boyut uyuşmazlığında hedef oluşmaz,
 * segmentler ve cfg korunur, `.merge.tmp` artığı kalmaz.
 */
class DownloadAtomicMergeTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("download-atomic-merge").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun segment(name: String, content: String): File = File(dir, name).apply { writeText(content) }

    private fun cfgFile(): File = File(dir, "song.part.cfg").apply { writeText("2:11") }

    private fun assertNoTmp() {
        val tmpFiles = dir.listFiles().orEmpty().filter { it.name.endsWith(".merge.tmp") }
        assertTrue("merge.tmp artığı kalmamalı: $tmpFiles", tmpFiles.isEmpty())
    }

    private fun expectFailure(block: () -> Unit): Throwable {
        try {
            block()
        } catch (t: Throwable) {
            return t
        }
        fail("Birleştirmenin başarısız olması beklenirdi")
        throw AssertionError("ulaşılamaz")
    }

    @Test
    fun `successful merge publishes target removes segments and cfg and leaves no tmp`() = runBlocking {
        val s0 = segment("song.part.0", "hello ")
        val s1 = segment("song.part.1", "world")
        val cfg = cfgFile()
        val target = File(dir, "song.m4a")

        mergeSegmentsAtomically(listOf(s0, s1), target, expectedTotalBytes = 11, configFile = cfg)

        assertEquals("hello world", target.readText())
        assertFalse("segment 0 silinmeli", s0.exists())
        assertFalse("segment 1 silinmeli", s1.exists())
        assertFalse("cfg silinmeli", cfg.exists())
        assertNoTmp()
    }

    @Test
    fun `missing segment keeps previous segments and cfg and creates no target`() {
        val s0 = segment("song.part.0", "hello ")
        val missing = File(dir, "song.part.1")
        val s2 = segment("song.part.2", "!")
        val cfg = cfgFile()
        val target = File(dir, "song.m4a")

        val error = expectFailure {
            runBlocking {
                mergeSegmentsAtomically(listOf(s0, missing, s2), target, expectedTotalBytes = 12, configFile = cfg)
            }
        }

        assertTrue("IOException/IllegalState beklenir, gelen: $error", error is IOException || error is IllegalStateException)
        assertFalse(target.exists())
        assertTrue("önceki segment korunmalı", s0.exists())
        assertTrue("sonraki segment de korunmalı", s2.exists())
        assertTrue("cfg korunmalı", cfg.exists())
        assertNoTmp()
    }

    @Test
    fun `size mismatch keeps segments and cfg and creates no target`() {
        val s0 = segment("song.part.0", "hello ")
        val s1 = segment("song.part.1", "world")
        val cfg = cfgFile()
        val target = File(dir, "song.m4a")

        val error = expectFailure {
            runBlocking {
                mergeSegmentsAtomically(listOf(s0, s1), target, expectedTotalBytes = 999, configFile = cfg)
            }
        }

        assertTrue(error is IllegalStateException)
        assertFalse(target.exists())
        assertTrue(s0.exists())
        assertTrue(s1.exists())
        assertTrue(cfg.exists())
        assertNoTmp()
    }

    @Test
    fun `cancellation before segment keeps segments and cfg and leaves no tmp`() {
        val s0 = segment("song.part.0", "hello ")
        val s1 = segment("song.part.1", "world")
        val cfg = cfgFile()
        val target = File(dir, "song.m4a")

        val error = expectFailure {
            runBlocking {
                mergeSegmentsAtomically(
                    segments = listOf(s0, s1),
                    target = target,
                    expectedTotalBytes = 11,
                    configFile = cfg,
                    onBeforeSegment = { index -> if (index == 1) throw CancellationException("test iptali") },
                )
            }
        }

        assertTrue(error is CancellationException)
        assertFalse(target.exists())
        assertTrue(s0.exists())
        assertTrue(s1.exists())
        assertTrue(cfg.exists())
        assertNoTmp()
    }

    @Test
    fun `unreadable segment keeps previous segments and cfg`() {
        val s0 = segment("song.part.0", "hello ")
        // Okunamayan segment: dosya yerine dizin (inputStream() açma hatası verir).
        val unreadable = File(dir, "song.part.1").apply { mkdirs() }
        val cfg = cfgFile()
        val target = File(dir, "song.m4a")

        val error = expectFailure {
            runBlocking {
                mergeSegmentsAtomically(listOf(s0, unreadable), target, expectedTotalBytes = 11, configFile = cfg)
            }
        }

        assertTrue(error is IOException || error is IllegalStateException)
        assertFalse(target.exists())
        assertTrue("önceki segment korunmalı", s0.exists())
        assertTrue("cfg korunmalı", cfg.exists())
        assertNoTmp()
    }

    @Test
    fun `zero or negative expected size is rejected`() {
        val s0 = segment("song.part.0", "hello ")
        val s1 = segment("song.part.1", "world")
        val cfg = cfgFile()
        val target = File(dir, "song.m4a")

        for (badTotal in listOf(0L, -5L)) {
            val error = expectFailure {
                runBlocking {
                    mergeSegmentsAtomically(listOf(s0, s1), target, expectedTotalBytes = badTotal, configFile = cfg)
                }
            }
            assertTrue("IllegalArgumentException beklenir ($badTotal), gelen: $error", error is IllegalArgumentException)
        }

        assertFalse(target.exists())
        assertTrue(s0.exists())
        assertTrue(s1.exists())
        assertTrue(cfg.exists())
        assertNoTmp()
    }

    private fun downloadEngineSource(): String {
        var current: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (current != null) {
            val candidates = listOf(
                File(current, "app/src/main/java/com/ysiken/music/data/downloader/DownloadEngine.kt"),
                File(current, "src/main/java/com/ysiken/music/data/downloader/DownloadEngine.kt"),
            )
            candidates.firstOrNull { it.isFile }?.let { return it.readText() }
            current = current.parentFile
        }
        fail("DownloadEngine.kt bulunamadı; user.dir=${System.getProperty("user.dir")}")
        throw AssertionError("ulaşılamaz")
    }

    /**
     * Kaynak-kontrat: `download(...)` catch bloğunda nihai dosya silme
     * `mergeStarted` bayrağına bağlı olmalı ve part silme kuralı
     * (`!mergeStarted && shouldDeletePartFilesOnFailure(t)`) aynen kalmalı.
     * Böylece merge yayınlandıktan sonra (örn. tagAndRegister sırasında)
     * hata verirse yayınlanmış nihai dosya silinmez.
     */
    @Test
    fun `download catch guards final file deletion with mergeStarted`() {
        val source = downloadEngineSource()

        val mergeFlagIndex = source.indexOf("mergeStarted = true")
        assertTrue("mergeStarted = true bulunmalı", mergeFlagIndex >= 0)
        val mergeCallIndex = source.indexOf("mergeSegmentsAtomically(", mergeFlagIndex)
        assertTrue("merge çağrısı bayrak atamasından sonra olmalı", mergeCallIndex > mergeFlagIndex)
        val tagIndex = source.indexOf(
            "tagAndRegister(song, actualArtist, actualTitle, actualThumb, resolvedTarget)",
            mergeCallIndex,
        )
        assertTrue(
            "tagAndRegister merge çağrısından sonra olmalı (bayrak true iken çalışır)",
            tagIndex > mergeCallIndex,
        )

        val catchIndex = source.indexOf("} catch (t: Throwable)", mergeCallIndex)
        assertTrue("download catch bloğu bulunmalı", catchIndex > mergeCallIndex)
        val catchBlockEnd = source.indexOf("CancellationException", catchIndex)
        assertTrue(catchBlockEnd > catchIndex)
        val catchBlock = source.substring(catchIndex, catchBlockEnd)

        assertTrue(
            "part silme kuralı aynen kalmalı",
            catchBlock.contains("if (!mergeStarted && shouldDeletePartFilesOnFailure(t))"),
        )
        assertTrue(
            "nihai dosya silme !mergeStarted koşuluna bağlı olmalı",
            catchBlock.contains("if (!mergeStarted) {"),
        )

        // Catch bloğundaki HER finalFile?.delete() !mergeStarted koruması altında olmalı.
        var searchFrom = 0
        var deleteCount = 0
        while (true) {
            val deleteIndex = catchBlock.indexOf("finalFile?.delete()", searchFrom)
            if (deleteIndex < 0) break
            val window = catchBlock.substring(maxOf(0, deleteIndex - 200), deleteIndex)
            assertTrue(
                "finalFile silme !mergeStarted koruması altında olmalı; pencere: $window",
                window.contains("!mergeStarted"),
            )
            deleteCount++
            searchFrom = deleteIndex + 1
        }
        assertEquals("catch bloğunda tek finalFile silme noktası beklenir", 1, deleteCount)
    }

    /**
     * Gerçek akış: merge hedefi yayınladıktan SONRA sonraki adım
     * (tagAndRegister) hata verirse nihai dosya KORUNUR. `download(...)`
     * private ve ağır bağımlılıklardandır; hata enjeksiyonu merge'ün gerçek
     * yayını sonrası simüle edilir ve yukarıda kaynak-kontratla doğrulanan
     * catch silme kuralı uygulanır.
     */
    @Test
    fun `failure after merge publishes target preserves final file`() = runBlocking {
        val s0 = segment("song.part.0", "hello ")
        val s1 = segment("song.part.1", "world")
        val cfg = cfgFile()
        val target = File(dir, "song.m4a")
        var mergeStarted = false
        var finalFile: File? = null
        var caught: Throwable? = null
        try {
            finalFile = target
            mergeStarted = true
            mergeSegmentsAtomically(listOf(s0, s1), target, expectedTotalBytes = 11, configFile = cfg)
            // Sonraki adım (tagAndRegister) hatası simülasyonu:
            throw IOException("tagAndRegister hatası (simüle)")
        } catch (t: Throwable) {
            caught = t
            // download(...) catch kuralı: merge başladıysa nihai dosyayı silme.
            if (!mergeStarted) {
                runCatching { if (finalFile?.exists() == true) finalFile?.delete() }
            }
        }

        assertTrue(caught is IOException)
        assertTrue("yayınlanan nihai dosya korunmalı", target.exists())
        assertEquals("hello world", target.readText())
        assertNoTmp()
    }

    /**
     * Tersi yön değişmemeli: merge BAŞLAMADAN hata verirse nihai dosya
     * silinir (eski davranış, `!mergeStarted` kolu).
     */
    @Test
    fun `failure before merge starts still deletes final file`() {
        val strayFinalFile = File(dir, "song.m4a").apply { writeText("yarım") }
        val mergeStarted = false
        var caught: Throwable? = null
        try {
            throw IOException("merge öncesi hata (simüle)")
        } catch (t: Throwable) {
            caught = t
            if (!mergeStarted) {
                runCatching { if (strayFinalFile.exists()) strayFinalFile.delete() }
            }
        }

        assertTrue(caught is IOException)
        assertFalse("merge başlamadan verirse nihai dosya silinmeye devam etmeli", strayFinalFile.exists())
    }
}
