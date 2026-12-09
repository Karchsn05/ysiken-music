package com.ysiken.music.data.settings

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.ysiken.music.core.player.audio.EqSettings
import com.ysiken.music.data.sync.SyncResult
import com.ysiken.music.data.sync.SyncScope
import com.ysiken.music.domain.model.ThemeModeId
import com.ysiken.music.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

enum class ConnectivityMode {
    AUTO,
    DATA_SAVER,
    ALWAYS_OFFLINE,
}

data class AppSettings(
    val autoplayRadio: Boolean = true,
    val loudnessNormalization: Boolean = true,
    /** YTM akış kalitesi: low | medium | high */
    val audioQuality: String = "high",
    /** Cihaza indirme kalitesi: low | medium | high */
    val downloadAudioQuality: String = "high",
    /** Klip modu: video akışı oynat */
    val videoMode: Boolean = false,
    /** Klip kalite tercihi: null = Otomatik (en iyi muxed), aksi halde yükseklik (örn. 720). */
    val videoQuality: Int? = null,
    /** Keşfet'te "Son Dinlenenler" bölümü görünsün mü (dinleme geçmişi). */
    val showListenHistory: Boolean = true,
    /** Recents'ten uygulama kapatılınca müzik devam etsin mi (kural 22:
     *  varsayılan DEVAM — kullanıcının sevdiği mevcut davranış). */
    val continueAfterTaskRemoved: Boolean = true,
    /** Tema modu: PASTEL_PIXEL | RETRO_SYNTHWAVE (tema kilidi 2026-10-05 —
     *  Harbi Cam imha edildi; eski kayıtlı değerler PASTEL_PIXEL'e düşer). */
    val themeMode: String = "RED",
    /** Görev K — yüzen tanıma baloncuğu (Shazam tarzı overlay) açık mı?
     *  Kullanıcı niyeti; gerçek çalışma durumu RecognitionSession.serviceRunning. */
    val floatingRecognition: Boolean = false,
    /** Shazam tanıması için ses imzasının amp.shazam.com'a AĞ ile gönderilmesine
     *  açık kullanıcı rızası. Varsayılan KAPALI: rıza yokken tanıma istemcisine
     *  hiç gidilmez (bkz. SongRecognitionManager.recognize). */
    val shazamConsent: Boolean = false,
    val offlineMode: Boolean = false,
    // VKontakte oturum durumu
    // REV9 Görev 7 (2026-10-06): `vkUser` ölü alanı SİLİNDİ (REV8 K8) — hiçbir
    // kod okumuyordu; SettingsScreen'deki görüntü kullanımı da kaldırıldı.
    val vkConnected: Boolean = false,
    val vkToken: String? = null,
    val jamDisplayName: String = Build.MODEL ?: "Android",
    val connectivityMode: ConnectivityMode = if (offlineMode) ConnectivityMode.ALWAYS_OFFLINE else ConnectivityMode.AUTO,
    val wifiOnlyDownloads: Boolean = false,
    val autoDownloadLiked: Boolean = false,
    val smartOfflineMixEnabled: Boolean = false,
    val smartOfflineMixQuotaMb: Int = 2048,
    val autoCheckUpdates: Boolean = true,
    val lastUpdateCheckTime: Long = 0L,
    /**
     * Son güncelleme denetimi DENEMESİNİN zamanı (başarılı veya başarısız).
     * [lastUpdateCheckTime] yalnız başarılı denetimde yazılır; başarısız
     * denemelerin ardından her açılışta GitHub API'sine gidilmesini önleyen
     * 15 dakikalık backoff bu alanı kullanır.
     */
    val lastUpdateAttemptTime: Long = 0L,
    val ignoredUpdateTag: String? = null,
    val eq: EqSettings = EqSettings(),
    // ─── Faz 5b — YouTube Music seçimli eşitleme ───
    /** Son onaylanan kapsam (SyncScopeDialog varsayılanı olarak hatırlanır). */
    val syncLikedSongs: Boolean = true,
    val syncArtists: Boolean = true,
    val syncPlaylists: Boolean = true,
    // Son eşitleme özeti (Ayarlar satırındaki "Son eşitleme: …").
    val lastSyncAtMillis: Long = 0L,
    val lastSyncSongCount: Int = 0,
    val lastSyncPlaylistCount: Int = 0,
    val lastSyncArtistCount: Int = 0,
    val lastSyncPartial: Boolean = false,
) {
    val syncScope: SyncScope
        get() = SyncScope(
            syncLikedSongs = syncLikedSongs,
            syncArtists = syncArtists,
            syncPlaylists = syncPlaylists,
        )
}

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)

    /**
     * P1-2 (release-readiness): VK token artık Android Keystore AES-256-GCM
     * ile şifrelenip AYRI bir prefs dosyasında (`ysiken_vk_secure`) tutulur;
     * plaintext `ysiken_settings`'e ASLA yazılmaz. Eski plaintext ilk okumada
     * migrate edilip silinir.
     */
    private val vkStore = SecureVkTokenStorage(context)

    /**
     * PERFORMANS (perf-audit P1-5): VK hazırlığı (Keystore AES-GCM çözme +
     * eski plaintext migrasyonu + WebView `CookieManager.getInstance()`
     * yükseltmesi) constructor'da ANA THREAD'de çalışmaz. Hilt grafiği
     * açılışta SettingsRepository'yi main thread'de kurduğundan bu yük
     * ApplicationScope (Dispatchers.IO) üzerinde ertelenir.
     *
     * Token'a ihtiyaç duyan çağıranlar [awaitVkToken] ile hazırlığı bekler;
     * [vkReady] hazırlığın (başarılı ya da fail-closed) bittiğini bildirir.
     * `settings.value.vkToken` hazırlık tamamlanınca kendiliğinden dolar.
     */
    private val _vkReady = MutableStateFlow(false)
    val vkReady: StateFlow<Boolean> = _vkReady

    /** init job'ı ile saveVkSession/logoutVk arasında token yarışını kapatır. */
    private val vkLock = Any()

    /** Kullanıcı oturum açtı/çıktıysa arka plan hazırlığı state'i EZMEZ. */
    @Volatile
    private var vkSessionTouchedByUser = false

    init {
        prefs.edit()
            .remove(LEGACY_KEY_TG_CONNECTED)
            .remove(LEGACY_KEY_TG_PHONE)
            .remove(LEGACY_KEY_TG_API_ID)
            .remove(LEGACY_KEY_TG_API_HASH)
            .apply()
    }

    private val _settings = MutableStateFlow(
        run {
            val resolvedOfflineMode = prefs.getBoolean(KEY_OFFLINE_MODE, false)
            val resolvedConnectivityMode = if (resolvedOfflineMode) {
                ConnectivityMode.ALWAYS_OFFLINE
            } else {
                prefs.getString(KEY_CONNECTIVITY_MODE, null)
                    ?.let { runCatching { ConnectivityMode.valueOf(it) }.getOrNull() }
                    ?.takeIf { it != ConnectivityMode.ALWAYS_OFFLINE }
                    ?: ConnectivityMode.AUTO
            }
            AppSettings(
                autoplayRadio = prefs.getBoolean(KEY_AUTOPLAY, true),
                loudnessNormalization = prefs.getBoolean(KEY_LOUDNESS, true),
                audioQuality = prefs.getString(KEY_QUALITY, "high") ?: "high",
                downloadAudioQuality = prefs.getString(KEY_DOWNLOAD_AUDIO_QUALITY, "high") ?: "high",
                videoMode = prefs.getBoolean(KEY_VIDEO_MODE, false),
                videoQuality = prefs.getInt(KEY_VIDEO_QUALITY, -1).takeIf { it > 0 },
                showListenHistory = prefs.getBoolean(KEY_LISTEN_HISTORY, true),
                continueAfterTaskRemoved = prefs.getBoolean(KEY_CONTINUE_AFTER_TASK_REMOVED, true),
                themeMode = ThemeModeId.canonicalId(prefs.getString(KEY_THEME_MODE, ThemeModeId.DEFAULT.id)),
                floatingRecognition = prefs.getBoolean(KEY_FLOATING_RECOGNITION, false),
                shazamConsent = prefs.getBoolean(KEY_SHAZAM_CONSENT, false),
                offlineMode = resolvedOfflineMode,
                vkConnected = prefs.getBoolean(KEY_VK_CONNECTED, false),
                // P1-5: Keystore çözme/migrasyon constructor'da YAPILMAZ;
                // arka plan hazırlığı tamamlanınca doldurulur (awaitVkToken).
                vkToken = null,
                jamDisplayName = prefs.getString(KEY_JAM_DISPLAY_NAME, Build.MODEL) ?: Build.MODEL,
                connectivityMode = resolvedConnectivityMode,
                wifiOnlyDownloads = prefs.getBoolean(KEY_WIFI_ONLY_DOWNLOADS, false),
                autoDownloadLiked = prefs.getBoolean(KEY_AUTO_DOWNLOAD_LIKED, false),
                smartOfflineMixEnabled = prefs.getBoolean(KEY_SMART_OFFLINE_MIX_ENABLED, false),
                smartOfflineMixQuotaMb = prefs.getInt(KEY_SMART_OFFLINE_MIX_QUOTA_MB, 2048),
                autoCheckUpdates = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true),
                lastUpdateCheckTime = prefs.getLong(KEY_LAST_UPDATE_CHECK_TIME, 0L),
                lastUpdateAttemptTime = prefs.getLong(KEY_LAST_UPDATE_ATTEMPT_TIME, 0L),
                ignoredUpdateTag = prefs.getString(KEY_IGNORED_UPDATE_TAG, null),
                eq = EqSettingsCodec.decode(prefs.getString(KEY_EQ, null)),
                syncLikedSongs = prefs.getBoolean(KEY_SYNC_LIKED_SONGS, true),
                syncArtists = prefs.getBoolean(KEY_SYNC_ARTISTS, true),
                syncPlaylists = prefs.getBoolean(KEY_SYNC_PLAYLISTS, true),
                lastSyncAtMillis = prefs.getLong(KEY_LAST_SYNC_AT, 0L),
                lastSyncSongCount = prefs.getInt(KEY_LAST_SYNC_SONGS, 0),
                lastSyncPlaylistCount = prefs.getInt(KEY_LAST_SYNC_PLAYLISTS, 0),
                lastSyncArtistCount = prefs.getInt(KEY_LAST_SYNC_ARTISTS, 0),
                lastSyncPartial = prefs.getBoolean(KEY_LAST_SYNC_PARTIAL, false),
            )
        }
    )
    val settings: StateFlow<AppSettings> = _settings
    val jamDisplayName: Flow<String> = _settings.map { it.jamDisplayName }

    /**
     * P1-5: Constructor'da yalnız KUYRUKLANIR. Üretimde [appScope]
     * `Dispatchers.IO`'dur; Keystore çözme/migrasyon ve `CookieManager`
     * ilk erişimi ana thread'i bloklamaz. (Birim testleri Unconfined scope
     * verirse init anında tamamlanır — mevcut migrasyon testi sözleşmesi
     * böylece korunur.)
     */
    private val vkInitJob: Job = appScope.launch { initializeVkSession() }

    /**
     * VK hazırlığı (Keystore + cookie yükseltmesi) bitene kadar bekler.
     * Fail-closed sonuçta null döner; çağıran token yokken yeniden giriş
     * akışına düşmelidir.
     */
    suspend fun awaitVkToken(): String? {
        vkInitJob.join()
        return _settings.value.vkToken
    }

    private fun initializeVkSession() {
        try {
            val loaded = runCatching { migrateLegacyVkToken() }
                .onFailure { android.util.Log.w(TAG, "VK token yüklenemedi; fail-closed", it) }
                .getOrNull()
            synchronized(vkLock) {
                if (!vkSessionTouchedByUser && loaded != null) {
                    _settings.value = _settings.value.copy(vkToken = loaded)
                }
            }
            runCatching { upgradeLegacyVkCookieIfNeeded() }
                .onFailure { android.util.Log.w(TAG, "VK cookie upgrade failed", it) }
        } finally {
            _vkReady.value = true
        }
    }

    /**
     * Eski OAuth token'ı aktif WebView oturum çerezleriyle yükseltir.
     * `CookieManager.getInstance()` WebView sağlayıcısını başlatabildiğinden
     * yalnız arka plan hazırlığından çağrılır; kullanıcı bu arada oturum
     * değiştirdiyse state EZİLMEZ.
     */
    private fun upgradeLegacyVkCookieIfNeeded() {
        val snapshot = synchronized(vkLock) {
            if (vkSessionTouchedByUser) null else _settings.value
        } ?: return
        val currentToken = snapshot.vkToken
        if (!snapshot.vkConnected || currentToken?.contains("remixsid") == true) return

        val cm = runCatching { android.webkit.CookieManager.getInstance() }.getOrNull() ?: return
        val domains = listOf("https://vk.ru", "https://m.vk.ru", "https://vk.com", "https://login.vk.com", "https://id.vk.com")
        val sb = StringBuilder()
        for (domain in domains) {
            val c = cm.getCookie(domain).orEmpty()
            if (c.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("; ")
                sb.append(c)
            }
        }
        val cookies = sb.toString()
        if (cookies.contains("remixsid")) {
            // P1-2: çerez yükseltmesi de güvenli depoya yazılır;
            // plaintext prefs'e asla dönülmez. Yazma başarısızsa token
            // oturum-içi kalır. Kullanıcı bu arada çıkış yaptıysa yazma
            // logout'u geri getirmesin diye kontrol kilit altında.
            synchronized(vkLock) {
                if (vkSessionTouchedByUser) return
                runCatching { vkStore.save(cookies) }
                    .onFailure { android.util.Log.w(TAG, "VK cookie upgrade secure save failed", it) }
                _settings.value = _settings.value.copy(vkToken = cookies)
            }
        }
    }

    /**
     * P1-2 migrasyonu: eski sürümler VK token'ı `ysiken_settings` içinde
     * plaintext yazıyordu. İlk okumada token güvenli depoya taşınır ve
     * plaintext KOŞULSUZ silinir — şifreleme başarısız olsa bile plaintext
     * diskte kalamaz (bu durumda token yalnız oturum-içi yaşar; kullanıcı
     * yeniden giriş yapar; `SecureYouTubeSessionStorage`'ın "misafir moduna
     * dön" doktriniyle bilinçli uyumlu).
     */
    private fun migrateLegacyVkToken(): String? = synchronized(vkLock) {
        // Kullanıcı oturum açtı/çıktıysa eski token'ı DİRİLTME (logout kalıcı olsun).
        if (vkSessionTouchedByUser) return@synchronized null
        val legacy = prefs.getString(KEY_VK_TOKEN, null) ?: return@synchronized vkStore.load()
        val persisted = runCatching { vkStore.save(legacy) }.getOrDefault(false)
        prefs.edit().remove(KEY_VK_TOKEN).apply()
        if (!persisted) {
            android.util.Log.w(
                TAG,
                "VK token secure migration failed — plaintext removed; token is session-only",
            )
        }
        legacy
    }

    fun setLoudnessNormalization(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOUDNESS, enabled).apply()
        _settings.value = _settings.value.copy(loudnessNormalization = enabled)
    }

    fun setAudioQuality(quality: String) {
        prefs.edit().putString(KEY_QUALITY, quality).apply()
        _settings.value = _settings.value.copy(audioQuality = quality)
    }

    fun setDownloadAudioQuality(quality: String) {
        prefs.edit().putString(KEY_DOWNLOAD_AUDIO_QUALITY, quality).apply()
        _settings.value = _settings.value.copy(downloadAudioQuality = quality)
    }

    fun setVideoMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VIDEO_MODE, enabled).apply()
        _settings.value = _settings.value.copy(videoMode = enabled)
    }

    fun setVideoQuality(height: Int?) {
        prefs.edit().putInt(KEY_VIDEO_QUALITY, height ?: -1).apply()
        _settings.value = _settings.value.copy(videoQuality = height)
    }

    fun setListenHistory(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LISTEN_HISTORY, enabled).apply()
        _settings.value = _settings.value.copy(showListenHistory = enabled)
    }

    fun setContinueAfterTaskRemoved(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CONTINUE_AFTER_TASK_REMOVED, enabled).apply()
        _settings.value = _settings.value.copy(continueAfterTaskRemoved = enabled)
    }

    fun setThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
        _settings.value = _settings.value.copy(themeMode = mode)
    }

    fun setJamDisplayName(name: String) {
        prefs.edit().putString(KEY_JAM_DISPLAY_NAME, name).apply()
        _settings.value = _settings.value.copy(jamDisplayName = name)
    }

    /** Görev K: yüzen tanıma baloncuğu tercihi (servisi Başlatan/Durduran
     *  ViewModel/Tile'dır — burada yalnız niyet saklanır). */
    fun setFloatingRecognition(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FLOATING_RECOGNITION, enabled).apply()
        _settings.value = _settings.value.copy(floatingRecognition = enabled)
    }

    /** Shazam ağ rızası tercihi (varsayılan KAPALI). Rıza verilmeden
     *  SongRecognitionManager amp.shazam.com'a hiç gitmez. */
    fun setShazamConsent(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHAZAM_CONSENT, enabled).apply()
        _settings.value = _settings.value.copy(shazamConsent = enabled)
    }

    fun setOfflineMode(enabled: Boolean) {
        val nextMode = if (enabled) {
            val current = _settings.value.connectivityMode
            if (current != ConnectivityMode.ALWAYS_OFFLINE) {
                prefs.edit().putString(KEY_PREVIOUS_CONNECTIVITY_MODE, current.name).apply()
            }
            ConnectivityMode.ALWAYS_OFFLINE
        } else {
            val saved = prefs.getString(KEY_PREVIOUS_CONNECTIVITY_MODE, null)
                ?.let { runCatching { ConnectivityMode.valueOf(it) }.getOrNull() }
                ?.takeIf { it != ConnectivityMode.ALWAYS_OFFLINE }
            saved ?: ConnectivityMode.AUTO
        }
        prefs.edit()
            .putBoolean(KEY_OFFLINE_MODE, enabled)
            .putString(KEY_CONNECTIVITY_MODE, nextMode.name)
            .apply()
        _settings.update { it.copy(offlineMode = enabled, connectivityMode = nextMode) }
    }

    fun setConnectivityMode(mode: ConnectivityMode) {
        val offline = mode == ConnectivityMode.ALWAYS_OFFLINE
        prefs.edit()
            .putString(KEY_CONNECTIVITY_MODE, mode.name)
            .putBoolean(KEY_OFFLINE_MODE, offline)
            .apply()
        _settings.update { it.copy(connectivityMode = mode, offlineMode = offline) }
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY_DOWNLOADS, enabled).apply()
        _settings.update { it.copy(wifiOnlyDownloads = enabled) }
    }

    fun setAutoDownloadLiked(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_DOWNLOAD_LIKED, enabled).apply()
        _settings.update { it.copy(autoDownloadLiked = enabled) }
    }

    fun setSmartOfflineMixEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SMART_OFFLINE_MIX_ENABLED, enabled).apply()
        _settings.update { it.copy(smartOfflineMixEnabled = enabled) }
    }

    fun setSmartOfflineMixQuotaMb(quotaMb: Int) {
        prefs.edit().putInt(KEY_SMART_OFFLINE_MIX_QUOTA_MB, quotaMb).apply()
        _settings.update { it.copy(smartOfflineMixQuotaMb = quotaMb) }
    }

    fun saveVkSession(user: String, token: String) {
        // P1-5: arka plan VK hazırlığı bu oturumu ezmesin (state + disk).
        synchronized(vkLock) {
            vkSessionTouchedByUser = true
            prefs.edit()
                .putBoolean(KEY_VK_CONNECTED, true)
                // P1-2: legacy plaintext anahtarı da temizlenir — geri yazma yolu
                // kapatıldı (token artık yalnız SecureVkTokenStorage'a gider).
                .remove(KEY_VK_TOKEN)
                .apply()
            val persisted = runCatching { vkStore.save(token) }.getOrDefault(false)
            if (!persisted) {
                android.util.Log.w(TAG, "VK token güvenli depoya yazılamadı — oturum-içi kalır")
            }
            _settings.value = _settings.value.copy(
                vkConnected = true,
                vkToken = token,
            )
        }
    }

    fun logoutVk() {
        // P1-5: arka plan hazırlığı çıkıştan sonra token'ı geri yazmasın (state + disk).
        synchronized(vkLock) {
            vkSessionTouchedByUser = true
            prefs.edit()
                .putBoolean(KEY_VK_CONNECTED, false)
                .remove(KEY_VK_TOKEN)
                .apply()
            runCatching { vkStore.clear() }
                .onFailure { android.util.Log.w(TAG, "VK güvenli depo temizlenemedi", it) }
            _settings.value = _settings.value.copy(
                vkConnected = false,
                vkToken = null,
            )
        }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, enabled).apply()
        _settings.value = _settings.value.copy(autoCheckUpdates = enabled)
    }

    fun setLastUpdateCheckTime(timestamp: Long) {
        prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_TIME, timestamp).apply()
        _settings.value = _settings.value.copy(lastUpdateCheckTime = timestamp)
    }

    /**
     * Son denetim DENEMESİNİN zamanını yazar (başarı/başarısızlık ayrımı
     * yapmadan). SharedPreferences'a yeni anahtar eklendiği için eski
     * kurulumlarda migration gerekmez; yoksa varsayılan 0 okunur.
     */
    fun setLastUpdateAttemptTime(timestamp: Long) {
        prefs.edit().putLong(KEY_LAST_UPDATE_ATTEMPT_TIME, timestamp).apply()
        _settings.value = _settings.value.copy(lastUpdateAttemptTime = timestamp)
    }

    fun setIgnoredUpdateTag(tag: String?) {
        prefs.edit().putString(KEY_IGNORED_UPDATE_TAG, tag).apply()
        _settings.value = _settings.value.copy(ignoredUpdateTag = tag)
    }

    // ─────────────── Faz 5b — YouTube Music eşitleme tercihleri ───────────────

    /** Kullanıcının onayladığı son kapsamı kalıcılaştırır (sonraki diyalog varsayılanı). */
    fun setSyncScope(scope: SyncScope) {
        prefs.edit()
            .putBoolean(KEY_SYNC_LIKED_SONGS, scope.syncLikedSongs)
            .putBoolean(KEY_SYNC_ARTISTS, scope.syncArtists)
            .putBoolean(KEY_SYNC_PLAYLISTS, scope.syncPlaylists)
            .apply()
        _settings.update {
            it.copy(
                syncLikedSongs = scope.syncLikedSongs,
                syncArtists = scope.syncArtists,
                syncPlaylists = scope.syncPlaylists,
            )
        }
    }

    /**
     * Başarılı/kısmi eşitlemenin özetini yazar. [SyncResult.skipped] ise
     * (onay yok / oturum yok) hiçbir şey kaydedilmez — "son eşitleme" yanlış
     * biçimde güncellenmez.
     */
    fun recordSyncResult(result: SyncResult) {
        if (result.skipped) return
        prefs.edit()
            .putLong(KEY_LAST_SYNC_AT, result.completedAtMillis)
            .putInt(KEY_LAST_SYNC_SONGS, result.songsSynced)
            .putInt(KEY_LAST_SYNC_PLAYLISTS, result.playlistsSynced)
            .putInt(KEY_LAST_SYNC_ARTISTS, result.artistsSynced)
            .putBoolean(KEY_LAST_SYNC_PARTIAL, result.partial)
            .apply()
        _settings.update {
            it.copy(
                lastSyncAtMillis = result.completedAtMillis,
                lastSyncSongCount = result.songsSynced,
                lastSyncPlaylistCount = result.playlistsSynced,
                lastSyncArtistCount = result.artistsSynced,
                lastSyncPartial = result.partial,
            )
        }
    }

    private var eqPersistJob: Job? = null
    private val eqPersistMutex = Mutex()

    @Synchronized
    fun updateEq(
        transform: (EqSettings) -> EqSettings,
        immediate: Boolean = false,
    ) {
        val current = _settings.value
        val next = transform(current.eq).sanitized()
        if (next == current.eq) return

        // In-memory update is instant so audio updates in real time
        _settings.value = current.copy(eq = next)

        eqPersistJob?.cancel()
        if (immediate) {
            eqPersistJob = appScope.launch { persistEq() }
        } else {
            eqPersistJob = appScope.launch {
                delay(250)
                persistEq()
            }
        }
    }

    @Synchronized
    fun flushEq() {
        eqPersistJob?.cancel()
        eqPersistJob = appScope.launch { persistEq() }
    }

    private suspend fun persistEq() {
        eqPersistMutex.withLock {
            val eq = _settings.value.eq
            runCatching {
                check(prefs.edit().putString(KEY_EQ, EqSettingsCodec.encode(eq)).commit())
            }.onFailure { android.util.Log.w("SettingsRepository", "EQ persist failed", it) }
        }
    }

    // REV9 Görev 7 (2026-10-06): `update(key, value)` yardımcısı SİLİNDİ (REV8
    // K9/F13 tuzağı) — key parametresini yok sayıp daima loudnessNormalization
    // kopyalıyordu; tek çağıranı setLoudnessNormalization gövdeye alındı. İkinci
    // bir bool ayar bu yardımcıyla eklenirken sessiz veri bozulması riski bitti.

    private companion object {
        const val TAG = "SettingsRepository"
        const val KEY_EQ = "eq_settings_v1"
        const val KEY_AUTOPLAY = "autoplay_radio"
        const val KEY_LOUDNESS = "loudness_normalization"
        const val KEY_QUALITY = "audio_quality"
        const val KEY_VIDEO_MODE = "video_mode"
        const val KEY_VIDEO_QUALITY = "video_quality"
        const val KEY_LISTEN_HISTORY = "show_listen_history"
        const val KEY_CONTINUE_AFTER_TASK_REMOVED = "continue_after_task_removed"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_VK_CONNECTED = "vk_connected"
        // REV9: KEY_VK_USER kaldırıldı — okuyucusuz ölü alanla birlikte.
        // P1-2: KEY_VK_TOKEN yalnızca eski plaintext'i okumak/silmek için
        // kullanılır; yeni token yazımları SecureVkTokenStorage'a gider.
        const val KEY_VK_TOKEN = "vk_token"
        const val LEGACY_KEY_TG_CONNECTED = "tg_connected"
        const val LEGACY_KEY_TG_PHONE = "tg_phone"
        const val LEGACY_KEY_TG_API_ID = "tg_api_id"
        const val LEGACY_KEY_TG_API_HASH = "tg_api_hash"
        const val KEY_JAM_DISPLAY_NAME = "jam_display_name"
        const val KEY_FLOATING_RECOGNITION = "floating_recognition"
        const val KEY_SHAZAM_CONSENT = "shazam_consent"
        private const val KEY_OFFLINE_MODE = "offline_mode"
        private const val KEY_CONNECTIVITY_MODE = "connectivity_mode"
        private const val KEY_PREVIOUS_CONNECTIVITY_MODE = "previous_connectivity_mode"
        private const val KEY_DOWNLOAD_AUDIO_QUALITY = "download_audio_quality"
        private const val KEY_WIFI_ONLY_DOWNLOADS = "wifi_only_downloads"
        private const val KEY_AUTO_DOWNLOAD_LIKED = "auto_download_liked"
        private const val KEY_SMART_OFFLINE_MIX_ENABLED = "smart_offline_mix_enabled"
        private const val KEY_SMART_OFFLINE_MIX_QUOTA_MB = "smart_offline_mix_quota_mb"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        private const val KEY_LAST_UPDATE_CHECK_TIME = "last_update_check_time"
        private const val KEY_LAST_UPDATE_ATTEMPT_TIME = "last_update_attempt_time"
        private const val KEY_IGNORED_UPDATE_TAG = "ignored_update_tag"
        // Faz 5b — seçimli YouTube Music eşitleme
        private const val KEY_SYNC_LIKED_SONGS = "yt_sync_liked_songs"
        private const val KEY_SYNC_ARTISTS = "yt_sync_artists"
        private const val KEY_SYNC_PLAYLISTS = "yt_sync_playlists"
        private const val KEY_LAST_SYNC_AT = "yt_last_sync_at"
        private const val KEY_LAST_SYNC_SONGS = "yt_last_sync_songs"
        private const val KEY_LAST_SYNC_PLAYLISTS = "yt_last_sync_playlists"
        private const val KEY_LAST_SYNC_ARTISTS = "yt_last_sync_artists"
        private const val KEY_LAST_SYNC_PARTIAL = "yt_last_sync_partial"
    }
}
