package com.ysiken.music.adversarial

import com.ysiken.music.testutil.ProjectPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * v1.0.3 sertleştirme turu — yedek/aktarım dışlamaları, private güncelleme
 * dizini ve katman sınırı için statik (kaynak okuyan) adversarial kontroller.
 */
class V103StaticConfigAdversarialTest {

    // ─────────────────────────── 1. Yedek / cihaz aktarımı ───────────────────────────

    @Test
    fun `webview cookies are excluded from cloud backup and device transfer`() {
        val legacyBackup = excludes(
            ProjectPaths.appFile("src/main/res/xml/backup_rules.xml"),
        )
        val cloud = excludes(
            ProjectPaths.appFile("src/main/res/xml/data_extraction_rules.xml"),
            scope = "cloud-backup",
        )
        val transfer = excludes(
            ProjectPaths.appFile("src/main/res/xml/data_extraction_rules.xml"),
            scope = "device-transfer",
        )

        assertTrue(
            "backup_rules.xml must exclude root/app_webview/",
            ("root" to "app_webview/") in legacyBackup,
        )
        assertTrue(
            "cloud-backup must exclude root/app_webview/",
            ("root" to "app_webview/") in cloud,
        )
        assertTrue(
            "device-transfer must exclude root/app_webview/",
            ("root" to "app_webview/") in transfer,
        )
    }

    @Test
    fun `auth and vk token blobs are excluded from every extraction channel`() {
        val legacyBackup = excludes(ProjectPaths.appFile("src/main/res/xml/backup_rules.xml"))
        val cloud = excludes(
            ProjectPaths.appFile("src/main/res/xml/data_extraction_rules.xml"),
            scope = "cloud-backup",
        )
        val transfer = excludes(
            ProjectPaths.appFile("src/main/res/xml/data_extraction_rules.xml"),
            scope = "device-transfer",
        )

        for (excluded in listOf(
            "sharedpref" to "ysiken_auth_secure.xml",
            "sharedpref" to "ysiken_vk_secure.xml",
            "file" to "auth/",
        )) {
            assertTrue("legacy backup missing $excluded", excluded in legacyBackup)
            assertTrue("cloud backup missing $excluded", excluded in cloud)
            assertTrue("device transfer missing $excluded", excluded in transfer)
        }
    }

    // ─────────────────────────── 2. Güncelleme dosya yolu & Manifest ───────────────────────────

    @Test
    fun `update FileProvider exposes only the app-private updates directory`() {
        val document = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(ProjectPaths.appFile("src/main/res/xml/update_paths.xml"))

        val filesPaths = document.getElementsByTagName("files-path")
        assertEquals("exactly one files-path entry expected", 1, filesPaths.length)
        val element = filesPaths.item(0) as Element
        assertEquals("updates", element.getAttribute("name"))
        assertEquals("updates/", element.getAttribute("path"))

        // Ortak/dış depolama, önbellek veya kök dosya sistemi açılmamalı:
        // WP-01/WP-02 sonrası APK yalnız doğrulanmış internal filesDir/updates/ dizininden kurulur.
        for (forbidden in listOf("external-files-path", "external-path", "root-path", "cache-path")) {
            assertFalse(
                "update_paths.xml must not expose <$forbidden>",
                document.getElementsByTagName(forbidden).length > 0,
            )
        }
    }

    @Test
    fun `updates directory is excluded from backup and device transfer`() {
        val legacyBackup = excludes(ProjectPaths.appFile("src/main/res/xml/backup_rules.xml"))
        val cloud = excludes(
            ProjectPaths.appFile("src/main/res/xml/data_extraction_rules.xml"),
            scope = "cloud-backup",
        )
        val transfer = excludes(
            ProjectPaths.appFile("src/main/res/xml/data_extraction_rules.xml"),
            scope = "device-transfer",
        )

        val updatesExclude = "file" to "updates/"
        assertTrue("backup_rules.xml must exclude file/updates/", updatesExclude in legacyBackup)
        assertTrue("cloud-backup must exclude file/updates/", updatesExclude in cloud)
        assertTrue("device-transfer must exclude file/updates/", updatesExclude in transfer)
    }

    @Test
    fun `manifest declares UpdateDownloadService as dataSync FGS and omits UpdateInstallReceiver`() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder()
            .parse(ProjectPaths.appFile("src/main/AndroidManifest.xml"))

        val services = document.getElementsByTagName("service")
        var updateService: Element? = null
        for (i in 0 until services.length) {
            val el = services.item(i) as Element
            if (el.getAttributeNS(androidNs, "name") == ".service.UpdateDownloadService") {
                updateService = el
                break
            }
        }
        assertTrue("AndroidManifest.xml must declare .service.UpdateDownloadService", updateService != null)
        assertEquals("false", updateService!!.getAttributeNS(androidNs, "exported"))
        assertEquals("dataSync", updateService.getAttributeNS(androidNs, "foregroundServiceType"))

        val receivers = document.getElementsByTagName("receiver")
        for (i in 0 until receivers.length) {
            val el = receivers.item(i) as Element
            val name = el.getAttributeNS(androidNs, "name")
            assertFalse(
                "Legacy UpdateInstallReceiver must be removed from AndroidManifest.xml",
                name.contains("UpdateInstallReceiver"),
            )
        }
    }

    // ─────────────────────────── 3. Katman sınırı ───────────────────────────

    @Test
    fun `domain and data do not import UI packages`() {
        val uiImport = Regex("""^\s*import\s+com\.ysiken\.music\.ui\.""")

        val violations = mutableListOf<String>()
        for (layer in listOf("domain", "data")) {
            val root = ProjectPaths.appFile("src/main/java/com/ysiken/music/$layer")
            root.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    file.readLines().forEachIndexed { index, line ->
                        if (uiImport.containsMatchIn(line)) {
                            violations += "${file.relativeTo(root)}:${index + 1}: ${line.trim()}"
                        }
                    }
                }
        }

        assertTrue(
            "UI imports leaked into domain/data: $violations",
            violations.isEmpty(),
        )
    }

    // ─────────────────────────── yardımcılar ───────────────────────────

    private fun excludes(file: File, scope: String? = null): List<Pair<String, String>> {
        val document = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(file)
        val parent: Element = if (scope == null) {
            document.documentElement
        } else {
            val scopes = document.documentElement.getElementsByTagName(scope)
            check(scopes.length == 1) { "expected exactly one <$scope> in ${file.name}" }
            scopes.item(0) as Element
        }
        val nodes = parent.getElementsByTagName("exclude")
        return (0 until nodes.length).map { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("domain") to element.getAttribute("path")
        }
    }
}
