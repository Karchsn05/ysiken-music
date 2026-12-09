package com.ysiken.music.ui.settings
import androidx.compose.ui.res.stringResource
import com.ysiken.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.ysiken.music.data.updater.UpdateUiState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.hilt.navigation.compose.hiltViewModel
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ysiken.music.data.auth.YouTubeAuthState
import com.ysiken.music.data.auth.YouTubeCookie
import com.ysiken.music.data.jam.JamController
import com.ysiken.music.ui.components.GlassCard
import com.ysiken.music.ui.components.GlassCircleButton
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogHeader
import com.ysiken.music.ui.components.GlassDialogPanel
import com.ysiken.music.ui.components.GlassHeaderCapsule
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.GlassTextField
import com.ysiken.music.ui.components.GlassTokens
import com.ysiken.music.ui.components.LocalGlassContentColor
import com.ysiken.music.ui.components.MiniSwitch
import com.ysiken.music.ui.components.LiquidMultiChoiceRow
import com.ysiken.music.ui.settings.sync.SyncScopeDialog
import com.ysiken.music.ui.settings.sync.formatLastSyncSummary
import com.ysiken.music.ui.theme.AppThemeMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.draw.scale

/**
 * Ayarlar — 2026-10-06 SADELEŞTİRME (Görev B):
 * Material ListItem'ların devasa satırları KALDIRILDI; Kitaplık FlatListRow
 * ruhuyla kompakt satır dili (~48-56dp): ikonsuz sade metin + STANDART boyut
 * M3 Switch (büyütme YOK). Açıklamalar ya silindi ya tek kısa soluk satıra
 * indi. Section başlıkları TEK TİP: küçük, soluk, uppercase — aksan renk YOK
 * (renk yalnız seçim/durumda). İşlev akışı DEĞİŞMEDİ: tema 2 kart, 3 switch
 *  (Recents'ten Kapatınca Müzik DAHİL), Ses Kalitesi çipleri, VK
 * oturum + çıkış, Jam kartı, önbellek girişi, geri çıkış.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenCache: () -> Unit,
    onOpenEq: () -> Unit = {},
    glassTint: Color = Color.Unspecified,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val updateUiState by viewModel.updateUiState.collectAsStateWithLifecycle()
    // Play kurulumunda self-update kapalı: sürüm satırı bilgi verir, ağa çıkmaz.
    val updateSection = updateSectionUi(
        isPlayManaged = viewModel.isPlayManaged,
        updateState = updateUiState,
    )
    val youTubeAuthState by viewModel.youTubeAuthState.collectAsStateWithLifecycle()
    val syncUiState by viewModel.syncUiState.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val appTheme = com.ysiken.music.ui.theme.LocalAppTheme.current
    val scrollState = rememberScrollState()

    // SABİT CAM ÜST BAR: başlık sabit, içerik camın altından akar (overlay)
    val density = androidx.compose.ui.platform.LocalDensity.current
    var headerHeightPx by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val headerSpacing = with(density) { headerHeightPx.toDp() } + GlassTokens.HeaderOffset

    // rememberSaveable: ekran döndüğünde/yeniden yaratıldığında giriş diyaloğu
    // kapanmasın.
    var showVkDialog by rememberSaveable { mutableStateOf(false) }

    var showYouTubeLoginDialog by rememberSaveable { mutableStateOf(false) }

    // Faz 5b — eşitleme yalnız bu onay penceresi açılıp kullanıcı "Başlat"
    // dedikten sonra çalışır. Oturum açmak / ekranı açmak tetiklemez.
    var showSyncDialog by rememberSaveable { mutableStateOf(false) }

    // WP-06 — Shazam rıza diyaloğu: yalnız anahtarı AÇMA denemesinde açılır;
    // "Vazgeç"te tercih yazılmaz (anahtar kapalı kalır).
    var showShazamConsentDialog by rememberSaveable { mutableStateOf(false) }
    val syncRunning = syncUiState is SyncUiState.Running
    val youTubeSignedIn = youTubeAuthState as? YouTubeAuthState.SignedIn
    val youTubeSigningIn = youTubeAuthState is YouTubeAuthState.SigningIn
    val youTubeError = (youTubeAuthState as? YouTubeAuthState.Error)?.message
    val lastSyncSummary = formatLastSyncSummary(
        lastSyncAtMillis = settings.lastSyncAtMillis,
        songCount = settings.lastSyncSongCount,
        playlistCount = settings.lastSyncPlaylistCount,
        artistCount = settings.lastSyncArtistCount,
        partial = settings.lastSyncPartial,
    )

    // --- Veri yedeği: SAF dosya seçimi + ViewModel güdümlü sonuç akışı ---
    val backupInProgress by viewModel.backupInProgress.collectAsStateWithLifecycle()
    val backupMessage by viewModel.backupMessage.collectAsStateWithLifecycle()
    val restoreConfirmPending by viewModel.restoreConfirmPending.collectAsStateWithLifecycle()

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) viewModel.exportBackup(uri)
    }
    val restoreBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        // Seçim yalnız onay diyaloğunu açar; import onaydan sonra çalışır.
        if (uri != null) viewModel.requestRestoreConfirmation(uri)
    }

    LaunchedEffect(backupMessage) {
        val message = backupMessage ?: return@LaunchedEffect
        val text = when (message.kind) {
            BackupMessageKind.ExportSuccess -> context.getString(
                R.string.backup_export_success_fmt,
                message.detail.orEmpty(),
            )
            BackupMessageKind.RestoreSuccess -> context.getString(
                if (message.requiresRestart) {
                    R.string.backup_restore_success_restart
                } else {
                    R.string.backup_restore_success
                },
            )
            BackupMessageKind.RestoreRejected -> context.getString(
                R.string.backup_restore_rejected_fmt,
                message.detail.orEmpty(),
            )
            BackupMessageKind.Failure -> {
                if (message.detail.isNullOrBlank()) {
                    context.getString(R.string.backup_failed_generic)
                } else {
                    context.getString(R.string.backup_failed_fmt, message.detail)
                }
            }
        }
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        if (message.kind == BackupMessageKind.RestoreSuccess && message.requiresRestart) {
            // Toast'ın görünmesi için kısa süre; ardından uygulama yeniden başlar.
            // Reddedilen yedek ve hatalar buraya girmez (yeniden başlatma YOK).
            delay(900)
            if (!restartApplicationAfterRestore(context)) {
                viewModel.consumeBackupMessage()
            }
        } else {
            viewModel.consumeBackupMessage()
        }
    }

    LaunchedEffect(syncUiState) {
        when (val state = syncUiState) {
            is SyncUiState.Failed -> {
                Toast.makeText(
                    context,
                    context.getString(R.string.yt_sync_failed_toast, state.message),
                    Toast.LENGTH_LONG,
                ).show()
                viewModel.consumeSyncUiState()
            }
            is SyncUiState.Finished -> {
                if (state.result.partial || state.result.warnings.isNotEmpty()) {
                    val base = context.getString(R.string.yt_sync_partial_toast)
                    val detail = state.result.warnings.firstOrNull()
                    Toast.makeText(
                        context,
                        if (detail != null) "$base\n$detail" else base,
                        Toast.LENGTH_LONG,
                    ).show()
                }
                viewModel.consumeSyncUiState()
            }
            else -> Unit
        }
    }

    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxSize()
            .background(appTheme.backgroundBrush),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(top = headerSpacing, bottom = GlassTokens.BottomListPad),
        ) {
            // Görev E (2026-10-06): "UYGULAMA TEMASI" → "RENK PALETİ" + kompakt
            // swatch grid (kullanıcı: "renk paleti tarzında yeni isim, yeni
            // renkler eklensin, tuşlar küçülsün").
            SectionHeader("Renk Paleti")

            // Kompakt swatch grid: 3 sütun, her hücre ~64dp — küçük çift renkli
            // daire + altında kısa ad; seçili hücrede aksan kenarlık + aksan ad.
            val paletteRows = AppThemeMode.entries.toList().chunked(3)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                paletteRows.forEach { rowModes ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowModes.forEach { mode ->
                            ThemeSwatchCell(
                                mode = mode,
                                isSelected = settings.themeMode == mode.id,
                                onClick = { viewModel.setThemeMode(mode.id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // Son satır eksikse boş hücrelerle grid hizası korunur.
                        repeat(3 - rowModes.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            SectionHeader("Dinleme")

            SettingSwitchRow(
                title = "Dinleme Geçmişi (Keşfet)",
                checked = settings.showListenHistory,
                onCheckedChange = viewModel::setListenHistory,
            )
            SettingSwitchRow(
                title = "Ses Normalizasyonu",
                subtitle = "Şarkılar arası ses seviyesini dengeler",
                checked = settings.loudnessNormalization,
                onCheckedChange = viewModel::setLoudness,
            )
            SettingRow(
                title = "Ekolayzer",
                subtitle = if (settings.eq.enabled) {
                    "Açık · ${com.ysiken.music.core.player.audio.EqPresets.label(settings.eq.presetId)}"
                } else {
                    "Kapalı · Flat"
                },
                onClick = onOpenEq,
            )
            SettingSwitchRow(
                title = "Recents'ten Kapatınca Müzik",
                subtitle = "Uygulamadan çıkınca çalma sürer",
                checked = settings.continueAfterTaskRemoved,
                onCheckedChange = viewModel::setContinueAfterTaskRemoved,
            )
            SettingSwitchRow(
                title = "Çevrimdışı Mod",
                subtitle = "İnternet bağlantısını yok sayar, yalnızca indirilmiş ve önbellekteki müzikleri çalar.",
                icon = Icons.Filled.CloudOff,
                checked = settings.offlineMode,
                onCheckedChange = viewModel::setOfflineMode,
            )

            // Ses Kalitesi: akıcı morphing göstergeli LiquidMultiChoiceRow (DEVİR 14 Görev 5)
            SettingRow(
                title = "Çalma Kalitesi",
                subtitle = "Akış sırasında çalınan ses kalitesi",
            )
            LiquidMultiChoiceRow(
                items = listOf("low", "medium", "high"),
                selectedItem = settings.audioQuality,
                onItemSelected = viewModel::setAudioQuality,
                itemLabel = {
                    when (it) {
                        "low" -> "Düşük"
                        "medium" -> "Orta"
                        "high" -> "Yüksek"
                        else -> it
                    }
                },
                equalWidth = true,
                backdrop = backdrop,
                tint = glassTint,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GlassTokens.PadScreenH),
            )

            SectionHeader("Hesaplar")

            // YouTube Music: RiMusic tarzı WebView + çerez girişi.
            // Client ID / GMS / tarayıcı yönlendirmesi YOKTUR; giriş isteğe
            // bağlıdır ve oturum yokken InnerTube anonim çalışır.
            val youTubeSubtitle = when {
                youTubeSignedIn != null -> buildString {
                    append(youTubeSignedIn.account.label)
                    append('\n')
                    append(
                        when {
                            syncRunning -> context.getString(R.string.yt_sync_running)
                            lastSyncSummary != null -> lastSyncSummary
                            else -> context.getString(R.string.yt_sync_no_history)
                        },
                    )
                }
                youTubeSigningIn -> stringResource(R.string.youtube_account_connecting)
                else -> youTubeError ?: stringResource(R.string.youtube_account_signed_out)
            }

            SettingRow(
                title = stringResource(R.string.youtube_account_title),
                subtitle = youTubeSubtitle,
                onClick = if (youTubeSignedIn != null) {
                    { showSyncDialog = true }
                } else {
                    null
                },
                trailing = {
                    when {
                        youTubeSignedIn != null -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                enabled = !syncRunning,
                                onClick = { showSyncDialog = true },
                            ) {
                                Text(stringResource(R.string.yt_sync_action))
                            }
                            TextButton(
                                onClick = {
                                    // Yalnız YouTube/Google web çerezlerini sil;
                                    // VK gibi diğer WebView oturumları korunur.
                                    // Çerez temizliği başarısız olsa bile şifreli
                                    // oturum mutlaka silinmeli.
                                    runCatching { clearYouTubeWebCookies() }
                                    viewModel.logoutYouTube()
                                },
                            ) {
                                Text(stringResource(R.string.youtube_sign_out))
                            }
                        }
                        youTubeSigningIn -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        else -> TextButton(
                            onClick = { showYouTubeLoginDialog = true },
                        ) {
                            Text(stringResource(R.string.youtube_sign_in))
                        }
                    }
                },
            )

            SettingRow(
                title = "VK Müzik",
                // REV9 Görev 7 (2026-10-06): settings.vkUser ölü alanı silindiği
                // için hesap adı gösterimi "Bağlı"ya indirildi (REV8 K8).
                subtitle = if (settings.vkConnected) {
                    "Bağlı"
                } else {
                    "Bağlı değil"
                },
                trailing = {
                    if (settings.vkConnected) {
                        TextButton(onClick = viewModel::logoutVk) { Text(stringResource(R.string.action_logout)) }
                    } else {
                        TextButton(onClick = { showVkDialog = true }) { Text(stringResource(R.string.action_login)) }
                    }
                },
            )
            SectionHeader("Sesle Şarkı Bulma")

            // Gerçek parmak izi tanıma (Shazam protokolü): anahtar/ayar GEREKTİRMEZ.
            // Uzun açıklama paragrafı KALDIRILDI — tek kısa soluk satır.
            // REV10 P3-13 — onClick'siz bilgi satırı buton-görünümünden
            // ayrışsın diye Info ikonu (soluk) eklendi.
            SettingRow(
                title = "Mikrofonla Tanıma",
                subtitle = "Arama ekranında çalan şarkıyı tanır — anahtar gerekmez",
                trailing = {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp),
                    )
                },
            )

            // WP-06 — Shazam ile tanıma izni (varsayılan KAPALI): anahtarı
            // açma denemesi ÖNCE açık rıza diyaloğunu ister; parmak izi ve
            // saat diliminin amp.shazam.com'a gittiği, konumun gitmediği
            // diyologda yazılır. "Kabul et" ayarı yazar, "Vazgeç" yazmaz.
            SettingSwitchRow(
                title = stringResource(R.string.shazam_consent_title),
                subtitle = stringResource(R.string.shazam_consent_subtitle),
                checked = settings.shazamConsent,
                onCheckedChange = { enabled ->
                    when (shazamConsentToggle(enabled)) {
                        ShazamConsentToggle.ShowConsentDialog -> showShazamConsentDialog = true
                        ShazamConsentToggle.ApplyDisabled -> viewModel.setShazamConsent(false)
                    }
                },
            )

            // --- Görev K: Yüzen Tanıma (Shazam tarzı baloncuk) ---
            // İzin satırı: SYSTEM_ALERT_WINDOW durumu; "İzin Ver" tuşu sistem
            // overlay ayar ekranına götürür (dönüşte ON_RESUME'da tazelenir).
            // Switch: baloncuğu başlatır/durdurur (RecognitionBubbleService).
            val context = androidx.compose.ui.platform.LocalContext.current
            var overlayGranted by remember { mutableStateOf(viewModel.hasOverlayPermission()) }
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        overlayGranted = viewModel.hasOverlayPermission()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            val openOverlaySettings: () -> Unit = {
                context.startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            }
            // REV9/G4 izin disiplini: RECORD_AUDIO runtime izni YOKKEN switch
            // ÖNCE izin ister (SearchScreen mikrofon launcher deseni). Verilirse
            // akış devam eder (overlay yoksa overlay izin ekranı → servis);
            // REDDEDİLİRSE tercih false'a GERİ çekilir ve switch kapalı kalır —
            // "switch açık ama servis yok" durumu asla oluşmaz.
            val micPermissionLauncher =
                androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts
                        .RequestPermission(),
                ) { granted ->
                    if (granted) {
                        if (!viewModel.hasOverlayPermission()) openOverlaySettings()
                        else viewModel.setFloatingRecognition(true)
                    } else {
                        viewModel.setFloatingRecognition(false)
                    }
                }

            SectionHeader("Yüzen Tanıma")

            SettingRow(
                title = "Yüzen Baloncuk İzni",
                subtitle = if (overlayGranted) {
                    "Verildi — baloncuk tüm ekranlarda yüzebilir"
                } else {
                    "Verilmedi — ekranda yüzmek için gerekli"
                },
                trailing = {
                    if (!overlayGranted) {
                        TextButton(onClick = openOverlaySettings) { Text(stringResource(R.string.action_grant_permission)) }
                    }
                },
            )
            SettingSwitchRow(
                title = "Baloncuğu Göster",
                subtitle = if (settings.floatingRecognition) {
                    "Açık — baloncuğa dokun, çalan şarkıyı bulsun"
                } else {
                    "Kapalı"
                },
                checked = settings.floatingRecognition,
                onCheckedChange = { enabled ->
                    when {
                        // REV9/G4: mic izni yokken açılış ÖNCE runtime izin ister;
                        // verildiğinde yukarıdaki launcher akışı sürdürür (overlay
                        // → servis), reddedilirse tercih geri çekilir.
                        enabled && !viewModel.hasMicPermission() ->
                            micPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                        // Overlay izni yoksa sistem izin ekranı; tercih açılmaz (mevcut akış).
                        enabled && !overlayGranted -> openOverlaySettings()
                        else -> viewModel.setFloatingRecognition(enabled)
                    }
                },
            )

            if (com.ysiken.music.data.jam.JamAvailability.enabled) {
                SectionHeader("Jam — Birlikte Dinleme")
                JamSection(viewModel)
            }

            SectionHeader("Çevrimdışı Hazırlık & İndirmeler")

            SettingRow(
                title = "İndirme Kalitesi",
                subtitle = "Cihaza indirilen parçaların ses kalitesi",
            )
            LiquidMultiChoiceRow(
                items = listOf("low", "medium", "high"),
                selectedItem = settings.downloadAudioQuality,
                onItemSelected = viewModel::setDownloadAudioQuality,
                itemLabel = {
                    when (it) {
                        "low" -> "Düşük"
                        "medium" -> "Orta"
                        "high" -> "Yüksek"
                        else -> it
                    }
                },
                equalWidth = true,
                backdrop = backdrop,
                tint = glassTint,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GlassTokens.PadScreenH),
            )

            SettingSwitchRow(
                title = "Yalnız Wi-Fi'da İndir",
                subtitle = "Mobil veride arka plan indirmelerini bekletir",
                checked = settings.wifiOnlyDownloads,
                onCheckedChange = viewModel::setWifiOnlyDownloads,
            )
            SettingSwitchRow(
                title = "Beğenilenleri Otomatik İndir",
                subtitle = "Beğendiğin şarkıları çevrimdışı arşive otomatik kaydeder",
                checked = settings.autoDownloadLiked,
                onCheckedChange = viewModel::setAutoDownloadLiked,
            )
            SettingSwitchRow(
                title = "Akıllı Çevrimdışı Mix",
                subtitle = "En çok dinlenenleri Wi-Fi + şarjdayken hazırlar",
                checked = settings.smartOfflineMixEnabled,
                onCheckedChange = viewModel::setSmartOfflineMixEnabled,
            )
            if (settings.smartOfflineMixEnabled) {
                SettingRow(
                    title = "Akıllı Mix Kotası",
                    subtitle = "Otomatik çevrimdışı hazırlık için ayrılan alan",
                )
                LiquidMultiChoiceRow(
                    items = listOf(1024, 2048, 5120),
                    selectedItem = settings.smartOfflineMixQuotaMb,
                    onItemSelected = viewModel::setSmartOfflineMixQuotaMb,
                    itemLabel = { mb -> "${mb / 1024} GB" },
                    equalWidth = true,
                    backdrop = backdrop,
                    tint = glassTint,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GlassTokens.PadScreenH),
                )
            }

            SectionHeader("Depolama")

            val cachedIds by viewModel.cachedIds.collectAsStateWithLifecycle()
            val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()
            val unsavedCachedCount = (cachedIds - downloadedIds).size
            if (unsavedCachedCount > 0) {
                SettingRow(
                    title = "Önbellektekileri İndirilenlere Kaydet",
                    subtitle = "$unsavedCachedCount tam önbellek şarkısını çevrimdışı arşive kalıcı aktar",
                    onClick = {
                        viewModel.saveCachedSongsOffline { count ->
                            android.widget.Toast.makeText(
                                context,
                                if (count > 0) "$count önbellek şarkısı indirilenlere kaydediliyor" else "Kaydedilecek yeni şarkı bulunamadı",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                )
            }

            SettingRow(
                title = "Önbellek Yönetimi",
                subtitle = "Görüntüle ve temizle",
                onClick = onOpenCache,
            )

            SectionHeader(stringResource(R.string.backup_section_title))

            SettingRow(
                title = stringResource(R.string.backup_export_title),
                subtitle = stringResource(R.string.backup_export_subtitle),
                trailing = {
                    if (backupInProgress) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        TextButton(
                            enabled = !backupInProgress,
                            onClick = {
                                exportBackupLauncher.launch(suggestedBackupFileName())
                            },
                        ) {
                            Text(stringResource(R.string.backup_export_action))
                        }
                    }
                },
            )
            SettingRow(
                title = stringResource(R.string.backup_restore_title),
                subtitle = stringResource(R.string.backup_restore_subtitle),
                trailing = {
                    TextButton(
                        enabled = !backupInProgress,
                        onClick = {
                            restoreBackupLauncher.launch(arrayOf("application/zip"))
                        },
                    ) {
                        Text(stringResource(R.string.backup_restore_action))
                    }
                },
            )

            SectionHeader("Ağ Yapılandırması")

            val innertubeResolution by viewModel.innertubeResolution.collectAsStateWithLifecycle()
            val innertubeRefreshing by viewModel.innertubeRefreshing.collectAsStateWithLifecycle()

            SettingRow(
                title = "Innertube Yapılandırması",
                subtitle = innertubeConfigSubtitle(innertubeResolution),
                trailing = {
                    if (innertubeRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        TextButton(onClick = viewModel::refreshInnertube) { Text("Yenile") }
                    }
                },
            )

            SectionHeader("Hakkında & Güncellemeler")

            // P1-3: Play kurulumunda otomatik denetim anahtarı DEVRE DIŞI —
            // güncellemeyi Play Store yönetir; tercih yazımı da yapılmaz.
            SettingSwitchRow(
                title = "Otomatik Güncelleme Kontrolü",
                subtitle = if (updateSection.autoCheckSwitchEnabled) {
                    "Yeni sürümleri arka planda kontrol eder ve bildirir"
                } else {
                    "Play Store güncellemeleri kendisi yönetir"
                },
                checked = settings.autoCheckUpdates,
                enabled = updateSection.autoCheckSwitchEnabled,
                onCheckedChange = viewModel::setAutoCheckUpdates,
            )

            SettingRow(
                title = "Sürüm: ${com.ysiken.music.BuildConfig.VERSION_NAME}",
                // Play'de sabit bilgi metni; self-update'te canlı denetim durumu.
                subtitle = updateSection.versionSubtitle,
                onClick = {
                    if (updateSection.performsUpdateCheckOnClick) {
                        viewModel.onUpdateRowClick()
                    } else {
                        // Play kurulumu: tıklama AĞ ÇAĞRISI YAPMAZ.
                        Toast.makeText(
                            context,
                            "Güncellemeler Play Store üzerinden yönetilir",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                trailing = {
                    if (updateSection.performsUpdateCheckOnClick) {
                        when (val currentUpdateState = updateUiState) {
                            is UpdateUiState.Checking, is UpdateUiState.Downloading -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            is UpdateUiState.Error -> {
                                val releaseUrl = currentUpdateState.releaseUrl
                                if (!releaseUrl.isNullOrBlank()) {
                                    TextButton(
                                        onClick = {
                                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl)).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            runCatching { context.startActivity(intent) }
                                        },
                                    ) {
                                        Text(stringResource(R.string.update_download_action_github))
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                },
            )

            Spacer(Modifier.height(100.dp))
        }

        // ---------- SABİT CAM ÜST BAR (overlay — içerik altından akar) ----------
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { headerHeightPx = it.height }
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassCircleButton(
                    backdrop = backdrop,
                    onClick = onBack,
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Geri",
                    tint = glassTint, // üst bar tintli (kullanıcı kararı 2026-10-06)
                )
                Spacer(Modifier.width(10.dp))
                GlassHeaderCapsule(backdrop = backdrop, title = "Ayarlar", tint = glassTint)
            }
        }
    }

    // VK Giriş Diyaloğu (Kalıcı Resmi WebView OAuth & Manuel Fallback)
    if (showVkDialog) {
        VkLoginDialog(
            onDismiss = { showVkDialog = false },
            onSuccess = { user, token ->
                viewModel.saveVkSession(user, token)
                showVkDialog = false
            },
        )
    }

    // YouTube Music Giriş Diyaloğu (WebView + çerez; client ID yok)
    if (showYouTubeLoginDialog) {
        YouTubeLoginDialog(
            onDismiss = { showYouTubeLoginDialog = false },
            onLogin = { cookie, visitorData, dataSyncId ->
                viewModel.completeYouTubeLogin(cookie, visitorData, dataSyncId)
                showYouTubeLoginDialog = false
            },
        )
    }

    // Faz 5b — onay ve kapsam seçimi. "Eşitle"ye basmak TEK BAŞINA ağa çıkmaz;
    // önce bu pencere, ardından kullanıcının "Eşitlemeyi Başlat" onayı gerekir.
    if (showSyncDialog && youTubeSignedIn != null) {
        SyncScopeDialog(
            initialScope = settings.syncScope,
            onDismiss = { showSyncDialog = false },
            onStart = { scope ->
                showSyncDialog = false
                viewModel.startSync(scope)
            },
        )
    }

    // GitHub Release Güncelleme Diyaloğu
    if (updateUiState is UpdateUiState.Available) {
        val info = (updateUiState as UpdateUiState.Available).updateInfo
        UpdateDialog(
            updateInfo = info,
            onDismiss = viewModel::dismissUpdateDialog,
            onIgnore = viewModel::ignoreUpdate,
            onStartDownload = { url, fileName ->
                val started = viewModel.startDownload(
                    downloadUrl = url,
                    fileName = fileName,
                    expectedSha256 = info.assetDigest,
                    releaseUrl = info.releaseUrl,
                )
                android.widget.Toast.makeText(
                    context,
                    if (started) {
                        "İndirme başlatıldı; bitince kurulum ekranı açılacak: $fileName"
                    } else {
                        "Kurulum izni gerekli: açılan ayarda izin verip tekrar dene"
                    },
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            },
        )
    }

    // WP-06 — Shazam rıza diyaloğu: onay yalnız "Kabul et"te yazılır;
    // "Vazgeç"/dış dokunma tercihi yazmaz, anahtar kapalı kalır.
    if (showShazamConsentDialog) {
        ShazamConsentDialog(
            onDismiss = { showShazamConsentDialog = false },
            onAccept = {
                viewModel.setShazamConsent(true)
                showShazamConsentDialog = false
            },
        )
    }

    // Veri yedeği geri yükleme — yıkıcı onay: seçim tek başına import
    // çalıştırmaz; yalnız "Geri Yükle" onayı ViewModel'de import başlatır.
    if (restoreConfirmPending) {
        RestoreConfirmDialog(
            onDismiss = viewModel::cancelRestoreConfirmation,
            onConfirm = viewModel::confirmRestore,
        )
    }

    // Google Cloud transkript yolu kaldırıldı (2026-10-05): tanıma artık
    // anahtarsız Shazam parmak izi protokolüyle çalışır; WP-06 ile yalnız
    // yukarıdaki rıza anahtarı Ayarlar tarafında yapılandırılır.
}

/**
 * WP-06 — açık rıza diyaloğu: parmak izi + saat diliminin amp.shazam.com'a
 * gönderildiği, konumun gönderilmediği açıkça yazılır. "Vazgeç" hiçbir
 * ayar yazmaz.
 */
