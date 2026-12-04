package com.ysiken.music.data.updater

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * v1.0.3 O1 — güncelleme APK'sı SHA-256 doğrulamasının adversarial sınırları.
 *
 * Kurulum akışı Context/DownloadManager gerektirdiği için doğrudan
 * sürülemez; ancak digest karşılaştırıcısı `internal` olduğundan sınır
 * değerleri doğrudan hedeflenir. Amaç: digest eksik/bozuk/yanlış dosyaya
 * aitken ASLA kabul verilmemesi.
 */
class UpdateDigestAdversarialTest {

    private lateinit var file: File
    private lateinit var digestHex: String

    @Before
    fun setUp() {
        file = File.createTempFile("ysiken-update-digest-", ".apk").apply {
            writeBytes("ysiken-update-payload".toByteArray())
            deleteOnExit()
        }
        digestHex = sha256(file)
    }

    @After
    fun tearDown() {
        file.delete()
    }

    @Test
    fun `accepts lowercase and uppercase sha256 prefixes plus bare hex`() {
        assertTrue(UpdateInstaller.sha256Matches(file, "sha256:$digestHex"))
        assertTrue(UpdateInstaller.sha256Matches(file, "SHA256:$digestHex"))
        assertTrue(UpdateInstaller.sha256Matches(file, digestHex))
        assertTrue(UpdateInstaller.sha256Matches(file, "sha256:${digestHex.uppercase()}"))
    }

    @Test
    fun `rejects empty and malformed digests`() {
        assertFalse(UpdateInstaller.sha256Matches(file, ""))
        assertFalse(UpdateInstaller.sha256Matches(file, "   "))
        assertFalse(UpdateInstaller.sha256Matches(file, "sha256:"))
        assertFalse(UpdateInstaller.sha256Matches(file, "SHA256:"))
        assertFalse(UpdateInstaller.sha256Matches(file, "sha256"))
        // 64 karakter olmayan her uzunluk reddedilir (63/65 sınırları dahil).
        assertFalse(UpdateInstaller.sha256Matches(file, "sha256:${digestHex.take(63)}"))
        assertFalse(UpdateInstaller.sha256Matches(file, "sha256:${digestHex}0"))
        assertFalse(UpdateInstaller.sha256Matches(file, "sha256:${digestHex.dropLast(1)}ff"))
        assertFalse(UpdateInstaller.sha256Matches(file, "sha256:" + "g".repeat(64)))
        assertFalse(UpdateInstaller.sha256Matches(file, "sha256:" + "0".repeat(64)))
        // Prefix'ten önce boşluk: fail-closed (normalize edilmez).
        assertFalse(UpdateInstaller.sha256Matches(file, " sha256:$digestHex"))
    }

    @Test
    fun `rejects a digest that belongs to a different file`() {
        val other = File.createTempFile("ysiken-update-other-", ".apk").apply {
            writeBytes("different-bytes".toByteArray())
            deleteOnExit()
        }
        try {
            assertFalse(UpdateInstaller.sha256Matches(file, "sha256:${sha256(other)}"))
        } finally {
            other.delete()
        }
    }

    private fun sha256(target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        target.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
