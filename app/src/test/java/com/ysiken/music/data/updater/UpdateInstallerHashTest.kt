package com.ysiken.music.data.updater

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** O1 — APK SHA-256 doğrulamasının çekirdek dalları. */
class UpdateInstallerHashTest {

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }

    @Test
    fun `sha256 matches plain and prefixed digests`() {
        val file = File.createTempFile("ysiken-update", ".apk")
        try {
            file.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
            val hash = sha256(file)
            assertTrue(UpdateInstaller.sha256Matches(file, hash))
            assertTrue(UpdateInstaller.sha256Matches(file, "sha256:$hash"))
            assertTrue(UpdateInstaller.sha256Matches(file, "SHA256:${hash.uppercase()}"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `sha256 rejects wrong, malformed and empty digests`() {
        val file = File.createTempFile("ysiken-update", ".apk")
        try {
            file.writeBytes(byteArrayOf(9, 8, 7))
            val hash = sha256(file)
            assertFalse(UpdateInstaller.sha256Matches(file, "0".repeat(64)))
            assertFalse(UpdateInstaller.sha256Matches(file, ""))
            assertFalse(UpdateInstaller.sha256Matches(file, "sha256:"))
            assertFalse(UpdateInstaller.sha256Matches(file, hash.dropLast(1)))
            assertFalse(UpdateInstaller.sha256Matches(file, hash + "0"))
            assertFalse(UpdateInstaller.sha256Matches(file, "zz" + hash.drop(2)))
        } finally {
            file.delete()
        }
    }
}
