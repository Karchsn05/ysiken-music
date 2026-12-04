package com.ysiken.music
import androidx.compose.ui.res.stringResource

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.zIndex
import com.ysiken.music.ui.components.LocalOfflineMode
import com.ysiken.music.core.common.toImmutableList
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import kotlin.math.roundToInt
import com.ysiken.music.ui.AppViewModel
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.ysiken.music.ui.cache.CacheScreen
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import com.ysiken.music.ui.components.AddToPlaylistDialog
import com.ysiken.music.ui.components.ArtistFollowConflictDialog
import com.ysiken.music.ui.components.DownloadQueueChip
import com.ysiken.music.ui.components.GlassPill
import com.ysiken.music.ui.components.MiniPlayerContent
import com.ysiken.music.ui.components.OptionsSheet
import com.ysiken.music.ui.components.SongOption
import com.ysiken.music.ui.home.HomeScreen
import com.ysiken.music.ui.library.LibraryScreen
import com.ysiken.music.ui.library.PlaylistDetailScreen
import com.ysiken.music.ui.browse.BrowseScreen
import com.ysiken.music.ui.navigation.BottomNavBar
import com.ysiken.music.ui.navigation.BottomTab
import com.ysiken.music.ui.navigation.Routes
import com.ysiken.music.ui.player.PlayerScreenContent
import com.ysiken.music.ui.player.PlayerSheet
import com.ysiken.music.ui.player.PlayerSheetState
import com.ysiken.music.ui.player.PlayerViewModel
import com.ysiken.music.ui.player.playerTransitionAlphas
import com.ysiken.music.ui.player.rememberSmoothFraction
import com.ysiken.music.ui.search.SearchScreen
import com.ysiken.music.ui.settings.SettingsScreen
import com.ysiken.music.ui.eq.EqScreen
import com.ysiken.music.core.network.config.RemoteConfigManager
import com.ysiken.music.data.auth.YouTubeAuthEvent
import com.ysiken.music.data.auth.YouTubeAuthRepository
import com.ysiken.music.data.updater.UpdateRepository
import com.ysiken.music.ui.splash.LogoSplash
import com.ysiken.music.ui.theme.YMusicTheme
import dagger.hilt.android.AndroidEntryPoint
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import javax.inject.Inject

private val BottomBarShape = androidx.compose.foundation.shape.RoundedCornerShape(32.dp)
private val JamHudShape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)