@Composable
private fun ShazamConsentDialog(
    onDismiss: () -> Unit,
    onAccept: () -> Unit,
) {
    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            modifier = Modifier
                .padding(horizontal = 18.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth(),
        ) {
            GlassDialogHeader(
                title = stringResource(R.string.shazam_consent_dialog_title),
                onClose = requestClose,
            )

            Text(
                text = stringResource(R.string.shazam_consent_dialog_body),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.70f),
                modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                TextButton(onClick = requestClose) {
                    Text(stringResource(R.string.shazam_consent_decline))
                }
                TextButton(
                    onClick = {
                        onAccept()
                        requestClose()
                    },
                ) {
                    Text(stringResource(R.string.shazam_consent_accept))
                }
            }
        }
    }
}

/**
 * Yıkıcı geri yükleme onayı: mevcut verilerin yedekle DEĞİŞTİRİLECEĞİ ve
 * uygulamanın yeniden başlatılacağı açıkça yazılır. "Vazgeç" hiçbir import
 * çalıştırmaz; "Geri Yükle" tek onay yoludur.
 */
@Composable
private fun RestoreConfirmDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            modifier = Modifier
                .padding(horizontal = 18.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth(),
        ) {
            GlassDialogHeader(
                title = stringResource(R.string.backup_restore_confirm_title),
                onClose = requestClose,
            )

            Text(
                text = stringResource(R.string.backup_restore_confirm_body),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.70f),
                modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                TextButton(onClick = requestClose) {
                    Text(stringResource(R.string.backup_restore_confirm_cancel))
                }
                TextButton(
                    onClick = {
                        onConfirm()
                        requestClose()
                    },
                ) {
                    Text(
                        stringResource(R.string.backup_restore_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/** Bölüm başlığı — TEK TİP: küçük, soluk, uppercase. Aksan renk YOK. */
@Composable
private fun SectionHeader(title: String) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.sp),
        color = Color.White.copy(alpha = 0.45f),
        modifier = Modifier.padding(horizontal = GlassTokens.PadScreenH, vertical = 10.dp),
    )
}

/**
 * Kompakt ayar satırı (2026-10-06): ikonsuz sade metin, ~48dp tek satır;
 * varsa TEK kısa soluk alt satır (maxLines = 1). Material ListItem'ın
 * devasa varsayılanı yerine — Kitaplık FlatListRow ruhunda.
 */
@Composable
private fun SettingRow(
    title: String,
    subtitle: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = GlassTokens.PadScreenH, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(22.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = GlassTokens.RowSubAlpha),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke(this)
    }
}

