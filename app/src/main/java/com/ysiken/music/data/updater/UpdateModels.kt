package com.ysiken.music.data.updater

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File

/**
 * GitHub Releases API'den dönen Release DTO modeli.
 */
@Serializable
data class GitHubReleaseDto(
    val id: Long = 0,
    @SerialName("tag_name")
    val tagName: String = "",
    val name: String? = null,
    val body: String? = null,
    @SerialName("html_url")
    val htmlUrl: String = "",
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    @SerialName("published_at")
    val publishedAt: String? = null,
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
data class GitHubAssetDto(
    val id: Long = 0,
    val name: String = "",
    val size: Long = 0,
    @SerialName("browser_download_url")
    val browserDownloadUrl: String = "",
    @SerialName("content_type")
    val contentType: String? = null,
    @SerialName("download_count")
    val downloadCount: Int = 0,
    /**
     * GitHub Releases v2 asset digest'i: `sha256:<64 hex>`.
     * Eski yayınlarda / API sürümünde alan yoksa null olabilir; O1 gereği
     * digest yoksa kurulum reddedilir (fail-closed).
     */
    val digest: String? = null,
)

/**
 * Uygulama içi güncelleme bilgisi (Domain modeli).
 */
data class AppUpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val releaseTitle: String,
    val changelog: String,
    val releaseUrl: String,
    val downloadUrl: String,
    val assetName: String,
    val assetSize: Long,
    val isNewer: Boolean,
    val isPrerelease: Boolean,
    /**
     * Seçilen APK asset'inin GitHub tarafından bildirilen digest'i
     * (`sha256:<64 hex>`); asset/yayında digest yoksa null.
     * O1: indirme sonrası SHA-256 doğrulaması bu değerle yapılır; digest
     * yoksa kurulum reddedilir (fail-closed).
     */
    val assetDigest: String? = null,
)

/**
 * Ayarlar ekranında güncellemelerin durumunu bildiren UI State.
 */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val version: String, val checkedAtMillis: Long) : UpdateUiState
    data class Available(val updateInfo: AppUpdateInfo) : UpdateUiState
    data class Downloading(val progressPercent: Int) : UpdateUiState
    data class Error(val message: String, val releaseUrl: String? = null) : UpdateUiState
}

/**
 * APK indirme ve doğrulama hattının durum makinesi (`UpdateApkDownloader` / `UpdateDownloadService`).
 */
sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(
        val progressPercent: Int,
        val bytesRead: Long = 0L,
        val totalBytes: Long = -1L,
    ) : UpdateDownloadState
    data object Verifying : UpdateDownloadState
    data class ReadyToInstall(val apkFile: File) : UpdateDownloadState
    data class PermissionRequired(val apkFile: File, val releaseUrl: String) : UpdateDownloadState
    data class Failed(val message: String, val releaseUrl: String? = null) : UpdateDownloadState
    data object Cancelled : UpdateDownloadState
}

/**
 * SemVer (Anlamsal Sürümleme) Parser ve Karşılaştırıcısı.
 * Formatlar: "v1.2.3", "1.2.3", "1.2.3-beta1", "v2.0" vb.
 */
data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int = 0,
    val preRelease: String? = null,
    val buildMetadata: String? = null,
) : Comparable<SemanticVersion> {

    val isPreRelease: Boolean get() = !preRelease.isNullOrEmpty()

    companion object {
        private val REGEX = Regex(
            """^v?(0|[1-9]\d*)(?:\.(0|[1-9]\d*))?(?:\.(0|[1-9]\d*))?(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$""",
            RegexOption.IGNORE_CASE,
        )

        fun parse(versionString: String): SemanticVersion? {
            val match = REGEX.find(versionString.trim()) ?: return null
            val major = match.groups[1]?.value?.toIntOrNull() ?: return null
            val minor = match.groups[2]?.value?.toIntOrNull() ?: 0
            val patch = match.groups[3]?.value?.toIntOrNull() ?: 0
            val pre = match.groups[4]?.value
            val buildMetadata = match.groups[5]?.value
            if (pre?.split(".")?.any {
                    it.length > 1 && it.all(Char::isDigit) && it.startsWith('0')
                } == true
            ) return null

            return SemanticVersion(
                major = major,
                minor = minor,
                patch = patch,
                preRelease = pre,
                buildMetadata = buildMetadata,
            )
        }
    }

    override fun compareTo(other: SemanticVersion): Int {
        if (this.major != other.major) return this.major.compareTo(other.major)
        if (this.minor != other.minor) return this.minor.compareTo(other.minor)
        if (this.patch != other.patch) return this.patch.compareTo(other.patch)
        return when {
            !this.isPreRelease && other.isPreRelease -> 1
            this.isPreRelease && !other.isPreRelease -> -1
            this.isPreRelease && other.isPreRelease -> {
                comparePreRelease(this.preRelease.orEmpty(), other.preRelease.orEmpty())
            }
            else -> 0
        }
    }

    private fun comparePreRelease(first: String, second: String): Int {
        val firstParts = first.split(".")
        val secondParts = second.split(".")
        for (index in 0 until minOf(firstParts.size, secondParts.size)) {
            val left = firstParts[index]
            val right = secondParts[index]
            val leftNumeric = left.all(Char::isDigit)
            val rightNumeric = right.all(Char::isDigit)
            val comparison = when {
                leftNumeric && rightNumeric -> compareNumericIdentifiers(left, right)
                leftNumeric -> -1
                rightNumeric -> 1
                else -> left.compareTo(right)
            }
            if (comparison != 0) return comparison
        }
        return firstParts.size.compareTo(secondParts.size)
    }

    private fun compareNumericIdentifiers(first: String, second: String): Int =
        first.length.compareTo(second.length).takeIf { it != 0 } ?: first.compareTo(second)
}

/**
 * Yayın listesinden güncelleme için en uygun sürümü seçer.
 *
 * - Draft yayınlar ASLA seçilmez (kullanıcıya kapalıdır).
 * - Prerelease yayınlar SEÇİLİR: bu proje test/önizleme kanalını prerelease
 *   olarak yayınlıyor; GitHub'ın `/releases/latest` uç noktası bunları yok
 *   saydığı için eski kod 404 alıyordu.
 * - Semver ayrıştırılabilen yayınlar arasından en yüksek sürüm seçilir;
 *   eşitlikte kararlı sürüm prerelease'e tercih edilir ([SemanticVersion.compareTo]).
 * - Hiçbiri ayrıştırılamıyorsa listedeki ilk (en yeni) draft olmayan yayın döner.
 */
internal fun selectNewestRelease(releases: List<GitHubReleaseDto>): GitHubReleaseDto? {
    val visible = releases.filterNot { it.draft }
    if (visible.isEmpty()) return null

    return visible
        .mapNotNull { release -> SemanticVersion.parse(release.tagName)?.let { release to it } }
        .maxWithOrNull(
            compareBy<Pair<GitHubReleaseDto, SemanticVersion>> { it.second }
                // Semver eşitse (örn. tag'ler aynı) kararlı yayın öne geçer.
                .thenBy { if (it.first.prerelease) 0 else 1 }
                .thenBy { it.first.publishedAt.orEmpty() },
        )
        ?.first
        ?: visible.first()
}
