package com.ysiken.music.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ysiken.music.core.network.config.InnertubeConfigResolution
import com.ysiken.music.core.network.config.RemoteConfigManager
import android.net.Uri
import com.ysiken.music.data.backup.BackupInfo
import com.ysiken.music.data.backup.BackupRepository
import com.ysiken.music.data.backup.RestoreOutcome
import com.ysiken.music.data.auth.YouTubeAuthRepository
import com.ysiken.music.data.auth.YouTubeAuthState
import com.ysiken.music.data.jam.JamController
import com.ysiken.music.data.settings.AppSettings
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.data.sync.SyncResult
import com.ysiken.music.data.sync.SyncScope
import com.ysiken.music.data.sync.YouTubeSyncEngine
import com.ysiken.music.data.updater.AppUpdateInfo
import com.ysiken.music.data.updater.InstallResult
import com.ysiken.music.data.updater.UpdateDownloadState
import com.ysiken.music.data.updater.UpdateRepository
import com.ysiken.music.data.updater.UpdateUiState
import com.ysiken.music.service.UpdateDownloadService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val settingsRepository: SettingsRepository,
    val jamController: JamController,
    private val smartDownloadManager: com.ysiken.music.data.downloader.SmartDownloadManager,
    private val playableIndex: com.ysiken.music.core.player.PlayableIndex,
    private val updateRepository: UpdateRepository,
    private val remoteConfigManager: RemoteConfigManager,
    private val youTubeAuthRepository: YouTubeAuthRepository,
    private val youtubeSyncEngine: YouTubeSyncEngine,
    private val backupRepository: BackupRepository,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings
    val youTubeAuthState: StateFlow<YouTubeAuthState> = youTubeAuthRepository.state
    val jamState: StateFlow<JamController.JamUiState> = jamController.state
    val incomingJamRequest: StateFlow<JamController.JamRequest?> = jamController.incomingRequest
    val cachedIds: StateFlow<Set<String>> = playableIndex.cachedIds
    val downloadedIds: StateFlow<Set<String>> = playableIndex.downloadedIds

    /**
     * Bu dağıtımda uygulama Play Store'da yayınlanmıyor; güncelleme kanalı
     * yalnızca GitHub Releases'tir. Ayarlar ekranı her zaman canlı denetim
     * yapar (eski "Play Store üzerinden güncellenir" dalı kullanılmaz).
     */
    val isPlayManaged: Boolean = false

    // --- Innertube remote config (Faz 4a) ---

    /** Son uygulanan Innertube çözümlemesi (tier/source) — ağa çıkmadan okunur. */
    private val _innertubeResolution = MutableStateFlow(remoteConfigManager.lastResolution())
    val innertubeResolution: StateFlow<InnertubeConfigResolution?> = _innertubeResolution.asStateFlow()

    /** "Yenile" isteği sürerken true; UI progress gösterir. */
    private val _innertubeRefreshing = MutableStateFlow(false)
    val innertubeRefreshing: StateFlow<Boolean> = _innertubeRefreshing.asStateFlow()

    /**
     * Kullanıcı "Yenile"ye bastığında zorunlu yenileme (`force = true`):
     * disk `max-age` taze olsa bile kademeli yükleme yeniden koşar.
     * Aynı anda tek yenileme çalışır; manager hata fırlatmaz (fallback döner).
     */
    fun refreshInnertube() {
        if (!_innertubeRefreshing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                _innertubeResolution.value = remoteConfigManager.refresh(force = true)
            } finally {
                _innertubeRefreshing.value = false
            }
        }
    }

    private val _updateUiState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateUiState: StateFlow<UpdateUiState> = _updateUiState.asStateFlow()

    private var lastAvailableInfo: AppUpdateInfo? = null
    private var pendingPermissionApk: File? = null
    private var pendingExpectedSha256: String? = null
    private var activeExpectedSha256: String? = null

    // Faz 5b — eşitleme yalnız SyncScopeDialog onayından sonra çalışır.
    private val _syncUiState = MutableStateFlow<SyncUiState>(SyncUiState.Idle)
    val syncUiState: StateFlow<SyncUiState> = _syncUiState.asStateFlow()

    fun startHostingInternetJam() = jamController.startHostingInternet()
    fun stopJam() = jamController.leave()
    fun transferJam() = jamController.transferHost()
    fun joinJam(codeOrLink: String): Boolean = jamController.joinFromCodeOrLink(codeOrLink)

    fun shareJamInvite(link: String) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                android.content.Intent.EXTRA_TEXT,
                link,
            )
        }
        val chooser = android.content.Intent.createChooser(send, "Jam Daveti")
        chooser.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(chooser)
    }

    fun setJamDisplayName(name: String) = settingsRepository.setJamDisplayName(name)

    fun setLoudness(enabled: Boolean) = settingsRepository.setLoudnessNormalization(enabled)
    fun setAudioQuality(quality: String) = settingsRepository.setAudioQuality(quality)
    fun setDownloadAudioQuality(quality: String) = settingsRepository.setDownloadAudioQuality(quality)
    fun setThemeMode(mode: String) = settingsRepository.setThemeMode(mode)
    fun setListenHistory(enabled: Boolean) = settingsRepository.setListenHistory(enabled)
    fun setContinueAfterTaskRemoved(enabled: Boolean) = settingsRepository.setContinueAfterTaskRemoved(enabled)
    fun setOfflineMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setOfflineMode(enabled)
        }
    }
    fun setConnectivityMode(mode: com.ysiken.music.data.settings.ConnectivityMode) {
        viewModelScope.launch {
            settingsRepository.setConnectivityMode(mode)
        }
    }
    fun setWifiOnlyDownloads(enabled: Boolean) = settingsRepository.setWifiOnlyDownloads(enabled)
    fun setAutoDownloadLiked(enabled: Boolean) = settingsRepository.setAutoDownloadLiked(enabled)
    fun setSmartOfflineMixEnabled(enabled: Boolean) = settingsRepository.setSmartOfflineMixEnabled(enabled)
    fun setSmartOfflineMixQuotaMb(quotaMb: Int) = settingsRepository.setSmartOfflineMixQuotaMb(quotaMb)

    fun saveCachedSongsOffline(onResult: (Int) -> Unit) {
        viewModelScope.launch {
            val count = smartDownloadManager.saveAllCachedToDownloads()
            onResult(count)
        }
    }

    // --- Görev K: Yüzen Tanıma (Shazam tarzı baloncuk) ---

    /** Ekranda yüzmek için SYSTEM_ALERT_WINDOW izni verilmiş mi? */
    fun hasOverlayPermission(): Boolean =
        android.provider.Settings.canDrawOverlays(appContext)

    /** REV9/G4: RECORD_AUDIO runtime izni verilmiş mi?
     *  (Android 14+ microphone-tip FGS için startForeground anında şart.) */
    fun hasMicPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            appContext,
            android.Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * Baloncuk aç/kapa. Açma yalnız İKİ izin de VARSA servis başlatır
     * (overlay: ekranda yüzme; mic: Android 14+ microphone-tip FGS doğrulaması
     * — izinsiz startForeground SecurityException ile ÇÖKER).
     *
     * REV9/G4 telafisi: izinlerden biri yoksa servis BAŞLATILMAZ ve tercih
     * false'a GERİ ÇEKİLİR — "switch açık ama servis yok" durumu asla oluşmaz.
     * Kapatma servisi durdurur; servis onDestroy'da tercihi de kapatır
     * (switch ↔ gerçek durum her zaman tutarlı kalır).
     */
    fun setFloatingRecognition(enabled: Boolean) {
        if (enabled && (!hasOverlayPermission() || !hasMicPermission())) {
            // İzin yolu başarısız: tercihi gerçeğe çek (switch kapansın).
            settingsRepository.setFloatingRecognition(false)
            return
        }
        settingsRepository.setFloatingRecognition(enabled)
        if (enabled) {
            com.ysiken.music.service.RecognitionBubbleService.start(appContext)
        } else {
            com.ysiken.music.service.RecognitionBubbleService.stop(appContext)
        }
    }

    // Not: Sesle şarkı bulma artık anahtarsız Shazam parmak izi protokolünü
    // kullanır (2026-10-05) — Ayarlar tarafında yapılandırma yoktur.
    // WP-06: tek istisna rıza anahtarıdır; varsayılan KAPALI. Açma isteği
    // önce açık rıza diyaloğunu ister (bkz. [shazamConsentToggle]).

    fun setShazamConsent(enabled: Boolean) = settingsRepository.setShazamConsent(enabled)

    fun saveVkSession(user: String, token: String) = settingsRepository.saveVkSession(user, token)
    fun logoutVk() = settingsRepository.logoutVk()

    // --- YouTube Music web oturumu (WebView + çerez) ---

    fun completeYouTubeLogin(
        cookie: String,
        visitorData: String?,
        dataSyncId: String?,
    ) {
        viewModelScope.launch {
            youTubeAuthRepository.completeLogin(cookie, visitorData, dataSyncId)
        }
    }

    fun logoutYouTube() {
        viewModelScope.launch {
            youTubeAuthRepository.signOut()
        }
    }

    /**
     * Faz 5b — kullanıcı SyncScopeDialog'da "Eşitlemeyi Başlat"a bastıktan
     * SONRA çağrılır. Seçim hemen kalıcılaştırılır; motor arka planda
     * (Dispatchers.IO) çalışır, UI iş parçacığı bloklanmaz.
     */
    fun startSync(scope: SyncScope) {
        if (!scope.hasSelection) {
            _syncUiState.value = SyncUiState.Failed("Eşitleme kapsamı seçilmedi")
            return
        }
        if (_syncUiState.value is SyncUiState.Running) return
        if (youTubeAuthRepository.state.value !is YouTubeAuthState.SignedIn) {
            _syncUiState.value = SyncUiState.Failed("YouTube Music oturumu bulunamadı")
            return
        }

        settingsRepository.setSyncScope(scope)
        _syncUiState.value = SyncUiState.Running(scope)
        viewModelScope.launch {
            val result = try {
                youtubeSyncEngine.executeSync(scope)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SyncResult(
                    completedAtMillis = System.currentTimeMillis(),
                    scope = scope,
                    errorMessage = error.localizedMessage ?: "Eşitleme başarısız oldu",
                )
            }

            if (result.skipped || result.errorMessage != null) {
                _syncUiState.value = SyncUiState.Failed(
                    result.errorMessage ?: "Eşitleme başlatılamadı",
                )
            } else {
                settingsRepository.recordSyncResult(result)
                _syncUiState.value = SyncUiState.Finished(result)
            }
        }
    }

    /** Tek seferlik sonuç bildirimi gösterildikten sonra durumu temizler. */
    fun consumeSyncUiState() {
        when (_syncUiState.value) {
            is SyncUiState.Finished, is SyncUiState.Failed -> _syncUiState.value = SyncUiState.Idle
            else -> Unit
        }
    }

    // --- Veri yedeği (BackupRepository) ---

    /** Dışa aktarma veya geri yükleme sürerken true; UI butonları devre dışı kalır. */
    private val _backupInProgress = MutableStateFlow(false)
    val backupInProgress: StateFlow<Boolean> = _backupInProgress.asStateFlow()

    /** Tek seferlik sonuç bildirimi; ekran gösterdikten sonra tüketir. */
    private val _backupMessage = MutableStateFlow<BackupMessage?>(null)
    internal val backupMessage: StateFlow<BackupMessage?> = _backupMessage.asStateFlow()

    /** Seçilen yedek için yıkıcı onay diyaloğu beklerken true. */
    private val _restoreConfirmPending = MutableStateFlow(false)
    val restoreConfirmPending: StateFlow<Boolean> = _restoreConfirmPending.asStateFlow()

    private var pendingRestoreUri: Uri? = null

    fun exportBackup(uri: Uri) {
        if (!_backupInProgress.compareAndSet(expect = false, update = true)) return
        pendingRestoreUri = null
        _restoreConfirmPending.value = false
        _backupMessage.value = null
        viewModelScope.launch {
            try {
                _backupMessage.value =
                    exportResultDecision(backupRepository.exportDatabase(uri))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _backupMessage.value = backupFailureDecision(error)
            } finally {
                _backupInProgress.value = false
            }
        }
    }

    /**
     * Dosya seçiminden SONRA çağrılır: geri yükleme HEMEN çalışmaz; önce
     * yıkıcı onay diyaloğu açılır. Uri, onay verilene kadar ViewModel'de
     * saklanır (yapılandırma değişiminde kaybolmaz).
     */
    fun requestRestoreConfirmation(uri: Uri) {
        if (_backupInProgress.value) return
        pendingRestoreUri = uri
        _backupMessage.value = null
        _restoreConfirmPending.value = true
    }

    fun cancelRestoreConfirmation() {
        pendingRestoreUri = null
        _restoreConfirmPending.value = false
    }

    /** Onay diyaloğundaki "Geri Yükle" sonrası tek geri yükleme çalışır. */
    fun confirmRestore() {
        val uri = pendingRestoreUri ?: return
        if (!_backupInProgress.compareAndSet(expect = false, update = true)) return
        pendingRestoreUri = null
        _restoreConfirmPending.value = false
        _backupMessage.value = null
        viewModelScope.launch {
            try {
                _backupMessage.value =
                    restoreResultDecision(backupRepository.importDatabase(uri))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _backupMessage.value = backupFailureDecision(error)
            } finally {
                _backupInProgress.value = false
            }
        }
    }

    /** Tek seferlik sonuç bildirimi gösterildikten sonra durumu temizler. */
    fun consumeBackupMessage() {
        _backupMessage.value = null
    }

    init {
        // REV9/G4 — tercih↔gerçek mutabakatı: çöken/ölen servis onDestroy
        // telafisine GİREMEZ (REV8'de tam olarak buydu: process çöktü, tercih
        // "açık" kaldı, baloncuk yok). Burada "switch AÇIK ama mic izni YOK"
        // ise tercih GERÇEĞE çekilir (bu hâlde servis tanıma yapamaz). Servis
        // ZORLA BAŞLATILMAZ (Android 12+ background-start kısıtı; yalnız tercih
        // düzeltilir) ve ActivityManager.getRunningServices KULLANILMAZ
        // (deprecated + güvenilmez) — mutabakat izin durumuna göre yapılır.
        // Not: bu blok Ayarlar ekranı açıldığında (ViewModel kuruluşunda) çalışır;
        // tutarsızlığın kullanıcıya GÖRÜNDÜĞÜ yer tam da bu ekrandır.
        viewModelScope.launch {
            val current = settingsRepository.settings.first()
            if (current.floatingRecognition && !hasMicPermission()) {
                settingsRepository.setFloatingRecognition(false)
            }
        }

        viewModelScope.launch {
            updateRepository.downloadState.collect { state ->
                when (state) {
                    is UpdateDownloadState.Idle -> Unit
                    is UpdateDownloadState.Downloading -> {
                        pendingPermissionApk = null
                        _updateUiState.value = UpdateUiState.Downloading(state.progressPercent)
                    }
                    is UpdateDownloadState.Verifying -> {
                        _updateUiState.value = UpdateUiState.Downloading(100)
                    }
                    is UpdateDownloadState.ReadyToInstall -> {
                        pendingPermissionApk = null
                        pendingExpectedSha256 = null
                        activeExpectedSha256 = null
                        _updateUiState.value = UpdateUiState.Idle
                    }
                    is UpdateDownloadState.PermissionRequired -> {
                        pendingPermissionApk = state.apkFile
                        pendingExpectedSha256 = activeExpectedSha256 ?: lastAvailableInfo?.assetDigest
                        _updateUiState.value = UpdateUiState.Error(
                            message = "Kurulum izni gerekli — Ayarlar'dan izin verdikten sonra tekrar dokunun",
                            releaseUrl = state.releaseUrl.ifBlank { lastAvailableInfo?.releaseUrl },
                        )
                    }
                    is UpdateDownloadState.Failed -> {
                        pendingPermissionApk = null
                        pendingExpectedSha256 = null
                        activeExpectedSha256 = null
                        _updateUiState.value = UpdateUiState.Error(
                            message = state.message,
                            releaseUrl = state.releaseUrl?.takeIf { it.isNotBlank() }
                                ?: lastAvailableInfo?.releaseUrl,
                        )
                    }
                    is UpdateDownloadState.Cancelled -> {
                        pendingPermissionApk = null
                        pendingExpectedSha256 = null
                        activeExpectedSha256 = null
                        _updateUiState.value = UpdateUiState.Idle
                    }
                }
            }
        }
    }

    // --- Güncelleme Yönetimi (GitHub Releases) ---

    fun onUpdateRowClick() {
        if (tryResumePendingInstall()) return
        checkForUpdates(manual = true)
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (_updateUiState.value is UpdateUiState.Checking ||
            _updateUiState.value is UpdateUiState.Downloading
        ) {
            return
        }
        _updateUiState.value = UpdateUiState.Checking

        viewModelScope.launch {
            val result = updateRepository.checkForUpdates(force = manual, notifyIfNew = false)
            result.fold(
                onSuccess = { info ->
                    if (info == null) {
                        lastAvailableInfo = null
                        _updateUiState.value = UpdateUiState.UpToDate(
                            version = com.ysiken.music.BuildConfig.VERSION_NAME,
                            checkedAtMillis = System.currentTimeMillis(),
                        )
                    } else if (info.isNewer) {
                        lastAvailableInfo = info
                        _updateUiState.value = UpdateUiState.Available(info)
                    } else {
                        lastAvailableInfo = null
                        _updateUiState.value = UpdateUiState.UpToDate(
                            version = info.currentVersion,
                            checkedAtMillis = System.currentTimeMillis(),
                        )
                    }
                },
                onFailure = { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error // WP-09 S1: iptal hata durumuna düşmez
                    _updateUiState.value = UpdateUiState.Error(
                        message = error.localizedMessage ?: "Güncelleme kontrolü başarısız oldu",
                        releaseUrl = lastAvailableInfo?.releaseUrl,
                    )
                },
            )
        }
    }

    fun dismissUpdateDialog() {
        if (_updateUiState.value is UpdateUiState.Available) {
            _updateUiState.value = UpdateUiState.Idle
        }
    }

    fun ignoreUpdate(tag: String) {
        settingsRepository.setIgnoredUpdateTag(tag)
        lastAvailableInfo = null
        pendingPermissionApk = null
        pendingExpectedSha256 = null
        activeExpectedSha256 = null
        updateRepository.resetDownloadState()
        _updateUiState.value = UpdateUiState.Idle
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        settingsRepository.setAutoCheckUpdates(enabled)
    }

    fun startDownload(
        downloadUrl: String,
        fileName: String,
        expectedSha256: String? = null,
        releaseUrl: String? = null,
    ): Boolean {
        val availableInfo = (_updateUiState.value as? UpdateUiState.Available)?.updateInfo ?: lastAvailableInfo
        val resolvedSha256 = expectedSha256 ?: availableInfo?.assetDigest
        val resolvedReleaseUrl = releaseUrl ?: availableInfo?.releaseUrl

        val pendingApk = pendingPermissionApk
        if (pendingApk != null && pendingApk.isFile && updateRepository.canInstallPackages()) {
            val pendingSha256 = pendingExpectedSha256 ?: resolvedSha256
            launchPendingInstall(pendingApk, pendingSha256, resolvedReleaseUrl)
            return true
        }

        if (!updateRepository.ensureInstallPermission()) {
            return false
        }

        pendingPermissionApk = null
        pendingExpectedSha256 = null
        activeExpectedSha256 = resolvedSha256
        UpdateDownloadService.start(
            context = appContext,
            downloadUrl = downloadUrl,
            fileName = fileName,
            expectedSha256 = resolvedSha256,
            releaseUrl = resolvedReleaseUrl,
        )
        return true
    }

    private fun tryResumePendingInstall(): Boolean {
        val pendingApk = pendingPermissionApk ?: return false
        if (!pendingApk.isFile) {
            pendingPermissionApk = null
            pendingExpectedSha256 = null
            return false
        }
        if (!updateRepository.canInstallPackages()) {
            updateRepository.ensureInstallPermission()
            return true
        }
        val sha256 = pendingExpectedSha256 ?: lastAvailableInfo?.assetDigest
        launchPendingInstall(pendingApk, sha256, lastAvailableInfo?.releaseUrl)
        return true
    }

    private fun launchPendingInstall(
        apkFile: File,
        expectedSha256: String?,
        releaseUrl: String?,
    ) {
        pendingPermissionApk = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                updateRepository.installApk(apkFile, expectedSha256)
            }
            when (result) {
                is InstallResult.Launched -> {
                    pendingExpectedSha256 = null
                    activeExpectedSha256 = null
                    updateRepository.updateDownloadState(UpdateDownloadState.ReadyToInstall(apkFile))
                }
                is InstallResult.PermissionRequired -> {
                    pendingPermissionApk = result.apkFile
                    pendingExpectedSha256 = expectedSha256
                    updateRepository.updateDownloadState(
                        UpdateDownloadState.PermissionRequired(
                            apkFile = result.apkFile,
                            releaseUrl = releaseUrl.orEmpty(),
                        ),
                    )
                }
                is InstallResult.VerificationFailed -> {
                    pendingExpectedSha256 = null
                    activeExpectedSha256 = null
                    updateRepository.updateDownloadState(
                        UpdateDownloadState.Failed(result.reason, releaseUrl),
                    )
                }
                is InstallResult.LaunchFailed -> {
                    pendingExpectedSha256 = null
                    activeExpectedSha256 = null
                    updateRepository.updateDownloadState(
                        UpdateDownloadState.Failed(result.reason, releaseUrl),
                    )
                }
            }
        }
    }
}

