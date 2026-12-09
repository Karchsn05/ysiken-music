package com.ysiken.music.data.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class UpdateInstallerTest {

    private lateinit var context: Context
    private lateinit var updatesDir: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        updatesDir = UpdateApkDownloader.updatesDir(context)
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        updatesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    // ─────────── Pure verifySigningCertificates (WP-03) ───────────

    @Test
    fun `debug build matches identical signers and rejects mismatch or empty`() {
        assertTrue(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf("debug_cert"),
                apkHistoryCerts = emptySet(),
                installedCerts = setOf("DEBUG_CERT"),
                isDebugBuild = true,
                sdkInt = 34,
            ),
        )
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf("other_cert"),
                apkHistoryCerts = emptySet(),
                installedCerts = setOf("debug_cert"),
                isDebugBuild = true,
                sdkInt = 34,
            ),
        )
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = emptySet(),
                apkHistoryCerts = emptySet(),
                installedCerts = setOf("debug_cert"),
                isDebugBuild = true,
                sdkInt = 34,
            ),
        )
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf("debug_cert"),
                apkHistoryCerts = emptySet(),
                installedCerts = emptySet(),
                isDebugBuild = true,
                sdkInt = 34,
            ),
        )
    }

    @Test
    fun `release api 26 and 27 v2 signing matches exact cert and rejects mismatch`() {
        val oldV2 = "aaaa".repeat(16)
        assertTrue(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf(oldV2),
                apkHistoryCerts = emptySet(),
                installedCerts = setOf(oldV2),
                isDebugBuild = false,
                sdkInt = 26,
            ),
        )
        assertTrue(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf(oldV2),
                apkHistoryCerts = emptySet(),
                installedCerts = setOf(oldV2),
                isDebugBuild = false,
                sdkInt = 27,
            ),
        )
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf("bbbb".repeat(16)),
                apkHistoryCerts = emptySet(),
                installedCerts = setOf(oldV2),
                isDebugBuild = false,
                sdkInt = 27,
            ),
        )
    }

    @Test
    fun `release api 28 plus accepts pinned cert and valid v3 lineage rotation`() {
        val pin = UpdateInstaller.EXPECTED_RELEASE_CERT_SHA256
        val oldKey = "1111".repeat(16)

        // Zaten yeni anahtar kuruluysa kabul.
        assertTrue(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf(pin),
                apkHistoryCerts = emptySet(),
                installedCerts = setOf(pin),
                isDebugBuild = false,
                sdkInt = 28,
            ),
        )

        // Eski anahtar kurulu ve APK v3 signingCertificateHistory içinde taşıyorsa kabul.
        assertTrue(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf(pin),
                apkHistoryCerts = setOf(oldKey, pin),
                installedCerts = setOf(oldKey),
                isDebugBuild = false,
                sdkInt = 34,
            ),
        )
    }

    @Test
    fun `release api 28 plus rejects missing pin, missing lineage history, multi-signer, and empty certs`() {
        val pin = UpdateInstaller.EXPECTED_RELEASE_CERT_SHA256
        val oldKey = "1111".repeat(16)
        val rogueKey = "2222".repeat(16)

        // Eski anahtar yalnız başına yeni pin olmadan API 28+'ta reddedilir.
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf(oldKey),
                apkHistoryCerts = setOf(oldKey),
                installedCerts = setOf(oldKey),
                isDebugBuild = false,
                sdkInt = 28,
            ),
        )

        // Kurulu sertifika lineage history içinde yoksa reddedilir.
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf(pin),
                apkHistoryCerts = setOf(rogueKey, pin),
                installedCerts = setOf(oldKey),
                isDebugBuild = false,
                sdkInt = 33,
            ),
        )

        // Multi-signer API 28+ pin kontrolünde reddedilir.
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = setOf(pin, rogueKey),
                apkHistoryCerts = setOf(oldKey, pin),
                installedCerts = setOf(pin),
                isDebugBuild = false,
                sdkInt = 33,
            ),
        )

        // Boş kümeler asla vacuously geçmez.
        assertFalse(
            UpdateInstaller.verifySigningCertificates(
                apkCurrentCerts = emptySet(),
                apkHistoryCerts = setOf(oldKey, pin),
                installedCerts = emptySet(),
                isDebugBuild = false,
                sdkInt = 33,
            ),
        )
    }

    // ─────────── Robolectric installApk & Permission Flow (WP-02 / WP-03) ───────────

    @Test
    fun `installPermissionSettingsIntent targets own package`() {
        val intent = UpdateInstaller.installPermissionSettingsIntent(context)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals(Uri.parse("package:${context.packageName}"), intent.data)
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }

    @Test
    fun `bad sha256 deletes apk and returns VerificationFailed`() {
        val apkFile = File(updatesDir, "update.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        val result = UpdateInstaller.installApk(
            context = context,
            apkFile = apkFile,
            expectedSha256 = "sha256:${"0".repeat(64)}",
            canInstall = { true },
            inspectArchive = { _, _ -> validMatchingSignatures() },
        )

        assertTrue(result is InstallResult.VerificationFailed)
        assertFalse("Corrupt/mismatched APK must be deleted", apkFile.exists())
    }

    @Test
    fun `missing sha256 deletes apk and returns VerificationFailed`() {
        val apkFile = File(updatesDir, "update.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        val result = UpdateInstaller.installApk(
            context = context,
            apkFile = apkFile,
            expectedSha256 = null,
            canInstall = { true },
            inspectArchive = { _, _ -> validMatchingSignatures() },
        )

        assertTrue(result is InstallResult.VerificationFailed)
        assertFalse(apkFile.exists())
    }

    @Test
    fun `bad signature deletes apk and returns VerificationFailed`() {
        val payload = byteArrayOf(10, 20, 30, 40)
        val apkFile = File(updatesDir, "update.apk").apply { writeBytes(payload) }

        val result = UpdateInstaller.installApk(
            context = context,
            apkFile = apkFile,
            expectedSha256 = "sha256:${sha256Hex(payload)}",
            canInstall = { true },
            inspectArchive = { _, _ ->
                ArchiveSignatures(
                    apkCurrentCerts = setOf("attacker"),
                    apkHistoryCerts = emptySet(),
                    installedCerts = setOf("legit"),
                )
            },
        )

        assertTrue(result is InstallResult.VerificationFailed)
        assertFalse("Untrusted signature APK must be deleted", apkFile.exists())
    }

    @Test
    fun `apk outside updatesDir returns LaunchFailed without deleting external file`() {
        val outsideFile = File(context.cacheDir, "outside.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val result = UpdateInstaller.installApk(
                context = context,
                apkFile = outsideFile,
                expectedSha256 = "sha256:${sha256Hex(byteArrayOf(1, 2, 3))}",
                canInstall = { true },
                inspectArchive = { _, _ -> validMatchingSignatures() },
            )
            assertTrue(result is InstallResult.LaunchFailed)
            assertTrue(outsideFile.exists())
        } finally {
            outsideFile.delete()
        }
    }

    @Test
    fun `missing install permission keeps verified apk and opens settings for own package`() {
        val payload = byteArrayOf(5, 6, 7, 8)
        val apkFile = File(updatesDir, "verified.apk").apply { writeBytes(payload) }
        val launchedIntents = mutableListOf<Intent>()

        val result = UpdateInstaller.installApk(
            context = context,
            apkFile = apkFile,
            expectedSha256 = "sha256:${sha256Hex(payload)}",
            canInstall = { false },
            inspectArchive = { _, _ -> validMatchingSignatures() },
            launchIntent = { _, intent -> launchedIntents += intent },
        )

        assertTrue(result is InstallResult.PermissionRequired)
        assertEquals(apkFile.canonicalFile, (result as InstallResult.PermissionRequired).apkFile.canonicalFile)
        assertTrue("Verified APK must be preserved while user grants install permission", apkFile.exists())
        assertEquals(1, launchedIntents.size)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, launchedIntents.single().action)
        assertEquals(Uri.parse("package:${context.packageName}"), launchedIntents.single().data)
    }

    @Test
    fun `granted install permission launches ACTION_VIEW with updates FileProvider URI and read grant`() {
        val payload = byteArrayOf(9, 10, 11, 12)
        val apkFile = File(updatesDir, "verified-install.apk").apply { writeBytes(payload) }
        val launchedIntents = mutableListOf<Intent>()

        val result = UpdateInstaller.installApk(
            context = context,
            apkFile = apkFile,
            expectedSha256 = "sha256:${sha256Hex(payload)}",
            canInstall = { true },
            inspectArchive = { _, _ -> validMatchingSignatures() },
            uriForFile = { ctx, file ->
                Uri.parse("content://${ctx.packageName}.updates/updates/${file.name}")
            },
            launchIntent = { _, intent -> launchedIntents += intent },
        )

        assertEquals(InstallResult.Launched, result)
        assertEquals(1, launchedIntents.size)
        val installIntent = launchedIntents.single()
        assertEquals(Intent.ACTION_VIEW, installIntent.action)
        assertEquals("${context.packageName}.updates", installIntent.data?.authority)
        assertEquals("application/vnd.android.package-archive", installIntent.type)
        assertTrue((installIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertTrue((installIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((installIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
    }

    private fun validMatchingSignatures(): ArchiveSignatures =
        ArchiveSignatures(
            apkCurrentCerts = setOf(UpdateInstaller.EXPECTED_RELEASE_CERT_SHA256),
            apkHistoryCerts = emptySet(),
            installedCerts = setOf(UpdateInstaller.EXPECTED_RELEASE_CERT_SHA256),
        )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
