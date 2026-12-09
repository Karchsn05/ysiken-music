package com.ysiken.music.data.updater

import android.content.Context
import android.os.Build
import android.util.Log
import com.ysiken.music.BuildConfig
import com.ysiken.music.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdateRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val service: GitHubUpdateService,
    private val settingsRepository: SettingsRepository,
    private val notificationHelper: UpdateNotificationHelper,
    private val playInstallSource: PlayInstallSource,
) {

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    companion object {
        private const val TAG = "UpdateRepository"
        private const val CHECK_INTERVAL_MILLIS = 24 * 60 * 60 * 1000L // 24 saat

        /**
         * Başarısız bir GitHub denetiminden sonra zorunlu olmayan (açılış /
         * arka plan) yeniden denemelerin bekleme süresi. Amaç: çevrimdışı ya
         * da GitHub rate-limit durumunda her uygulama açılışında API'ye
         * gitmeyi engellemek. Başarılı denetimlerde 24 saat kuralı geçerlidir.
         */
        internal const val RETRY_BACKOFF_MILLIS = 15 * 60 * 1000L // 15 dakika
    }

    /**
     * Sideload kurulumlarında (kurucu paket Play değil) GitHub self-update
     * kanalı açıktır. Play Store (`com.android.vending`) kurulumunda kanal
     * kapalıdır: güncelleme denetimi yapılmaz ve APK indirilmez — güncellemeyi
     * Play yönetir. APK indirme, Android DownloadManager ile değil, OkHttp
     * tabanlı foreground indirici [UpdateApkDownloader] ile yapılır.
     */
    fun isSelfUpdateAllowed(): Boolean = !playInstallSource.isInstalledFromPlay()

    /**
     * GitHub'dan en son yayını kontrol eder ve güncel sürümle karşılaştırır.
     * P1-3: Play'den kurulmuş sürümlerde kontrol tamamen devre dışıdır —
     * ağ çağrısı yapılmaz, bildirim verilmez, denetim/deneme zamanı yazılmaz;
     * sonuç, zaman kapılarının kapalı dönüşüyle aynı `Result.success(null)`'dır.
     *
     * Zamanlama (force=false):
     *  - Son BAŞARILI denetimden (`lastUpdateCheckTime`) 24 saat geçmediyse
     *    hiç ağ çağrısı yapılmaz.
     *  - Son deneme (`lastUpdateAttemptTime`) başarısız olsa bile 15 dakika
     *    dolmadan yeniden denenmez; böylece her açılışta API'ye gidilmez.
     * Başarısız deneme 24 saatlik başarı penceresini KİLİTLEMEZ; 15 dakika
     * sonra normal kural yeniden değerlendirilir.
     *
     * @param force true ise 24 saat kuralını ve başarısızlık backoff'unu atlar
     *   (Ayarlar ekranından elle basıldığında).
     * @param notifyIfNew true ise yeni sürüm bulunduğunda sistem bildirimi gönderir.
     */
    suspend fun checkForUpdates(
        force: Boolean = false,
        notifyIfNew: Boolean = false,
    ): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        // Play kurulumunda erken çık: ağ çağrısı, bildirim ve zaman damgası YOK.
        if (!isSelfUpdateAllowed()) {
            return@withContext Result.success(null)
        }

        val settings = settingsRepository.settings.first()

        if (!force) {
            val now = System.currentTimeMillis()
            if (now - settings.lastUpdateCheckTime < CHECK_INTERVAL_MILLIS) {
                return@withContext Result.success(null) // Henüz 24 saat dolmadı
            }
            if (now - settings.lastUpdateAttemptTime < RETRY_BACKOFF_MILLIS) {
                Log.i(TAG, "Update check skipped: retry backoff after a failed attempt")
                return@withContext Result.success(null)
            }
        }

        val owner = UpdateConfig.GITHUB_OWNER
        val repo = UpdateConfig.GITHUB_REPO

        // Deneme zamanı çağrıdan ÖNCE yazılır: süreç çağrı sırasında ölse bile
        // bir sonraki açılış backoff'a uyar. Başarı, aşağıda 24 saat damgasını
        // ayrıca yazar; başarısızlıkta 24 saat damgasına DOKUNULMAZ.
        settingsRepository.setLastUpdateAttemptTime(System.currentTimeMillis())

        val remoteResult = service.getReleases(owner, repo)
        val now = System.currentTimeMillis()

        remoteResult.exceptionOrNull()?.let { error ->
            if (error is CancellationException) throw error
            return@withContext Result.failure(error)
        }

        val releaseDto = selectNewestRelease(remoteResult.getOrDefault(emptyList()))
            ?: return@withContext Result.failure(
                java.io.IOException("Belirtilen GitHub deposunda yayınlanan sürüm bulunamadı ($owner/$repo)"),
            )

        settingsRepository.setLastUpdateCheckTime(now)
        val currentVer = BuildConfig.VERSION_NAME
        val remoteVerString = releaseDto.tagName.trim()

        val currentSemVer = SemanticVersion.parse(currentVer)
        val remoteSemVer = SemanticVersion.parse(remoteVerString)

        val isNewer = when {
            remoteSemVer != null && currentSemVer != null -> remoteSemVer > currentSemVer
            else -> remoteVerString.isNotEmpty() && remoteVerString != currentVer
        }

        val bestAsset = selectBestAsset(releaseDto.assets)
        val downloadUrl = bestAsset?.browserDownloadUrl.orEmpty()
        val assetName = bestAsset?.name
            ?.takeIf { it.isNotBlank() }
            ?.let(::sanitizeApkFileName)
            .orEmpty()
        val assetSize = bestAsset?.size ?: 0L
        val assetDigest = bestAsset?.digest

        val info = AppUpdateInfo(
            currentVersion = currentVer,
            latestVersion = remoteVerString.removePrefix("v").removePrefix("V"),
            releaseTitle = releaseDto.name ?: "Ysiken Music v$remoteVerString",
            changelog = releaseDto.body.orEmpty(),
            releaseUrl = releaseDto.htmlUrl,
            downloadUrl = downloadUrl,
            assetName = assetName,
            assetSize = assetSize,
            isNewer = isNewer,
            isPrerelease = releaseDto.prerelease,
            assetDigest = assetDigest,
        )

        if (isNewer && notifyIfNew) {
            // Kullanıcı daha önce bu sürümü sessize almadıysa bildir
            if (normalizeVersionTag(settings.ignoredUpdateTag) != normalizeVersionTag(remoteVerString)) {
                notificationHelper.showUpdateNotification(info)
            }
        }

        Result.success(info)
    }

    fun updateDownloadState(state: UpdateDownloadState) {
        _downloadState.value = state
    }

    fun resetDownloadState() {
        _downloadState.value = UpdateDownloadState.Idle
    }

    fun updatesDir(): File = UpdateApkDownloader.updatesDir(context)

    fun canInstallPackages(): Boolean = UpdateInstaller.canInstallPackages(context)

    fun ensureInstallPermission(): Boolean = UpdateInstaller.ensureInstallPermission(context)

    fun installApk(apkFile: File, expectedSha256: String?): InstallResult =
        UpdateInstaller.installApk(context, apkFile, expectedSha256)

    /**
     * Cihaz mimarisine (ABI) en uygun APK dosyasını seçer.
     * Tercih sırası [Build.SUPPORTED_ABIS] sırasıdır (birincil ABI önce);
     * ABI eşleşmesi dosya adında token sınırıyla aranır, böylece `x86`
     * araması `x86_64` dosyasını yanlışlıkla yakalamaz.
     */
    private fun selectBestAsset(assets: List<GitHubAssetDto>): GitHubAssetDto? =
        selectBestApkAsset(assets, Build.SUPPORTED_ABIS?.toList().orEmpty())
}

