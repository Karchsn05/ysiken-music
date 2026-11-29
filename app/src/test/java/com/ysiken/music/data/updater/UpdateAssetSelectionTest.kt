package com.ysiken.music.data.updater

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * GitHub asset modeli (digest parse) + ABI tercih sırası sözleşmeleri.
 */
class UpdateAssetSelectionTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private fun asset(name: String, digest: String? = null): GitHubAssetDto =
        GitHubAssetDto(
            name = name,
            size = 10L,
            browserDownloadUrl = "https://example.test/$name",
            digest = digest,
        )

    // ─────────── digest parse ───────────

    @Test
    fun `github asset digest is parsed from json`() {
        val dto = json.decodeFromString<GitHubAssetDto>(
            """
            {
              "id": 7,
              "name": "ysiken-music-arm64-v8a.apk",
              "size": 123,
              "browser_download_url": "https://github.com/Karchsn05/ysiken-music/releases/download/v1/app.apk",
              "digest": "sha256:abc123"
            }
            """.trimIndent(),
        )

        assertEquals("sha256:abc123", dto.digest)
    }

    @Test
    fun `missing github asset digest decodes as null`() {
        val dto = json.decodeFromString<GitHubAssetDto>(
            """{"name":"app-universal.apk","browser_download_url":"https://example.test/app.apk"}""",
        )

        assertNull(dto.digest)
    }

    // ─────────── ABI tercih sırası ───────────

    @Test
    fun `supported abi order wins over asset order`() {
        val assets = listOf(
            asset("app-armeabi-v7a.apk"),
            asset("app-arm64-v8a.apk"),
            asset("app-universal.apk"),
        )

        assertEquals(
            "app-arm64-v8a.apk",
            selectBestApkAsset(assets, listOf("arm64-v8a", "armeabi-v7a"))?.name,
        )
        assertEquals(
            "app-armeabi-v7a.apk",
            selectBestApkAsset(assets, listOf("armeabi-v7a"))?.name,
        )
    }

    @Test
    fun `abi token does not match a longer abi name`() {
        val assets = listOf(
            asset("app-x86_64.apk"),
            asset("app-universal.apk"),
        )

        // "x86", "x86_64" dosyasının içinde eşleşmemeli → universal'a düşer.
        assertEquals("app-universal.apk", selectBestApkAsset(assets, listOf("x86"))?.name)
        // Tam ABI eşleşmesi birincil tercihtir.
        assertEquals("app-x86_64.apk", selectBestApkAsset(assets, listOf("x86_64"))?.name)
    }

    @Test
    fun `universal apk is preferred when no abi matches`() {
        val assets = listOf(
            asset("app-armeabi-v7a.apk"),
            asset("app-universal.apk"),
        )

        assertEquals("app-universal.apk", selectBestApkAsset(assets, emptyList())?.name)
    }

    @Test
    fun `first apk is the last resort when there is no universal asset`() {
        val assets = listOf(
            asset("app-arm64-v8a.apk"),
            asset("app-armeabi-v7a.apk"),
        )

        assertEquals("app-arm64-v8a.apk", selectBestApkAsset(assets, emptyList())?.name)
    }

    @Test
    fun `no apk assets returns null`() {
        val assets = listOf(asset("checksums.txt"), asset("source.zip"))

        assertNull(selectBestApkAsset(assets, listOf("arm64-v8a")))
    }

    // ─────────── yapılandırma sözleşmesi ───────────

    @Test
    fun `update config points to the final repository`() {
        assertEquals("Karchsn05", UpdateConfig.GITHUB_OWNER)
        assertEquals("ysiken-music", UpdateConfig.GITHUB_REPO)
    }
}