/** RR-UI-FIX1: "bildirim izni daha önce soruldu" kalıcı bayrağı (prefs anahtarları). */
private const val PERMISSION_POLICY_PREFS = "permission_policy"
private const val POST_NOTIFICATIONS_ASKED_KEY = "post_notifications_asked"

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var updateRepository: UpdateRepository

    @Inject lateinit var remoteConfigManager: RemoteConfigManager

    @Inject lateinit var settingsRepository: com.ysiken.music.data.settings.SettingsRepository

    @Inject lateinit var youTubeAuthRepository: YouTubeAuthRepository

    private val appViewModel: AppViewModel by viewModels()

    /**
     * RR-UI-FIX1: Bildirim izni sonucu BOŞ callback'te artık kaybolmuyor.
     * Ret yolunda kullanıcı bilgilendirilir (bildirim Ayarlar'dan açılabilir);
     * onay yolunda ek işlem gerekmez — PlaybackService bildirimi kendiliğinden
     * gösterir. Red UYGULAMA AKIŞINI BOZMAZ: oynatma bildirim iznine bağlı değildir.
     */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.notification_permission_denied_hint),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Yenileme hızı ASLA zorlanmaz: panel modunu cihaz/OS seçer.

        // REV9 Görev H (2026-10-06): telefonlarda yatay yasak — kullanıcı kararı.
        // Tablet (sw >= 600dp) serbest kalır; manifest'e screenOrientation YAZILMADI
        // (statik kilit tabletleri de kilitlerdi — H raporu §2.1 uyarısı).
        // Android 16+ (targetSdk 36) 600dp+ ekranlarda bu kilidi zaten yok sayar → uyumlu.
        if (resources.configuration.smallestScreenWidthDp < 600) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        // YouTube Music web oturumu (WebView + çerez) olayları.
        observeYouTubeAuthEvents()

        // Jam davet linki: ysiken://jam?h=..&p=..&t=.. → misafir olarak katıl
        handleJamIntent(intent)
        // REV13 Görev 11: Sesle bulunan şarkı kancası (yüzen baloncuğa dokunma)
        handleRecognitionIntent(intent)

        // RR-UI-FIX1: AÇILIŞTA bağlamsız izin isteği KALDIRILDI — bildirim izni
        // yalnız İLK OYNATMA bağlamında (nowPlaying dolunca → AppRoot) ve daha
        // önce hiç sorulmamışsa istenir: requestNotificationPermissionIfNeeded().

        // Arka planda 24 saatte bir periyodik güncelleme denetimi (otomatik kontrol açıksa)
        // Race condition önlemi: appViewModel Main thread dışında çağrılırsa IllegalStateException fırlatır.
        // Doğrudan inject edilen settingsRepository kullanılır ve IO işlemi withContext içinde yürütülür.
        lifecycleScope.launch {
            val settings = settingsRepository.settings.first()
            if (settings.autoCheckUpdates) {
                withContext(Dispatchers.IO) {
                    updateRepository.checkForUpdates(force = false, notifyIfNew = true)
                }
            }
        }

        setContent {
            val settings by appViewModel.settings.collectAsStateWithLifecycle()
            val isEffectiveOffline by appViewModel.isEffectiveOffline.collectAsStateWithLifecycle()
            val playableOfflineIds by appViewModel.playableOfflineIds.collectAsStateWithLifecycle()
            val performanceTier by com.ysiken.music.core.util.DevicePerformanceManager.tierState.collectAsStateWithLifecycle()
            val isLowSpec = performanceTier == com.ysiken.music.core.util.PerformanceTier.LOW
            CompositionLocalProvider(
                LocalOfflineMode provides isEffectiveOffline,
                com.ysiken.music.ui.components.LocalPlayableOfflineIds provides playableOfflineIds,
                com.ysiken.music.ui.components.LocalPerformanceTier provides performanceTier,
                com.ysiken.music.ui.components.LocalIsLowSpec provides isLowSpec,
            ) {
                YMusicTheme(
                    themeMode = settings.themeMode,
                ) {
                    // Splash yalnız process başlangıcında oynar: rememberSaveable activity
                    // yeniden kurulduğunda (sıcak açılış) state'i koruyup animasyonu atlar.
                    var splashDone by rememberSaveable { mutableStateOf(false) }
                    Crossfade(
                        targetState = splashDone,
                        animationSpec = tween(320),
                        label = "SplashCrossfade",
                    ) { done ->
                        if (done) {
                            AppRoot(appViewModel)
                        } else {
                            LogoSplash(onFinished = { splashDone = true })
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        appViewModel.playerConnection.reconnectIfNeeded()
        // Ön plana dönüşte Innertube remote config'i tazele. Manager tarafındaki
        // 15 dk throttle sayesinde her onStart ağa çıkmaz; disk `max-age` taze
        // ise yükleme ağ denemesi yapmadan döner. Cold start ısınması MusicApp'te.
        remoteConfigManager.refreshOnForeground()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // Uygulama açıkken gelen jam daveti (singleTask → onNewIntent)
        handleJamIntent(intent)
        handleRecognitionIntent(intent)
    }

    private fun observeYouTubeAuthEvents() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                youTubeAuthRepository.events.collect { event ->
                    val message = when (event) {
                        YouTubeAuthEvent.SignedIn -> getString(R.string.youtube_sign_in_success)
                        YouTubeAuthEvent.SignedOut -> null
                        is YouTubeAuthEvent.Failed -> event.message
                    }
                    if (message != null) {
                        android.widget.Toast.makeText(
                            this@MainActivity,
                            message,
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    /** Sesle tanınan şarkı overlay'ine dokunulduğunda doğrudan Kitaplık > Sesle Bulunanlar'a yönlendirir. */
    private fun handleRecognitionIntent(intent: android.content.Intent?) {
        if (intent == null) return
        val isRecognized = intent.getBooleanExtra(
            com.ysiken.music.service.RecognitionBubbleService.EXTRA_OPEN_RECOGNIZED,
            false,
        ) || intent.action == com.ysiken.music.service.RecognitionBubbleService.ACTION_OPEN_RECOGNIZED
        if (isRecognized) {
            val videoId = intent.getStringExtra(
                com.ysiken.music.service.RecognitionBubbleService.EXTRA_TARGET_VIDEO_ID,
            )
            appViewModel.openRecognizedTrack(videoId)
        }
    }

    /** Jam davet linki (ysiken://jam?h=ip&p=port&t=token) → misafir olarak katıl. */
    private fun handleJamIntent(intent: android.content.Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "ysiken" || data.host != "jam") return
        if (!com.ysiken.music.data.jam.JamAvailability.enabled) {
            android.widget.Toast.makeText(
                this,
                "Jam bu sürümde devre dışı",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            return
        }
        val joined = appViewModel.jamController.joinFromLink(data.toString())
        runOnUiThread {
            android.widget.Toast.makeText(
                this,
                if (joined) {
                    "Jam'a katıldın — şarkıları ev sahibi yönetiyor (Ayarlar'dan ayrıl)"
                } else {
                    "Jam bağlantısı geçersiz"
                },
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    /**
     * RR-UI-FIX1: Bildirim izni YALNIZ GEREKLİ BAĞLAMDA — ilk oynatma — istenir.
     * Koşullar: API 33+, izin henüz verilmemiş, daha önce HİÇ sorulmamış
     * (kalıcı bayrak; process death sonrası da sorulmaz).
     * Reddedilirse akış bozulmaz; uygulama bir daha sormaz (Ayarlar → bildirim).
     */
    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        if (notificationPermissionAsked()) return
        markNotificationPermissionAsked()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun notificationPermissionAsked(): Boolean =
        getSharedPreferences(PERMISSION_POLICY_PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(POST_NOTIFICATIONS_ASKED_KEY, false)

    private fun markNotificationPermissionAsked() {
        getSharedPreferences(PERMISSION_POLICY_PREFS, android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean(POST_NOTIFICATIONS_ASKED_KEY, true)
            .apply()
    }
}

@Composable
private fun AppRoot(appViewModel: AppViewModel) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route

    // Düşük ve orta segment cihazlarda offscreen layer tahsisini ve gereksiz recomposition'ları önlemek için null geçilir.
    val backdrop: com.kyant.backdrop.Backdrop? = null

    val nowPlaying by appViewModel.playerConnection.nowPlaying.collectAsStateWithLifecycle()
    val playerExpanded by appViewModel.playerExpanded.collectAsStateWithLifecycle()
    val glassTint by appViewModel.glassTint.collectAsStateWithLifecycle()

    val defaultThemeTint = MaterialTheme.colorScheme.surfaceContainer
    val targetGlassTint = if (glassTint.isUnspecified) defaultThemeTint else glassTint
    val animatedGlassTintState = animateColorAsState(
        targetValue = targetGlassTint,
        animationSpec = tween(durationMillis = 600),
        label = "glass_tint",
    )

    val sheetState = remember { PlayerSheetState() }
    var miniBounds by remember { mutableStateOf(Rect.Zero) }
    // Görev J: alt bar camının konumu — mini oynatıcı yokken kutucuk buraya hizalanır.
    var barBounds by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(nowPlaying) {
        if (nowPlaying == null) {
            miniBounds = Rect.Zero
            // Full ağacı boşta tutma: bir sonraki açılışta prewarm yeniden kurulur.
            sheetState.releasePrewarm()
        }
    }
    val coroutineScope = rememberCoroutineScope()

    // Liquid glass tint: dominant palette color of the current artwork (Adım 8: cancellation rethrow)
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(nowPlaying?.videoId) {
        val np = nowPlaying
        if (np == null) {
            appViewModel.updateGlassTint(Color.Unspecified)
            return@LaunchedEffect
        }
        // RR-UI-FIX1: File.exists disk erişimidir → Main thread yerine IO dispatcher.
        // UI durumu (glassTint) zaten coroutine üzerinden akışa yazılır.
        val model: Any = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            np.localCoverPath?.takeIf { java.io.File(it).exists() }
                ?: np.localThumbPath?.takeIf { java.io.File(it).exists() }
                ?: np.thumbnail
        }
        if (model.toString().isBlank()) {
            appViewModel.updateGlassTint(Color.Unspecified)
            return@LaunchedEffect
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val request = coil.request.ImageRequest.Builder(context)
                    .data(model)
                    .allowHardware(false)
                    .size(64)
                    .build()
                val drawable = coil.Coil.imageLoader(context).execute(request).drawable
                val bitmap = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                if (bitmap != null) {
                    var dominantColor: Int? = null
                    if (com.ysiken.music.core.native.NativeBridge.isNativeAvailable) {
                        val w = bitmap.width
                        val h = bitmap.height
                        val pixels = IntArray(w * h)
                        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                        dominantColor = com.ysiken.music.core.native.NativeBridge.extractPalette(pixels, 1)?.firstOrNull()
                    }
                    if (dominantColor == null) {
                        dominantColor = androidx.palette.graphics.Palette.from(bitmap).clearFilters().generate().dominantSwatch?.rgb
                    }
                    if (dominantColor != null) {
                        appViewModel.updateGlassTint(Color(dominantColor))
                    } else {
                        appViewModel.updateGlassTint(Color.Unspecified)
                    }
                } else {
                    appViewModel.updateGlassTint(Color.Unspecified)
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                appViewModel.updateGlassTint(Color.Unspecified)
            }
        }
    }

    // RR-UI-FIX1: Bildirim izni İLK OYNATMA bağlamında istenir (yalnız bir kez;
    // ret/önceki sorgulama sonrası bir daha sorulmaz — akış izinden bağımsız sürer).
    LaunchedEffect(nowPlaying != null) {
        if (nowPlaying != null) {
            (context as? MainActivity)?.requestNotificationPermissionIfNeeded()
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    // ——— Sekme yönetimi: her alt sekmenin KENDİ nav graph'ı vardır (multi-backstack) ———
    // Geçerli sekmenin grafiği: geçerli destination'ın hiyerarşisindeki ilk sekme grafiği
    // (hiyerarşi: leaf → parent graph → ... → root graph).
    val currentTabGraph: () -> String = remember(navController) {
        {
            navController.currentBackStackEntry?.destination?.hierarchy
                ?.firstOrNull { it.route in Routes.TAB_GRAPHS }?.route
                ?: Routes.HOME_GRAPH
        }
    }

    val selectTab: (BottomTab) -> Unit = remember(navController, focusManager, currentTabGraph) {
        { tab ->
            focusManager.clearFocus()
            val targetGraph = tab.graphRoute
            val targetRootRoute = tab.route
            val currentGraphRoute = currentTabGraph()
            val currentRootRoute = BottomTab.entries.first { it.graphRoute == currentGraphRoute }.route
            val currentDestRoute = navController.currentDestination?.route
            if (currentGraphRoute == targetGraph) {
                // Aynı sekme: kökteysek no-op; derinlikteysek (ör. Keşfet→Ayarlar) köke DÖN.
                // popBackStack(route, inclusive=false) çocukları KAYIT YAPMADAN söker; kökün
                // rememberSaveable state'i (kaydırma vb.) yerinde kalır. Böylece restore'da
                // Ayarlar gibi yüzeyler asla öne çıkamaz.
                if (currentDestRoute != currentRootRoute) {
                    navController.popBackStack(currentRootRoute, false)
                }
            } else {
                // Sekme değişimi:
                // Feature 29: Enforce backstack pop-to-start-destination invariant so tapping any tab
                // (Discover, Search, Library) always returns to the root of that tab.
                navController.navigate(targetGraph) {
                    popUpTo(currentGraphRoute) { inclusive = true; saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
                if (navController.currentDestination?.route != targetRootRoute) {
                    navController.popBackStack(targetRootRoute, false)
                }
            }
        }
    }

    // Görev E3: Arama veya Kitaplık sekmesinde kökteyken sistem geri jesti
    // yapıldığında uygulama hemen kapanıp ana ekrana atmamalı; en son yer olan
    // Keşfet (Discover) sekmesine dönmeli. Keşfet sekmesinde kökteyken tekrar
    // basılırsa sistem çıkışına izin verilmeli.
    val isAtNonHomeRoot = currentRoute == Routes.SEARCH || currentRoute == Routes.LIBRARY
    BackHandler(enabled = isAtNonHomeRoot) {
        selectTab(BottomTab.Discover)
    }

    val openRecognizedTrigger by appViewModel.openRecognizedTrigger.collectAsStateWithLifecycle()
    LaunchedEffect(openRecognizedTrigger) {
        if (openRecognizedTrigger > 0) {
            selectTab(BottomTab.Library)
        }
    }

    LaunchedEffect(playerExpanded) {
        if (playerExpanded && !sheetState.isOpenTarget) {
            sheetState.expand()
        } else if (!playerExpanded && sheetState.isOpenTarget) {
            sheetState.collapse()
        }
    }

    LaunchedEffect(sheetState) {
        // Eşik geçişlerini tek seferlik olaylara indir: sürükleme sırasında
        // progress ~120/sn değişiyor ve her emission'da clearFocus() çağrısı
        // IME/focus churn'ü yaratıyordu.
        snapshotFlow {
            val p = sheetState.progress.value
            Triple(p > 0.05f, p >= 0.999f, p <= 0.001f)
        }.distinctUntilChanged().collect { (clearFocus, fullyExpanded, fullyCollapsed) ->
            if (clearFocus) {
                focusManager.clearFocus()
            }
            if (fullyExpanded && !playerExpanded) {
                appViewModel.expandPlayer()
            } else if (fullyCollapsed && playerExpanded) {
                appViewModel.collapsePlayer()
            }
        }
    }

    AppToastHost(appViewModel = appViewModel, snackbarHostState = snackbarHostState)

    var rootH by remember { mutableIntStateOf(0) }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { rootH = it.height }
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 6.dp),
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                ) {
                    // Mini oynatıcı yer tutucusu: padding ÖNCE, height SONRA (§1.3)
                    if (nowPlaying != null) {
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                                .height(64.dp)
                                .onGloballyPositioned { coords ->
                                    val b = coords.boundsInRoot()
                                    if (miniBounds != b) {
                                        miniBounds = b
                                    }
                                }
                        )
                    }

                    // Alt bar: Sheet'in alt kenarı tarafından itilir (§1.3)
                    Box(
                        modifier = Modifier
                            .onGloballyPositioned { coords ->
                                val b = coords.boundsInRoot()
                                if (barBounds != b) {
                                    barBounds = b
                                }
                            }
                            .graphicsLayer {
                                val p = sheetState.progress.value.coerceIn(0f, 1f)
                                val pushDistance = if (miniBounds != Rect.Zero && miniBounds.bottom > 0f) {
                                    (rootH - miniBounds.bottom).coerceAtLeast(0f)
                                } else {
                                    (rootH - barBounds.top).coerceAtLeast(0f)
                                }
                                translationY = pushDistance * p
                                // Faz 3: p=0..0.60 arasında smoothstep ile söner; ilk
                                // 3 karede "kesik" kaybolma yok, çakışma yine sıfır.
                                alpha = playerTransitionAlphas(p).nav
                            },
                    ) {
                        AnimatedBottomBar(
                            backdrop = backdrop,
                            tintState = animatedGlassTintState,
                            currentRoute = currentRoute,
                            onTabSelect = { tab -> selectTab(tab) },
                        )
                    }
                }
            },
        ) { padding ->
        // Yalnızca üst padding uygulanır: içerik cam alt barın ALTINDAN akar ki
        // blur-behind gerçek içerik bulanığa çevirebilsin.
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding()),
            ) {
            val getTabIndex: (androidx.navigation.NavBackStackEntry) -> Int = { entry ->
                when (entry.destination.hierarchy.firstOrNull { it.route in Routes.TAB_GRAPHS }?.route) {
                    Routes.HOME_GRAPH -> 0
                    Routes.SEARCH_GRAPH -> 1
                    Routes.LIBRARY_GRAPH -> 2
                    else -> -1
                }
            }

            NavHost(
                navController = navController,
                startDestination = Routes.HOME_GRAPH,
                modifier = Modifier.fillMaxSize(),
                enterTransition = {
                    val initialIdx = getTabIndex(initialState)
                    val targetIdx = getTabIndex(targetState)
                    val isMovingLeft = initialIdx != -1 && targetIdx != -1 && targetIdx < initialIdx
                    val initialOffsetSign = if (isMovingLeft) -1 else 1
                    slideInHorizontally(
                        initialOffsetX = { (it * 0.20f * initialOffsetSign).toInt() },
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                    ) + fadeIn(animationSpec = tween(220))
                },
                exitTransition = {
                    val initialIdx = getTabIndex(initialState)
                    val targetIdx = getTabIndex(targetState)
                    val isMovingLeft = initialIdx != -1 && targetIdx != -1 && targetIdx < initialIdx
                    val targetOffsetSign = if (isMovingLeft) 1 else -1
                    slideOutHorizontally(
                        targetOffsetX = { (it * 0.15f * targetOffsetSign).toInt() },
                        animationSpec = tween(200, easing = FastOutLinearInEasing),
                    ) + fadeOut(animationSpec = tween(200))
                },
                popEnterTransition = {
                    val initialIdx = getTabIndex(initialState)
                    val targetIdx = getTabIndex(targetState)
                    val isTabSwitch = initialIdx != -1 && targetIdx != -1 && initialIdx != targetIdx
                    val initialOffsetSign = if (isTabSwitch) {
                        if (targetIdx < initialIdx) -1 else 1
                    } else {
                        -1
                    }
                    slideInHorizontally(
                        initialOffsetX = { (it * 0.15f * initialOffsetSign).toInt() },
                        animationSpec = tween(220, easing = LinearOutSlowInEasing),
                    ) + fadeIn(animationSpec = tween(220))
                },
                popExitTransition = {
                    val initialIdx = getTabIndex(initialState)
                    val targetIdx = getTabIndex(targetState)
                    val isTabSwitch = initialIdx != -1 && targetIdx != -1 && initialIdx != targetIdx
                    val targetOffsetSign = if (isTabSwitch) {
                        if (targetIdx < initialIdx) 1 else -1
                    } else {
                        1
                    }
                    slideOutHorizontally(
                        targetOffsetX = { (it * 0.20f * targetOffsetSign).toInt() },
                        animationSpec = tween(200, easing = FastOutLinearInEasing),
                    ) + fadeOut(animationSpec = tween(200))
                },
            ) {
                // ═══ KEŞFET sekmesi: kendi yığını (hi-fi, ayarlar, önbellek, gezinme) ═══
                navigation(startDestination = Routes.HOME, route = Routes.HOME_GRAPH) {
                    composable(Routes.HOME) {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        HomeScreen(
                            onOpenOptions = appViewModel::openOptions,
                            glassTint = targetGlassTint,
                            glassTintProducer = { targetGlassTint },
                            backdrop = backdrop,
                            onOpenLibrary = { selectTab(BottomTab.Library) },
                            onOpenHiFi = { navController.navigate(Routes.HOME_HIFI) },
                            onStartJam = {
                                // Tek dokunuş: İnternet modu jam + Jam kodu paylaşım sayfası
                                appViewModel.jamController.startHostingInternet()
                                val code = appViewModel.jamController.state.value.roomCode ?: appViewModel.jamController.state.value.inviteLink
                                if (code != null) {
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(android.content.Intent.EXTRA_TEXT, code)
                                    }
                                    context.startActivity(
                                        android.content.Intent.createChooser(send, "Jam Kodu"),
                                    )
                                } else {
                                    android.widget.Toast.makeText(
                                        context,
                                        "Wi-Fi ağı bulunamadı — Ayarlar'dan İnternet modunu dene",
                                        android.widget.Toast.LENGTH_LONG,
                                    ).show()
                                }
                            },
                            onOpenSettings = { navController.navigate(Routes.HOME_SETTINGS) },
                            onBrowse = { id -> navController.navigate(Routes.homeBrowse(id)) },
                        )
                    }
                    composable(Routes.HOME_HIFI) {
                        com.ysiken.music.ui.hifi.HiFiScreen(
                            onBack = { navController.popBackStack() },
                            onOpenSettings = { navController.navigate(Routes.HOME_SETTINGS) },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.HOME_SETTINGS) {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onOpenCache = { navController.navigate(Routes.HOME_CACHE) },
                            onOpenEq = { navController.navigate(Routes.HOME_EQ) },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.HOME_CACHE) {
                        CacheScreen(
                            onBack = { navController.popBackStack() },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.HOME_EQ) {
                        EqScreen(
                            onBack = { navController.popBackStack() },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(
                        Routes.HOME_BROWSE,
                        arguments = listOf(
                            androidx.navigation.navArgument("browseId") {
                                type = androidx.navigation.NavType.StringType
                            },
                        ),
                    ) {
                        BrowseScreen(
                            onBack = { navController.popBackStack() },
                            onOpenAlbum = { id -> navController.navigate(Routes.homeBrowse(id)) { launchSingleTop = true } },
                            onOpenOptions = appViewModel::openOptions,
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                }
                // ═══ ARAMA sekmesi: kendi yığını (hi-fi, ayarlar, önbellek, gezinme) ═══
                navigation(startDestination = Routes.SEARCH, route = Routes.SEARCH_GRAPH) {
                    composable(Routes.SEARCH) {
                        SearchScreen(
                            onOpenOptions = appViewModel::openOptions,
                            onBrowse = { id -> navController.navigate(Routes.searchBrowse(id)) { launchSingleTop = true } },
                            onOpenHiFi = { navController.navigate(Routes.SEARCH_HIFI) },
                            onNavigateHome = {
                                selectTab(BottomTab.Discover)
                            },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.SEARCH_HIFI) {
                        com.ysiken.music.ui.hifi.HiFiScreen(
                            onBack = { navController.popBackStack() },
                            onOpenSettings = { navController.navigate(Routes.SEARCH_SETTINGS) },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.SEARCH_SETTINGS) {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onOpenCache = { navController.navigate(Routes.SEARCH_CACHE) },
                            onOpenEq = { navController.navigate(Routes.SEARCH_EQ) },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.SEARCH_CACHE) {
                        CacheScreen(
                            onBack = { navController.popBackStack() },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.SEARCH_EQ) {
                        EqScreen(
                            onBack = { navController.popBackStack() },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(
                        Routes.SEARCH_BROWSE,
                        arguments = listOf(
                            androidx.navigation.navArgument("browseId") {
                                type = androidx.navigation.NavType.StringType
                            },
                        ),
                    ) {
                        BrowseScreen(
                            onBack = { navController.popBackStack() },
                            onOpenAlbum = { id -> navController.navigate(Routes.searchBrowse(id)) { launchSingleTop = true } },
                            onOpenOptions = appViewModel::openOptions,
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                }
                // ═══ KİTAPLIK sekmesi: kendi yığını (oynatma listesi, ayarlar, önbellek, gezinme) ═══
                navigation(startDestination = Routes.LIBRARY, route = Routes.LIBRARY_GRAPH) {
                    composable(Routes.LIBRARY) {
                        LibraryScreen(
                            onOpenPlaylist = { id -> navController.navigate(Routes.libraryPlaylist(id)) { launchSingleTop = true } },
                            onOpenOptions = appViewModel::openOptions,
                            // Görev F: "Takip Edilenler" satır dokunuşu → sanatçı
                            // sayfası. LibraryScreen yalnız LIBRARY_GRAPH'ta
                            // yaşadığı için doğrudan libraryBrowse route'u.
                            onOpenBrowse = { id -> navController.navigate(Routes.libraryBrowse(id)) { launchSingleTop = true } },
                            onOpenSettings = { navController.navigate(Routes.LIBRARY_SETTINGS) },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.LIBRARY_HIFI) {
                        com.ysiken.music.ui.hifi.HiFiScreen(
                            onBack = { navController.popBackStack() },
                            onOpenSettings = { navController.navigate(Routes.LIBRARY_SETTINGS) },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.LIBRARY_SETTINGS) {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onOpenCache = { navController.navigate(Routes.LIBRARY_CACHE) },
                            onOpenEq = { navController.navigate(Routes.LIBRARY_EQ) },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.LIBRARY_CACHE) {
                        CacheScreen(
                            onBack = { navController.popBackStack() },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(Routes.LIBRARY_EQ) {
                        EqScreen(
                            onBack = { navController.popBackStack() },
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(
                        Routes.LIBRARY_BROWSE,
                        arguments = listOf(
                            androidx.navigation.navArgument("browseId") {
                                type = androidx.navigation.NavType.StringType
                            },
                        ),
                    ) {
                        BrowseScreen(
                            onBack = { navController.popBackStack() },
                            onOpenAlbum = { id -> navController.navigate(Routes.libraryBrowse(id)) { launchSingleTop = true } },
                            onOpenOptions = appViewModel::openOptions,
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                    composable(
                        Routes.LIBRARY_PLAYLIST,
                        arguments = listOf(
                            androidx.navigation.navArgument("playlistId") {
                                type = androidx.navigation.NavType.LongType
                            },
                        ),
                    ) {
                        PlaylistDetailScreen(
                            onBack = { navController.popBackStack() },
                            onOpenOptions = appViewModel::openOptions,
                            glassTint = targetGlassTint,
                            backdrop = backdrop,
                        )
                    }
                }
            }
        }
    }

    // TEK YÜZEY (PlayerSheet): Scaffold'un DIŞINDA, root Box'ta en üst katmanda!
        val playerViewModel: PlayerViewModel = hiltViewModel()
        if (nowPlaying != null && miniBounds != Rect.Zero) {
            PlayerSheetHost(
                nowPlaying = nowPlaying!!,
                sheetState = sheetState,
                miniBounds = miniBounds,
                tintState = animatedGlassTintState,
                playerViewModel = playerViewModel,
                appViewModel = appViewModel,
                backdrop = backdrop,
                currentTabGraph = currentTabGraph,
                navController = navController,
            )
        }

        // ——— Görev J / REV14 Görev 3: indirme kuyruğu kutucuğu dinamik çapa ———
        // Şarkı çalıyorsa mini bar'ın ÜSTÜNDE (8dp), çalmıyorsa alt bar camının ÜSTÜNDE (8dp).
        // Mini oynatıcı belirdiğinde veya kapandığında konumu spring ile yumuşakça kayar.
        // Tam oynatıcı açılırken mini bar ile birlikte solup kaybolur.
        val chipGapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
        val targetChipAnchorY by remember {
            androidx.compose.runtime.derivedStateOf {
                when {
                    nowPlaying != null && miniBounds != Rect.Zero -> miniBounds.top
                    nowPlaying == null && barBounds != Rect.Zero -> barBounds.top
                    else -> if (barBounds != Rect.Zero) barBounds.top else 0f
                }
            }
        }
        val animatedChipAnchorYState = androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (targetChipAnchorY > 0f) targetChipAnchorY else rootH.toFloat(),
            animationSpec = androidx.compose.animation.core.spring(
                dampingRatio = androidx.compose.animation.core.Spring.DampingRatioLowBouncy,
                stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
            ),
            label = "chipAnchorAnim",
        )
        if (targetChipAnchorY > 0f && targetChipAnchorY < rootH) {
            DownloadQueueChipHost(
                tintState = animatedGlassTintState,
                backdrop = backdrop,
                anchorVisible = !playerExpanded,
                appViewModel = appViewModel,
                sheetProgress = { sheetState.progress.value },
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.BottomCenter)
                    .offset {
                        val currentY = animatedChipAnchorYState.value
                        IntOffset(0, -(rootH - currentY + chipGapPx).roundToInt())
                    },
            )
        }

        JamNotificationHost(
            appViewModel = appViewModel,
            tintState = animatedGlassTintState,
            backdrop = backdrop,
            modifier = Modifier
                .align(androidx.compose.ui.Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )

        NetworkBannerHost(
            appViewModel = appViewModel,
            backdrop = backdrop,
            targetGlassTint = targetGlassTint,
        )
    }

    AppDialogsHost(
        appViewModel = appViewModel,
        currentTabGraph = currentTabGraph,
        navController = navController,
    )




}

@Composable
private fun AnimatedBottomBar(
    backdrop: com.kyant.backdrop.Backdrop?,
    tintState: androidx.compose.runtime.State<Color>,
    currentRoute: String?,
    onTabSelect: (BottomTab) -> Unit,
) {
    com.ysiken.music.ui.components.GlassSurface(
        backdrop = backdrop,
        shape = BottomBarShape,
        tintProducer = { tintState.value },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 3.dp),
    ) {
        BottomNavBar(
            currentRoute = currentRoute,
            onTabSelect = onTabSelect,
        )
    }
}

@Composable
private fun PlayerSheetHost(
    nowPlaying: com.ysiken.music.core.player.NowPlaying,
    sheetState: PlayerSheetState,
    miniBounds: Rect,
    tintState: androidx.compose.runtime.State<Color>,
    playerViewModel: PlayerViewModel,
    appViewModel: AppViewModel,
    backdrop: com.kyant.backdrop.Backdrop?,
    currentTabGraph: () -> String,
    navController: androidx.navigation.NavController,
) {
    val isPlaying by appViewModel.playerConnection.isPlaying.collectAsStateWithLifecycle()
    val isBuffering by appViewModel.playerConnection.isBuffering.collectAsStateWithLifecycle()
    val isCurrentSongArtistFollowed by appViewModel.isCurrentSongArtistFollowed.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val playerSolidColor: () -> Color = remember {
        {
            tintState.value.copy(alpha = 0.40f).compositeOver(Color(0xFF0F0F12))
        }
    }
    val isLowSpecDevice =
        com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
    val smoothFraction = rememberSmoothFraction(
        positionMsFlow = appViewModel.playerConnection.positionMs,
        durationMsFlow = appViewModel.playerConnection.durationMs,
        isPlayingFlow = appViewModel.playerConnection.isPlaying,
        // LOW segmentte scrubber saniyede 2 kez güncellenir; her güncelleme
        // tüm player katmanını yeniden çizdiği için 60 Hz'de sürekli 27 ms'lik
        // kareler üretiyordu. HIGH/MEDIUM'da her vsync yazımı yerine ~30 Hz.
        minWriteIntervalMs = if (isLowSpecDevice) 500L else 33L,
    )
    PlayerSheet(
        state = sheetState,
        miniBounds = miniBounds,
        glassTint = { tintState.value },
        solidColor = playerSolidColor,
        isPlaying = isPlaying,
        fraction = { smoothFraction.value },
        onDismissMini = { appViewModel.playerConnection.stopAndClear() },
        mini = { dragModifier ->
            MiniPlayerContent(
                nowPlaying = nowPlaying,
                isPlaying = isPlaying,
                playerConnection = appViewModel.playerConnection,
                isBuffering = isBuffering,
                onClick = { coroutineScope.launch { sheetState.expand() } },
                modifier = dragModifier,
            )
        },
        full = { dragModifier ->
            PlayerScreenContent(
                viewModel = playerViewModel,
                dragModifier = dragModifier,
                onCollapse = { coroutineScope.launch { sheetState.collapse() } },
                glassTint = { tintState.value },
                backdrop = backdrop,
                artistFollowed = isCurrentSongArtistFollowed,
                onToggleArtistFollow = appViewModel::toggleCurrentSongArtistFollow,
                onOpenArtist = { artistName ->
                    appViewModel.openArtist(nowPlaying.videoId, artistName) { browseId ->
                        navController.navigate(Routes.browseIn(currentTabGraph(), browseId))
                    }
                },
                fraction = { smoothFraction.value },
                onOpenEq = {
                    val eq = when (currentTabGraph()) {
                        Routes.SEARCH_GRAPH -> Routes.SEARCH_EQ
                        Routes.LIBRARY_GRAPH -> Routes.LIBRARY_EQ
                        else -> Routes.HOME_EQ
                    }
                    coroutineScope.launch { sheetState.collapse() }
                    navController.navigate(eq)
                },
            )
        },
    )
}

@Composable
private fun DownloadQueueChipHost(
    tintState: androidx.compose.runtime.State<Color>,
    backdrop: com.kyant.backdrop.Backdrop?,
    anchorVisible: Boolean,
    appViewModel: AppViewModel,
    sheetProgress: () -> Float,
    modifier: Modifier = Modifier,
) {
    val downloadQueue by appViewModel.downloadQueue.collectAsStateWithLifecycle()
    DownloadQueueChip(
        queue = downloadQueue,
        glassTint = { tintState.value },
        backdrop = backdrop,
        anchorVisible = anchorVisible,
        onStopDownloads = appViewModel::stopDownloads,
        onRestoreDownloads = appViewModel::restoreStoppedDownloads,
        sheetProgress = sheetProgress,
        modifier = modifier,
    )
}

@Composable
private fun JamNotificationHud(
    request: com.ysiken.music.data.jam.JamController.JamRequest,
    tintState: androidx.compose.runtime.State<Color>,
    backdrop: com.kyant.backdrop.Backdrop?,
    onAccept: () -> Unit,
    onAddToQueue: () -> Unit,
    onDismiss: () -> Unit,
) {
    com.ysiken.music.ui.components.GlassSurface(
        backdrop = backdrop,
        shape = JamHudShape,
        tintProducer = { tintState.value },
        useBlur = false,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            when (request) {
                is com.ysiken.music.data.jam.JamController.JamRequest.PlayRequest -> {
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${request.requesterName} şarkı çalmak istiyor",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            )
                            Text(
                                text = "${request.song.title} • ${request.song.artist}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.close_btn),
                                tint = Color.White.copy(alpha = 0.7f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TextButton(onClick = onAddToQueue) {
                            Text(stringResource(R.string.action_add_to_queue), color = Color.White.copy(alpha = 0.85f))
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onAccept,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            Text(stringResource(R.string.action_play_now), color = Color.White)
                        }
                    }
                }
                is com.ysiken.music.data.jam.JamController.JamRequest.TakeoverRequest -> {
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "${request.requesterName} ev sahipliğini devralmak istiyor",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.close_btn),
                                tint = Color.White.copy(alpha = 0.7f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.action_reject), color = Color.White.copy(alpha = 0.7f))
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onAccept,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                            ),
                        ) {
                            Text(stringResource(R.string.action_transfer), color = Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppToastHost(
    appViewModel: AppViewModel,
    snackbarHostState: SnackbarHostState,
) {
    val toast by appViewModel.toast.collectAsStateWithLifecycle()
    LaunchedEffect(toast) {
        toast?.let {
            snackbarHostState.showSnackbar(it)
            appViewModel.consumeToast()
        }
    }
}

@Composable
private fun JamNotificationHost(
    appViewModel: AppViewModel,
    tintState: androidx.compose.runtime.State<Color>,
    backdrop: com.kyant.backdrop.Backdrop?,
    modifier: Modifier = Modifier,
) {
    val incomingRequest by appViewModel.incomingJamRequest.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = incomingRequest != null,
        enter = slideInVertically { -it },
        exit = slideOutVertically { -it },
        modifier = modifier,
    ) {
        incomingRequest?.let { req ->
            JamNotificationHud(
                request = req,
                tintState = tintState,
                backdrop = backdrop,
                onAccept = { appViewModel.jamController.acceptRequest(req) },
                onAddToQueue = {
                    if (req is com.ysiken.music.data.jam.JamController.JamRequest.PlayRequest) {
                        appViewModel.playerConnection.addToQueue(req.song)
                    }
                    appViewModel.jamController.dismissRequest()
                },
                onDismiss = { appViewModel.jamController.dismissRequest() },
            )
        }
    }
}

@Composable
private fun NetworkBannerHost(
    appViewModel: AppViewModel,
    backdrop: com.kyant.backdrop.Backdrop?,
    targetGlassTint: Color,
) {
    val bannerState by appViewModel.networkBannerState.collectAsStateWithLifecycle()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(100f),
        contentAlignment = androidx.compose.ui.Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = bannerState != AppViewModel.NetworkBannerState.Hidden,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .statusBarsPadding()
                .padding(top = 12.dp),
        ) {
            val (icon, iconTint, text) = when (bannerState) {
                AppViewModel.NetworkBannerState.OfflineForced ->
                    Triple(Icons.Filled.CloudOff, Color(0xFFFFB74D), "Çevrimdışı mod")
                AppViewModel.NetworkBannerState.OfflineAuto ->
                    Triple(Icons.Filled.CloudOff, Color(0xFFFF8A65), "Çevrimdışı mod")
                else ->
                    Triple(Icons.Filled.CloudDone, Color(0xFF81C784), "Bağlantı sağlandı")
            }

            GlassPill(
                backdrop = backdrop,
                tint = targetGlassTint,
                onClick = null,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun AppDialogsHost(
    appViewModel: AppViewModel,
    currentTabGraph: () -> String,
    navController: androidx.navigation.NavController,
) {
    val suggestionSong by appViewModel.jamController.songSuggestion.collectAsStateWithLifecycle()
    val jamState by appViewModel.jamController.state.collectAsStateWithLifecycle()
    val optionsSong by appViewModel.optionsSong.collectAsStateWithLifecycle()
    val likedIds by appViewModel.likedIds.collectAsStateWithLifecycle()
    val optionsDownloaded by appViewModel.optionsDownloaded.collectAsStateWithLifecycle()
    val isOptionsArtistFollowed by appViewModel.isOptionsArtistFollowed.collectAsStateWithLifecycle()
    val followConflict by appViewModel.followConflict.collectAsStateWithLifecycle()
    val playlists by appViewModel.playlists.collectAsStateWithLifecycle()
    var showPlaylistDialog by remember { mutableStateOf(false) }

    suggestionSong?.let { song ->
        val context = androidx.compose.ui.platform.LocalContext.current
        val hostName = jamState.hostName?.ifBlank { "DJ" } ?: "DJ"
        com.ysiken.music.ui.components.SongSuggestionSheet(
            song = song,
            hostName = hostName,
            onDismiss = appViewModel.jamController::dismissSongSuggestion,
            onRequestPlay = {
                appViewModel.jamController.requestPlay(song)
                android.widget.Toast.makeText(context, "İstek $hostName'a iletildi", android.widget.Toast.LENGTH_SHORT).show()
                appViewModel.jamController.dismissSongSuggestion()
            },
            onAddToQueue = {
                appViewModel.jamController.addToHostQueue(song)
                android.widget.Toast.makeText(context, "İstek $hostName'a iletildi", android.widget.Toast.LENGTH_SHORT).show()
                appViewModel.jamController.dismissSongSuggestion()
            },
        )
    }

    optionsSong?.let { song ->
        val context = androidx.compose.ui.platform.LocalContext.current
        val isLiked = likedIds.contains(song.videoId)
        OptionsSheet(
            song = song,
            isDownloaded = optionsDownloaded,
            isLiked = isLiked,
            artistFollowed = isOptionsArtistFollowed,
            guestMode = jamState.role == com.ysiken.music.data.jam.JamController.Role.GUEST,
            onDismiss = appViewModel::closeOptions,
            onToggleLike = { appViewModel.toggleLikeFromOptions(song) },
            onToggleArtistFollow = { appViewModel.toggleArtistFollow(song) },
            onHiFiSearch = {
                appViewModel.openHiFiForSong(song)
                navController.navigate(Routes.hifiIn(currentTabGraph()))
                appViewModel.closeOptions()
            },
            onJamShare = { appViewModel.shareViaJam(song) },
            onRadio = { appViewModel.startRadio(song) },
            onAction = { option ->
                when (option) {
                    SongOption.AddToQueue -> appViewModel.addToQueue(song)
                    SongOption.PlayNext -> appViewModel.playNext(song)
                    SongOption.AddToPlaylist -> showPlaylistDialog = true
                    SongOption.GoToArtist -> {
                        song.artistBrowseId?.let {
                            navController.navigate(Routes.browseIn(currentTabGraph(), it))
                        }
                        appViewModel.closeOptions()
                    }
                    SongOption.GoToAlbum -> {
                        song.albumId?.let {
                            navController.navigate(Routes.browseIn(currentTabGraph(), it))
                        }
                        appViewModel.closeOptions()
                    }
                    SongOption.Export -> appViewModel.export(song)
                    SongOption.Download -> appViewModel.download(song)
                    SongOption.DeleteDownload -> appViewModel.deleteDownload(song)
                    SongOption.Share -> appViewModel.share(song)
                    SongOption.RemoveLiked -> appViewModel.closeOptions()
                    SongOption.DislikeSong -> appViewModel.dislikeSong(song)
                    SongOption.DislikeArtist -> appViewModel.dislikeArtist(song.artist)
                    SongOption.JamSuggest -> {
                        appViewModel.jamController.requestPlay(song)
                        android.widget.Toast.makeText(context, "Şarkı ev sahibine önerildi", android.widget.Toast.LENGTH_SHORT).show()
                        appViewModel.closeOptions()
                    }
                    SongOption.JamAddToQueue -> {
                        appViewModel.jamController.addToHostQueue(song)
                        android.widget.Toast.makeText(context, "Şarkı Jam sırasına eklendi", android.widget.Toast.LENGTH_SHORT).show()
                        appViewModel.closeOptions()
                    }
                }
            },
        )
    }

    if (showPlaylistDialog) {
        optionsSong?.let { song ->
            AddToPlaylistDialog(
                playlists = playlists.toImmutableList(),
                onDismiss = { showPlaylistDialog = false },
                onCreateAndAdd = { name ->
                    appViewModel.addToNewPlaylist(song, name)
                    showPlaylistDialog = false
                },
                onSelect = { playlist ->
                    appViewModel.addToExistingPlaylist(playlist, song)
                    showPlaylistDialog = false
                },
            )
        }
    }

    followConflict?.let { conflict ->
        ArtistFollowConflictDialog(
            artistName = conflict.name,
            existing = conflict.existing.toImmutableList(),
            onKeepExisting = { appViewModel.resolveFollowConflict(false) },
            onMergeFollowNew = { appViewModel.resolveFollowConflict(true) },
        )
    }
}