internal fun normalizeVersionTag(tag: String?): String =
    tag.orEmpty().trim().removePrefix("v").removePrefix("V").trim()

/**
 * APK asset'leri arasından cihaz ABI'lerine en uygun olanı seçer.
 * ABI listesi parametre olarak alınır: birim testleri cihaz mimarisinden
 * bağımsız olarak tercih sırasını doğrulayabilir.
 *
 * Tercih sırası:
 * 1. [supportedAbis] sırasıyla ilk tam ABI token'ını içeren APK
 *    (örn. "app-arm64-v8a-release.apk" ← "arm64-v8a").
 * 2. "universal" içeren APK (ABI split yoksa).
 * 3. İlk APK (son çare; ABI bilgisi olmayan yayınlar).
 */
internal fun selectBestApkAsset(
    assets: List<GitHubAssetDto>,
    supportedAbis: List<String>,
): GitHubAssetDto? {
    val apkAssets = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
    if (apkAssets.isEmpty()) return null

    for (abi in supportedAbis) {
        if (abi.isBlank()) continue
        val abiToken = Regex(
            "(?<![A-Za-z0-9_])${Regex.escape(abi)}(?![A-Za-z0-9_])",
            RegexOption.IGNORE_CASE,
        )
        val matched = apkAssets.firstOrNull { abiToken.containsMatchIn(it.name) }
        if (matched != null) return matched
    }

    val universal = apkAssets.firstOrNull { it.name.contains("universal", ignoreCase = true) }
    if (universal != null) return universal

    return apkAssets.first()
}