/**
 * WP-06 — Shazam rıza anahtarı geçiş kararı: açma isteği ÖNCE açık rıza
 * diyaloğunu ister (edim yalnız "Kabul et" ile yazılır); kapatma doğrudan
 * uygulanır. Diyalog vazgeç ile kapanırsa tercih hiç yazılmaz, anahtar
 * kapalı kalır.
 */
internal enum class ShazamConsentToggle {
    ShowConsentDialog,
    ApplyDisabled,
}

internal fun shazamConsentToggle(enabled: Boolean): ShazamConsentToggle =
    if (enabled) ShazamConsentToggle.ShowConsentDialog else ShazamConsentToggle.ApplyDisabled

/**
 * Veri yedeği sonuç eşlemesi — SAF karar mantığı (Android sınıfı
 * gerektirmez; birim testi doğrudan bu fonksiyonları sınar). Ekran, dönen
 * [BackupMessage.kind] değerine göre strings.xml metnini seçer; yeniden
 * başlatma yalnız geri yükleme başarısında ve veri katmanı bunu isterse
 * ([RestoreOutcome.Success.requiresRestart]) tetiklenir. Reddedilen yedek
 * ve her türlü hata yeniden başlatmadan yalnızca mesaj üretir.
 */
internal enum class BackupMessageKind {
    ExportSuccess,
    RestoreSuccess,
    RestoreRejected,
    Failure,
}

