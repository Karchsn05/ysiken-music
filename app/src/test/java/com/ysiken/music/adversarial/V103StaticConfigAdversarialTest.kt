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

    // ─────────────────────────── 2. Güncelleme dosya yolu ───────────────────────────

    @Test
    fun `update FileProvider exposes only the app-private Download directory`() {
        val document = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(ProjectPaths.appFile("src/main/res/xml/update_paths.xml"))

        val externalFiles = document.getElementsByTagName("external-files-path")
        assertEquals("exactly one external-files-path entry expected", 1, externalFiles.length)
        val element = externalFiles.item(0) as Element
        assertEquals("Download/", element.getAttribute("path"))

        // Ortak Downloads (external-path) veya kök dosya sistemi açılmamalı:
        // O1 sonrası APK yalnız doğrulanmış app-private dizinden kurulur.
        assertFalse(
            "update_paths.xml must not expose public/external storage",
            document.getElementsByTagName("external-path").length > 0,
        )
        assertFalse(
            "update_paths.xml must not expose root paths",
            document.getElementsByTagName("root-path").length > 0,
        )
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