/** Switch'li ayar satırı (2026-10-06 Görev G): M3'ün devasa Switch'i yerine
 *  ~36x20dp MİNİ switch; dokunma hedefi satırın kendisidir (onClick = toggle).
 *  REV9/E4c: MiniSwitch ORTAK bileşene taşındı (ui/components/MiniSwitch.kt) —
 *  Kitaplık menüsü (MenuRowSwitch) da artık aynı mini switch'i kullanıyor. */
@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        // Devre dışı satır dokunmayı yutar: tercih yazılmaz (Play'de self-update kapalı).
        onClick = if (enabled) ({ onCheckedChange(!checked) }) else null,
        modifier = if (enabled) Modifier else Modifier.alpha(0.45f),
        trailing = {
            MiniSwitch(checked = checked)
        },
    )
}

/** KOMPAKT SWATCH HÜCRESİ (Görev E, 2026-10-06 — kullanıcı: "tuşlar küçülsün"):
 *  küçük çift renkli daire + altında kısa ad; seçili = aksan kenarlık + aksan ad.
 *  Eski yarı-genişlik ThemeCard'ın yerini aldı (6 palet 3 sütun sığar). */
@Composable
private fun ThemeSwatchCell(
    mode: AppThemeMode,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(GlassTokens.ShapeCard)
            .clickable(onClick = onClick)
            .then(
                if (isSelected) {
                    Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, GlassTokens.ShapeCard)
                } else {
                    Modifier.border(1.dp, Color.White.copy(alpha = 0.10f), GlassTokens.ShapeCard)   // A4-5
                },
            )
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val ringScale by animateFloatAsState(
            targetValue = if (isSelected) 1f else 1.16f,          // seçim anında 1.16 → 1 spring yayılımı
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = 380f,
            ),
            label = "themeRingScale",
        )
        // Tek renkli düz swatch dairesi (geçişsiz / solid)
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(mode.swatchPrimary),
            contentAlignment = Alignment.Center,
        ) {
            if (isSelected) {
                // A4-5 hale: tema renginde ince cam çember (tek-seferlik spring ile yayılır)
                Box(
                    Modifier
                        .size(36.dp)
                        .scale(ringScale)
                        .border(1.5.dp, mode.swatchPrimary.copy(alpha = 0.85f), CircleShape),
                )
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = "Seçili",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        Text(
            mode.title,
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.8f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Jam bölümü — 2026-10-06 KOMPAKT (kullanıcı emri: "jam ayarı büyük yer kaplıyor
 * ayarlarda, ve bok gibi"): eski büyük cam kart KALDIRILDI; ekranın mevcut
 * SettingRow dilinde tek satırlık düzen —
 *  (a) Görünen Adın        → satır sonu kompakt metin alanı
 *  (b) Ev Sahibi Ol        → "Jam Başlat" satırı
 *  (c) Odaya Katıl         → satır sonu kod/link alanı + "Katıl"
 *  (d) bağlıyken           → durum satırı + küçük eylem satır(lar)ı
 *     (host: Linki Gönder / Devret / Durdur — misafir: Ayrıl)
 * Şişkin açıklama metinleri silindi; davranış DEĞİŞMEDİ: tüm ViewModel
 * çağrıları (setJamDisplayName / startHostingInternetJam / joinJam /
 * shareJamInvite / transferJam / stopJam) aynen korundu.
 */
@Composable
private fun JamSection(viewModel: SettingsViewModel) {
    // v1.0.3 güvenlik kill-switch: Jam protokolü v2 hazır olana kadar gizli.
    if (!com.ysiken.music.data.jam.JamAvailability.enabled) return
    val jam by viewModel.jamState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var joinInput by remember { mutableStateOf("") }
    var joinError by remember { mutableStateOf<String?>(null) }

    // (a) Görünen Ad — kompakt metin alanı satırı
    SettingRow(
        title = "Görünen Adın",
        trailing = {
            GlassTextField(
                value = settings.jamDisplayName,
                onValueChange = viewModel::setJamDisplayName,
                placeholder = "Adın",
                modifier = Modifier.width(150.dp),
            )
        },
    )

    when (jam.role) {
        JamController.Role.NONE -> {
            // (b) Ev sahibi — "Jam Başlat"
            SettingRow(
                title = "Ev Sahibi Ol",
                trailing = {
                    TextButton(onClick = viewModel::startHostingInternetJam) {
                        Text(stringResource(R.string.action_start_jam))
                    }
                },
            )
            // (c) kod/link katıl satırı
            SettingRow(
                title = "Odaya Katıl",
                subtitle = joinError, // geçersiz girişte tek kısa hata satırı
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlassTextField(
                            value = joinInput,
                            onValueChange = {
                                joinInput = it
                                joinError = null
                            },
                            placeholder = "Jam Kodu",
                            modifier = Modifier.width(120.dp),
                        )
                        TextButton(
                            onClick = {
                                if (!viewModel.joinJam(joinInput)) {
                                    joinError = "Geçersiz Jam kodu"
                                }
                            },
                            enabled = joinInput.isNotBlank(),
                        ) {
                            Text(stringResource(R.string.action_join))
                        }
                    }
                },
            )
        }

        JamController.Role.HOST -> {
            val code = jam.roomCode ?: jam.inviteLink
            SettingRow(
                title = if (jam.guestConnected) "Misafir bağlı" else "Jam açık",
                subtitle = "Jam Kodu: ${code ?: ""}",
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GlassTokens.PadScreenH, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TextButton(onClick = { viewModel.shareJamInvite(code ?: return@TextButton) }) {
                    Text("Kodu Paylaş")
                }
                if (jam.guestConnected) {
                    TextButton(onClick = viewModel::transferJam) { Text(stringResource(R.string.action_transfer)) }
                }
                TextButton(onClick = viewModel::stopJam) { Text(stringResource(R.string.action_stop)) }
            }
        }

        JamController.Role.GUEST -> {
            // (d) misafir durum satırı + "Ayrıl"
            SettingRow(
                title = "Misafir modundasın",
                subtitle = "Ev sahibi: ${jam.hostName ?: "İnternet ev sahibi"}",
                trailing = {
                    TextButton(onClick = viewModel::stopJam) { Text(stringResource(R.string.action_leave)) }
                },
            )
        }
    }
}

/**
 * YouTube Music çıkışında yalnız YouTube/Google web çerezlerini temizler.
 * VK gibi diğer WebView oturumlarının çerezlerine dokunmaz.
 *
 * `CookieManager`ın seçili URL için silme API'si yoktur; bu yüzden mevcut
 * çerez adları okunup aynı adla `Max-Age=0` yazılarak geçersiz kılınır.
 * Hem host-only hem de alan adı (`.youtube.com` / `.google.com`) biçimleri
 * denenir.
 */
private fun clearYouTubeWebCookies() {
    com.ysiken.music.data.auth.clearYouTubeWebCookies()
}

/**
 * Geri yükleme sonrası uygulamayı yeniden başlatır: launch intent'in
 * component'inden restart task'i kurulur, yeni görev başlatılır ve bu
 * süreç sonlandırılır. Başlatılacak intent bulunamazsa süreç KAPATILMAZ
 * (`false` döner; ekran mesajı tüketir).
 */
private fun restartApplicationAfterRestore(context: android.content.Context): Boolean {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?: return false
    val component = launchIntent.component ?: return false
    val restartIntent = Intent.makeRestartActivityTask(component).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
    context.startActivity(restartIntent)
    kotlin.system.exitProcess(0)
}
