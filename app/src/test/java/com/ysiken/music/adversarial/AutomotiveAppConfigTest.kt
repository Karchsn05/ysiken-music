package com.ysiken.music.adversarial

import com.ysiken.music.testutil.ProjectPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Android Auto medya entegrasyonunun statik sözleşmesi:
 * - `automotive_app_desc.xml` medya uygulaması bildirir,
 * - `<application>` altında `com.google.android.gms.car.application` meta-data'sı
 *   bu kaynağa işaret eder,
 * - `PlaybackService` MediaLibraryService/MediaBrowserService intent action'larını
 *   taşır (Auto tarama ağacı için).
 */
class AutomotiveAppConfigTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun parse(path: String): Element {
        val file = ProjectPaths.appFile(path)
        assertTrue("Dosya yok: ${file.path}", file.exists())
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(file)
        return doc.documentElement
    }

    @Test
    fun `automotive app descriptor declares a media app`() {
        val root = parse("src/main/res/xml/automotive_app_desc.xml")
        assertEquals("automotiveApp", root.tagName)
        val uses = root.getElementsByTagName("uses")
        assertTrue("automotive_app_desc.xml en az bir <uses> içermeli", uses.length >= 1)
        val names = (0 until uses.length).map { (uses.item(it) as Element).getAttribute("name") }
        assertTrue("<uses name=\"media\"> bulunmalı; gerçek: $names", "media" in names)
    }

    @Test
    fun `manifest declares car application metadata pointing to the descriptor`() {
        val manifest = parse("src/main/AndroidManifest.xml")
        val application = manifest.getElementsByTagName("application").item(0) as Element
        val metas = application.getElementsByTagName("meta-data")
        val carMeta = (0 until metas.length)
            .map { metas.item(it) as Element }
            .firstOrNull { it.getAttributeNS(androidNs, "name") == "com.google.android.gms.car.application" }
        assertTrue("com.google.android.gms.car.application meta-data yok", carMeta != null)
        assertEquals(
            "@xml/automotive_app_desc",
            carMeta!!.getAttributeNS(androidNs, "resource"),
        )
    }

    @Test
    fun `playback service exposes media library and browser actions`() {
        val manifest = parse("src/main/AndroidManifest.xml")
        val services = manifest.getElementsByTagName("service")
        val playback = (0 until services.length)
            .map { services.item(it) as Element }
            .firstOrNull { it.getAttributeNS(androidNs, "name") == ".core.player.PlaybackService" }
        assertTrue(".core.player.PlaybackService servisi yok", playback != null)

        val actions = playback!!.getElementsByTagName("action")
        val actionNames = (0 until actions.length)
            .map { (actions.item(it) as Element).getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue(
            "MediaLibraryService action yok; gerçek: $actionNames",
            "androidx.media3.session.MediaLibraryService" in actionNames,
        )
        assertTrue(
            "MediaBrowserService action yok; gerçek: $actionNames",
            "android.media.browse.MediaBrowserService" in actionNames,
        )
    }
}