internal data class BackupMessage(
    val kind: BackupMessageKind,
    val detail: String? = null,
    val requiresRestart: Boolean = false,
)

internal fun exportResultDecision(result: Result<BackupInfo>): BackupMessage =
    result.fold(
        onSuccess = { info ->
            BackupMessage(BackupMessageKind.ExportSuccess, detail = info.fileName)
        },
        onFailure = { error -> backupFailureDecision(error) },
    )

internal fun restoreResultDecision(result: Result<RestoreOutcome>): BackupMessage =
    result.fold(
        onSuccess = { outcome ->
            when (outcome) {
                is RestoreOutcome.Success -> BackupMessage(
                    kind = BackupMessageKind.RestoreSuccess,
                    requiresRestart = outcome.requiresRestart,
                )
                is RestoreOutcome.Rejected -> BackupMessage(
                    kind = BackupMessageKind.RestoreRejected,
                    detail = outcome.reason,
                )
            }
        },
        onFailure = { error -> backupFailureDecision(error) },
    )

internal fun backupFailureDecision(error: Throwable): BackupMessage =
    BackupMessage(
        kind = BackupMessageKind.Failure,
        detail = error.localizedMessage?.takeIf { it.isNotBlank() }
            ?: error.javaClass.simpleName,
    )

/** Dışa aktarma için önerilen dosya adı: `ysiken-backup-<yyyyMMdd-HHmm>.zip`. */
internal fun suggestedBackupFileName(now: java.util.Date = java.util.Date()): String =
    "ysiken-backup-${
        java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(now)
    }.zip"

/** Ayarlar ekranındaki YouTube Music eşitleme durumu. */
sealed interface SyncUiState {
    data object Idle : SyncUiState
    data class Running(val scope: SyncScope) : SyncUiState
    data class Finished(val result: SyncResult) : SyncUiState
    data class Failed(val message: String) : SyncUiState
}
