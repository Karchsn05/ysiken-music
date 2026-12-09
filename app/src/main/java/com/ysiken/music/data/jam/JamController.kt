package com.ysiken.music.data.jam

import android.content.Context
import android.os.Build
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import com.ysiken.music.core.player.PlayerConnection
import com.ysiken.music.data.settings.SettingsRepository
import com.ysiken.music.domain.model.Song
import com.ysiken.music.domain.repository.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Jam = internet üzerinden birlikte dinleme (MQTT broker üzerinden kontrol paketi):
 *  - HOST: davet linki üretir (ysiken://jam?room=<kod>), oynatma durumunu /state olarak yayınlar.
 *  - MISAFİR: linki açınca veya kodu girince bağlanır, /state dinler ve kendi oynatıcısını aynalar.
 *  - İSTEKLER: misafir REQUEST_PLAY, REQUEST_TAKEOVER veya ADD_QUEUE komutları gönderebilir.
 *  - EV SAHİBİ DEVRİ: host "devret" der veya isteği kabul eder -> misafir host olur.
 */
@Singleton
class JamController @Inject constructor(
    private val playerConnection: PlayerConnection,
    private val settingsRepository: SettingsRepository,
    private val libraryRepository: LibraryRepository,
    @ApplicationContext private val context: Context,
) {
    enum class Role { NONE, HOST, GUEST }
    enum class Transport { INTERNET }

    sealed interface JamRequest {
        val requesterName: String

        data class PlayRequest(
            val song: Song,
            override val requesterName: String,
        ) : JamRequest

        data class TakeoverRequest(
            override val requesterName: String,
            /** Devir spoof fix: hedefi isim yerineclientId ile eşleştir. */
            val requesterClientId: String? = null,
        ) : JamRequest
    }

    @androidx.compose.runtime.Immutable
    data class JamUiState(
        val role: Role = Role.NONE,
        val transport: Transport = Transport.INTERNET,
        val roomCode: String? = null,
        val inviteLink: String? = null,
        val hostName: String? = null,
        val hostTheme: String? = null,
        val hostPlaylists: List<JamPlaylistItem> = emptyList(),
        val hostRecentSongs: List<JamSongItem> = emptyList(),
        val hostLikedSongs: List<JamSongItem> = emptyList(),
        val guestConnected: Boolean = false,
        val status: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val powerManager: PowerManager? by lazy { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }

    private val _state = MutableStateFlow(JamUiState())
    val state: StateFlow<JamUiState> = _state.asStateFlow()

    private val _incomingRequest = MutableStateFlow<JamRequest?>(null)
    val incomingRequest: StateFlow<JamRequest?> = _incomingRequest.asStateFlow()

    /** _incomingRequest'in konulduğu an — 60 sn sonra otomatik düşer
     *  (temizlik fix: istek hiç expire olmuyordu). */
    @Volatile private var incomingRequestAtMs: Long = 0L

    private val _songSuggestion = MutableStateFlow<Song?>(null)
    val songSuggestion: StateFlow<Song?> = _songSuggestion.asStateFlow()

    private var internetLink: JamInternetLink? = null
    private var token: String = ""

    /** Bağlantı token'ı: davet linkinde taşınır (ysiken://jam?room=X&t=Y),
     *  misafir komutlarında geri gönderir. Yalnız oda kodunu bilen dinleyici
     *  komut gönderemez (kamuya açık broker'da temel gizlilik). */
    @Volatile private var linkToken: String = ""

    private val guestPresence = JamGuestPresence()
    @Volatile private var guestToken: String = ""

    /** Token sıkılaştırması (2026-10-05): host GERÇEK bir davet linki ürettiyse
     *  (startHostingInternet yeni linkToken attıysa) komutlarda YALNIZ linkToken
     *  geçerli — oda kodu fallback'i linkToken'ın amacını çökertiyordu.
     *  Link üretilmemiş eski akışta (becomeInternetHost'un fallback'i) oda kodu
     *  kabulü korunur. */
    @Volatile private var linkTokenPublished: Boolean = false

    /** Oturum-başına benzersiz istemci kimliği (devir spoof fix, 2026-10-05):
     *  hedefli devir eşleşmesi display-name yerine BU kimlikle yapılır — aynı
     *  Build.MODEL'den iki misafir karışamaz, requesterName spoof'lanamaz. */
    @Volatile private var selfClientId: String = java.util.UUID.randomUUID().toString()

    /** Devir penceresi sırasında snapshot yayını durur (eski host'un takeOver
     *  paketini ezmesi engellenir — 2026-10-03 yarış fix). */
    @Volatile private var transferring = false

    /** Eski host, misafire dönerken kendi retained devir paketini görüp TEKRAR
     *  host olmasın: bu damgaya kadar gelen takeOver paketleri yok sayılır. */
    @Volatile private var ignoreTakeoverUntilMs: Long = 0L

    @Volatile private var cachedRecentSongs: List<JamSongItem> = emptyList()
    @Volatile private var cachedLikedSongs: List<JamSongItem> = emptyList()
    @Volatile private var cachedPlaylists: List<JamPlaylistItem> = emptyList()

    companion object {
        const val LEAD_TIME_NEW_SONG_MS = 2500L
        const val LEAD_TIME_RESUME_MS = 500L
        const val LEAD_TIME_SEEK_MS = 1000L

        /** Gelen misafir isteği ekranda bu süreden sonra otomatik düşer. */
        const val INCOMING_REQUEST_EXPIRE_MS = 60_000L

        /** Misafir sessizlik eşiği: ping aralığı ~30 sn — 3 ping'lik sessizlik
         *  (90 sn) misafirin gittiğini sayar (bayatlık bekçisi, 2026-10-06). */
        const val GUEST_STALE_MS = 90_000L
    }

    @Volatile private var targetVideoId: String? = null
    @Volatile private var isPreparingMirror: Boolean = false

    @Volatile private var pendingStartEpochMs: Long = 0L
    @Volatile private var clockOffset: Long = 0L
    @Volatile private var bestPingRtt: Long = Long.MAX_VALUE

    /** Host anlık oynatma anlık görüntüsü — MQTT buradan okur.
     *  THREAD FIX (2026-10-05): eski @Volatile snapshotPacket alanı Main ve IO
     *  collector'lardan KİLİTSİZ copy-modify-write ile güncelleniyordu; bileşik
     *  işlemler yarıştı. MutableStateFlow + update{} ile güncellemeler atomik.
     *  (Eski snapshotJson alanı hiçbir yerden okunmadığı için kaldırıldı —
     *  JamInternetLink yayında zaten yeniden kodluyor.) */
    private val _snapshot = MutableStateFlow(JamStatePacket())
    private var importantPublishJob: Job? = null

    /** Snapshot yayıncısı. important=false → nabız tiki: retry yok, bağlantı
     *  yoksa sessizce düşer. important=true → önemli geçiş (isPlaying değişimi,
     *  seek, takeOver, TAM kitaplık snapshot'ı): IO'da sınırlı retry — 1 sn'lik
     *  nabız döngüsünde retry patlaması olmasın diye ayrım zorunlu. */
    private fun publishSnapshot(important: Boolean, qos: Int = 0) {
        val link = internetLink ?: return
        if (!important) {
            link.publishState(_snapshot.value, qos)
        } else {
            importantPublishJob?.cancel()
            importantPublishJob = scope.launch(Dispatchers.IO) {
                link.publishStateImportant(_snapshot.value, qos)
            }
        }
    }

    val isGuest: Boolean get() = _state.value.role == Role.GUEST

    init {
        // Misafir şarkı çalmaya çalıştığında doğrudan öneri menüsünü tetikle
        JamGate.onGuestSongAttempt = { song ->
            _songSuggestion.value = song
        }

        // Host kitaplık verilerini dinle ve önbelleğe al.
        // v1.0.3: Jam kapalıyken bu akışlar HİÇ dinlenmez (boşuna sorgu/pil yok).
        scope.launch(Dispatchers.IO) {
            if (!JamAvailability.enabled) return@launch
            libraryRepository.recentlyPlayed(30).collect { list ->
                cachedRecentSongs = list.map { e ->
                    JamSongItem(
                        videoId = e.videoId,
                        title = e.title,
                        artist = e.artist,
                        thumbnail = e.thumbnail,
                        durationSec = e.durationSec,
                    )
                }
                if (_state.value.role == Role.HOST) {
                    refreshSnapshot()
                    publishSnapshot(important = true)
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            if (!JamAvailability.enabled) return@launch
            libraryRepository.likedSongs().collect { list ->
                cachedLikedSongs = list.map { e ->
                    JamSongItem(
                        videoId = e.videoId,
                        title = e.title,
                        artist = e.artist,
                        thumbnail = e.thumbnail,
                        durationSec = e.durationSec,
                    )
                }
                if (_state.value.role == Role.HOST) {
                    refreshSnapshot()
                    publishSnapshot(important = true)
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            if (!JamAvailability.enabled) return@launch
            libraryRepository.playlists().collect { list ->
                cachedPlaylists = list.map { p ->
                    // WP-09 (sınıf 1): CE yutulursa iptal anında boş şarkı listeli sahte snapshot yayınlanırdı.
                    val songs = runCatching { libraryRepository.playlistSongs(p.id).first() }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                        .getOrDefault(emptyList())
                    val songItems = songs.map { e ->
                        JamSongItem(
                            videoId = e.videoId,
                            title = e.title,
                            artist = e.artist,
                            thumbnail = e.thumbnail,
                            durationSec = e.durationSec,
                        )
                    }
                    JamPlaylistItem(
                        id = p.id.toString(),
                        name = p.name,
                        songCount = songItems.size,
                        songs = songItems,
                    )
                }
                if (_state.value.role == Role.HOST) {
                    refreshSnapshot()
                    publishSnapshot(important = true)
                }
            }
        }

        // Host tarafı: oynatma akışlarını anlık görüntüde tut (main thread)
        scope.launch {
            if (!JamAvailability.enabled) return@launch
            playerConnection.nowPlaying.collect { _ ->
                if (_state.value.role != Role.HOST || transferring) return@collect
                refreshSnapshot()
                publishSnapshot(important = true)
            }
        }
        // isPlaying değiştiğinde anında yayınla (önemli geçiş — retry'lı)
        scope.launch {
            if (!JamAvailability.enabled) return@launch
            playerConnection.isPlaying.collect { _ ->
                if (_state.value.role != Role.HOST || transferring) return@collect
                refreshSnapshot()
                publishSnapshot(important = true)
            }
        }
        // Periyodik NABIZ yayını: yalnız oynatma durumu — kitaplık
        // alanları taşıMAZ ve RETRYSIZ yayılır (nabız tikinde retry patlaması
        // olmasın).
        // Pil ve CPU optimizasyonu (Eksen 7 fix):
        // 1) Host değilse: yayın yapılmaz, 5 sn uyur.
        // 2) Misafir yoksa (boş oda): yayın yapılmaz/seyreltilir (15 sn).
        // 3) Oynatma duraklatılmışsa: durum sabit olduğundan nabız 10 sn'ye gevşetilir.
        // 4) Ekran kapalıysa: misafir yerel saatle interpolasyon sürdürdüğünden
        //    yayın periyodu 5 sn'ye gevşetilir, CPU uyanması önlenir ve radyo modem tasarrufa geçer.
        // 5) Yalnızca ekran açıkken, bağlı misafir varken ve çalarken 1 sn'lik hassas yayın sürdürülür.
        scope.launch {
            while (isActive) {
                // Jam oturumu kapalıyken veya bağlı misafir yokken coroutine'i askıya al (CPU / pil tasarrufu)
                val current = _state.value
                val isHost = current.role == Role.HOST && !transferring
                val hasGuest = current.guestConnected

                if (!isHost || !hasGuest) {
                    _state.first { it.role == Role.HOST && !transferring && it.guestConnected }
                    continue
                }

                val isPlaying = playerConnection.isPlaying.value
                val isScreenInteractive = powerManager?.isInteractive ?: true
                internetLink?.isInteractive = isScreenInteractive

                refreshSnapshot(full = false)
                publishSnapshot(important = false)

                // İstek süresi dolduysa düş (temizlik fix): misafir isteği
                // 60 sn sonra kendiliğinden kaybolur, ekranda birikmez.
                if (_incomingRequest.value != null &&
                    incomingRequestAtMs > 0L &&
                    System.currentTimeMillis() - incomingRequestAtMs > INCOMING_REQUEST_EXPIRE_MS
                ) {
                    _incomingRequest.value = null
                    incomingRequestAtMs = 0L
                }
                // MİSAFİR BAYATLIK BEKÇİSİ (leave-notu fix'in ikinci katmanı):
                // bağlı misafir ~30 sn'de bir ping atar; GUEST_STALE_MS'i aşan
                // sessizlik = misafir gitti (notsuz ayrılış: çökme, uygulama
                // ölümü, ağ kopması) → guestConnected geri alınır; Devret
                // guard'ı boş odada devir yapmaz.
                guestPresence.removeStale(System.currentTimeMillis(), GUEST_STALE_MS)
                if (_state.value.role == Role.HOST &&
                    _state.value.guestConnected &&
                    !guestPresence.isConnected()
                ) {
                    JamGate.hasGuest = false
                    _state.value = _state.value.copy(
                        guestConnected = false,
                        status = "Misafir bağlantısı koptu",
                    )
                    android.util.Log.i("Jam", "Misafir bayatlığı — bağlantı koptu sayıldı (>${GUEST_STALE_MS / 1000}s sessizlik)")
                }

                val sleepMs = when {
                    !isPlaying -> 10_000L
                    !isScreenInteractive -> 5_000L
                    else -> 1_000L
                }
                delay(sleepMs)
            }
        }
        // Misafir saat kalibrasyonu: 30 sn'de bir mikro-ping — mobil ağda RTT
        // kayarsa clockOffset güncel kalır (drift birikmez).
        scope.launch {
            while (isActive) {
                if (_state.value.role != Role.GUEST || internetLink == null) {
                    _state.first { it.role == Role.GUEST && internetLink != null }
                }
                delay(30_000)
                if (_state.value.role == Role.GUEST && internetLink != null) {
                    internetLink?.publishCommand(
                        JamCommand(
                            token = guestToken.ifBlank { token },
                            action = "ping",
                            senderClientId = selfClientId,
                            clientEpochMs = System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
    }

    fun openSongSuggestion(song: Song) {
        _songSuggestion.value = song
    }

    fun dismissSongSuggestion() {
        _songSuggestion.value = null
    }

    /** Ev sahibi ileri sardığında milisaniyelik senkronize yayınlar. */
    fun notifySeek(positionMs: Long) {
        if (_state.value.role == Role.HOST) {
            scheduleHostSeek(positionMs)
        }
    }

    /** Ev sahibi olma başlatıcısı (doğrudan internet modu). */
    fun startHosting() {
        startHostingInternet()
    }

    /**
     * İNTERNET MODU: Farklı ağlardaki telefonlar.
     * Broker yalnız kontrol ve komut mesajlarını taşır.
     */
    fun startHostingInternet() {
        if (!JamAvailability.enabled) {
            _state.value = JamUiState(status = "Jam bu sürümde devre dışı")
            return
        }
        JamGate.guestLock = false
        stop()
        val code = JamCodeGenerator.generate()
        token = code
        linkToken = code
        linkTokenPublished = false
        selfClientId = java.util.UUID.randomUUID().toString()
        becomeInternetHost(token)
    }

    private fun becomeInternetHost(room: String) {
        if (!JamAvailability.enabled) return
        cleanUpJamGateHooks()
        JamGate.guestLock = false
        JamGate.isHost = true
        JamGate.hasGuest = _state.value.guestConnected
        JamGate.onHostPlay = { songs, index -> scheduleHostPlay(songs, index) }
        JamGate.onHostTogglePlayPause = { scheduleHostTogglePlayPause() }
        JamGate.onHostSeek = { pos -> scheduleHostSeek(pos) }
        JamGate.onHostNext = { scheduleHostNext() }
        JamGate.onHostPrevious = { force -> scheduleHostPrevious(force) }
        JamGate.onHostAutoTransition = { scheduleHostAutoTransition() }

        stop()
        transferring = false
        targetVideoId = null
        isPreparingMirror = false
        token = room
        if (linkToken.isBlank()) {
            // Devir sonrası host olan misafir: odanın yayınlanmış link
            // token'ını (katıldığı linkin &t= değeri) MİRAS AL — mevcut
            // misafirlerin komutları kesilmesin, link token'ı amacına uygun
            // kalır (yalnız link sahipleri komut gönderir). Miras alınacak
            // token yoksa (elle kod girişi) oda kodu token olur ve oda kodu
            // kabulü açık kalır (eski akış).
            val inherited = guestToken
            if (inherited.isNotBlank()) {
                linkToken = inherited
                linkTokenPublished = true
            } else {
                linkToken = room
                linkTokenPublished = false
            }
        }
        selfClientId = java.util.UUID.randomUUID().toString()
        val myDisplayName = settingsRepository.settings.value.jamDisplayName.ifBlank { Build.MODEL }
        val link = JamInternetLink(
            room = room,
            isHost = true,
            isInteractive = powerManager?.isInteractive ?: true,
            onState = null,
            onCommand = { cmd ->
                scope.launch { handleHostIncomingCommand(cmd) }
            },
            onConnected = { reconnect ->
                if (reconnect && _state.value.role == Role.HOST && !transferring) {
                    android.util.Log.i("Jam", "Host broker'a yeniden bağlandı — taze state ile LWT eziliyor")
                    refreshSnapshot(full = false)
                    publishSnapshot(important = true, qos = 1)
                }
            },
        )
        val cleanRoom = room.trim().uppercase()
        internetLink = link
        val invite = cleanRoom
        // O6: oda kodu/log'da oturum sırrı yazılmaz.
        _state.value = JamUiState(
            role = Role.HOST,
            transport = Transport.INTERNET,
            roomCode = cleanRoom,
            inviteLink = invite,
            hostName = myDisplayName,
            status = "Jam açık — Kod: $cleanRoom",
        )
        scope.launch {
            runCatching { link.connect() }
                .onSuccess {
                    refreshSnapshot()
                    // host_lost/kalıcı devir hedefi gibi eski retained izleri temizle
                    _snapshot.update {
                        it.copy(
                            takeOver = false,
                            takeOverTarget = null,
                            takeOverTargetClientId = null,
                            note = null,
                            hostName = myDisplayName,
                        )
                    }
                    publishSnapshot(important = true, qos = 1)
                }
                .onFailure {
                    // WP-09 (sınıf 1): iptal "bağlanılamadı" durumuna çevrilmez.
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    _state.value = JamUiState(status = "Broker'a bağlanılamadı: ${it.message}")
                }
        }
    }

    /** İnternet davet linkiyle misafir katılımı: ysiken://jam?room=<kod> */
    private fun joinInternet(room: String) {
        if (!JamAvailability.enabled) return
        cleanUpJamGateHooks()
        JamGate.guestLock = true
        stop()
        transferring = false
        targetVideoId = null
        isPreparingMirror = false
        val cleanRoom = room.trim().uppercase()
        token = cleanRoom
        selfClientId = java.util.UUID.randomUUID().toString()
        bestPingRtt = Long.MAX_VALUE
        val link = JamInternetLink(
            room = room,
            isHost = false,
            isInteractive = powerManager?.isInteractive ?: true,
            onState = { packet ->
                scope.launch {
                    // HOST KAYBI (ghost-host fix): LWT/leave-cleanup paketi —
                    // boş state'i aynalama, kullanıcıyı bilgilendir. Eski sürüm
                    // göndericilerin `note`'su yok; o paketler buraya girmez.
                    if (packet.note == JamPackets.NOTE_HOST_LOST) {
                        _state.value = _state.value.copy(
                            status = "Ev sahibi bağlantısı koptu — oda kapandı",
                        )
                        return@launch
                    }
                    if (packet.takeOver && _state.value.role == Role.GUEST) {
                        // Kendi devir paketimizin retained yankısı → yok say
                        if (System.currentTimeMillis() < ignoreTakeoverUntilMs) return@launch
                        val myDisplayName = settingsRepository.settings.value.jamDisplayName.ifBlank { Build.MODEL }
                        // Hedefli devir (spoof fix, 2026-10-05): güvenilir eşleşme
                        // oturum-başına benzersiz clientId ile — display-name
                        // spoof'lanabilir ve aynı Build.MODEL'de belirsizdi;
                        // yalnız ESKİ sürüm host'lar (alanı bilmeyen) için yedek.
                        val targetClientId = packet.takeOverTargetClientId
                        val targetName = packet.takeOverTarget
                        val isTarget = when {
                            !targetClientId.isNullOrBlank() -> targetClientId == selfClientId
                            !targetName.isNullOrBlank() -> targetName == myDisplayName
                            else -> true // broadcast: alanı olmayan eski akış
                        }
                        if (isTarget) {
                            _state.value = _state.value.copy(
                                role = Role.HOST,
                                hostName = myDisplayName,
                                status = "Ev sahipliği size devredildi",
                            )
                            becomeInternetHost(room)
                        }
                        return@launch
                    } else {
                        mirrorPlayback(packet.playback)
                        _state.value = _state.value.copy(
                            role = Role.GUEST,
                            transport = Transport.INTERNET,
                            roomCode = cleanRoom,
                            hostName = packet.hostName.ifBlank { "İnternet ev sahibi" },
                            hostTheme = packet.themeMode,
                            // Nabız paketleri kitaplık alanlarını BOŞ taşır —
                            // önceki (dolu) değerler korunur, ekran boşalmaz.
                            hostPlaylists = packet.hostPlaylists.ifEmpty { _state.value.hostPlaylists },
                            hostRecentSongs = packet.hostRecentSongs.ifEmpty { _state.value.hostRecentSongs },
                            hostLikedSongs = packet.hostLikedSongs.ifEmpty { _state.value.hostLikedSongs },
                            status = null,
                        )
                    }
                }
            },
            onCommand = { cmd ->
                if (cmd.action == "pong") {
                    handleGuestIncomingPong(cmd)
                }
            },
        )
        internetLink = link
        _state.value = JamUiState(
            role = Role.GUEST,
            transport = Transport.INTERNET,
            roomCode = cleanRoom,
            status = "İnternet üzerinden bağlanılıyor…",
        )
        scope.launch {
            runCatching { link.connect() }
                .onSuccess {
                    repeat(3) { index ->
                        val ping = JamCommand(
                            token = guestToken.ifBlank { token },
                            action = "ping",
                            senderClientId = selfClientId,
                            clientEpochMs = System.currentTimeMillis(),
                        )
                        link.publishCommand(ping)
                        if (index < 2) delay(100)
                    }
                }
                .onFailure {
                    // WP-09 (sınıf 1): iptal "bağlanılamadı" durumuna çevrilmez, guestLock bırakılmaz.
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    _state.value = JamUiState(status = "Broker'a bağlanılamadı: ${it.message}")
                    JamGate.guestLock = false
                }
        }
    }

    /**
     * Misafir için girilen metinden (tam ysiken://jam?room=... veya 8 haneli kod)
     * oda kodunu ayıklayıp joinInternet(room) çağırır.
     */
    fun joinFromCodeOrLink(input: String): Boolean {
        if (!JamAvailability.enabled) return false
        val trimmed = input.trim()
        if (trimmed.isBlank()) return false

        // 1. Uri query parameter room/code kontrolü (+ t = bağlantı token'ı)
        val uri = runCatching { android.net.Uri.parse(trimmed) }.getOrNull()
        val queryRoom = uri?.getQueryParameter("room") ?: uri?.getQueryParameter("code")
        if (!queryRoom.isNullOrBlank()) {
            val clean = queryRoom.trim().uppercase()
            guestToken = uri?.getQueryParameter("t")?.trim().orEmpty().ifBlank { clean }
            joinInternet(clean)
            return true
        }

        // 2. regex ile room= veya code= aranması
        val roomRegex = Regex("""(?:room|code)=([a-zA-Z0-9_-]{4,16})""", RegexOption.IGNORE_CASE)
        val matchRoom = roomRegex.find(trimmed)
        if (matchRoom != null) {
            val code = matchRoom.groupValues[1].uppercase()
            guestToken = code
            joinInternet(code)
            return true
        }

        // 3. Doğrudan kod girişi: boşluk, tire, alt çizgi temizle (Örn: "K7M 9P2", "k7-m9-p2")
        val cleanCode = trimmed.replace(Regex("""[\s\-_]"""), "").uppercase()
        if (cleanCode.length in 4..16 && cleanCode.matches(Regex("""[A-Z0-9]+"""))) {
            guestToken = cleanCode
            joinInternet(cleanCode)
            return true
        }

        return false
    }

    /** Geriye dönük uyumluluk: derin linkten gelen bağlantıyı karşılar. */
    fun joinFromLink(uriString: String): Boolean = joinFromCodeOrLink(uriString)

    /** Misafir istek metodları: Host'a komut gönderir (token doğrulamalı). */
    fun requestPlay(song: Song, requesterName: String? = null) {
        if (!JamAvailability.enabled) return
        val myName = requesterName?.ifBlank { null }
            ?: settingsRepository.settings.value.jamDisplayName.ifBlank { Build.MODEL }
        val cmd = JamCommand(
            token = guestToken.ifBlank { token },
            action = "REQUEST_PLAY",
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            thumbnail = song.thumbnail,
            durationSec = song.durationSec,
            requesterName = myName,
            senderClientId = selfClientId,
        )
        sendCommand(cmd)
    }

    fun requestTakeover(requesterName: String? = null) {
        if (!JamAvailability.enabled) return
        val myName = requesterName?.ifBlank { null }
            ?: settingsRepository.settings.value.jamDisplayName.ifBlank { Build.MODEL }
        val cmd = JamCommand(
            token = guestToken.ifBlank { token },
            action = "REQUEST_TAKEOVER",
            requesterName = myName,
            senderClientId = selfClientId,
        )
        sendCommand(cmd)
    }

    fun addToHostQueue(song: Song) {
        if (!JamAvailability.enabled) return
        val myName = settingsRepository.settings.value.jamDisplayName.ifBlank { Build.MODEL }
        val cmd = JamCommand(
            token = guestToken.ifBlank { token },
            action = "ADD_QUEUE",
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            thumbnail = song.thumbnail,
            durationSec = song.durationSec,
            requesterName = myName,
            senderClientId = selfClientId,
        )
        sendCommand(cmd)
    }

    private fun sendCommand(cmd: JamCommand) {
        val link = internetLink ?: return
        scope.launch(Dispatchers.IO) {
            link.publishCommand(cmd)
        }
    }

    /** Host tarafında gelen misafir isteğini kabul etme. */
    fun acceptRequest(req: JamRequest) {
        when (req) {
            is JamRequest.PlayRequest -> {
                playerConnection.play(listOf(req.song))
            }
            is JamRequest.TakeoverRequest -> {
                // Hedefli devir: GÜVENİLİR eşleşme clientId ile (spoof fix);
                // isim yalnız paketteki UX gösterimi / eski-sürüm yedeği.
                transferHost(
                    targetGuestName = req.requesterName,
                    targetClientId = req.requesterClientId,
                )
            }
        }
        if (_incomingRequest.value == req) {
            _incomingRequest.value = null
            incomingRequestAtMs = 0L
        }
    }

    /** Host tarafında gelen misafir isteğini reddetme. */
    fun dismissRequest() {
        _incomingRequest.value = null
        incomingRequestAtMs = 0L
    }

    /** İsteği zaman damgasıyla kuyruğa koy (60 sn otomatik düşer). */
    private fun postIncomingRequest(req: JamRequest) {
        incomingRequestAtMs = System.currentTimeMillis()
        _incomingRequest.value = req
        scope.launch {
            delay(INCOMING_REQUEST_EXPIRE_MS)
            if (_incomingRequest.value == req) {
                _incomingRequest.value = null
                incomingRequestAtMs = 0L
            }
        }
    }

    fun leave() {
        val wasHost = _state.value.role == Role.HOST
        cleanUpJamGateHooks()
        JamGate.guestLock = false
        if (wasHost) {
            // GHOST-HOST FIX: retained oda state'ini host_lost ile ezip çık
            // (bağlantı hâlâ açıksa) — boş odada hayalet host kalmasın.
            // Çökme/kopma anını JamInternetLink'teki LWT karşılar.
            internetLink?.publishHostLost()
            stop()
            // TEMİZLİK FIX: token'lar sıfırlanmazsa eski oturumun sırları sonraki
            // oturuma sızar (linkToken yeni hostta yeniden kullanılabilir).
            token = ""
            linkToken = ""
            guestToken = ""
            linkTokenPublished = false
            incomingRequestAtMs = 0L
            ignoreTakeoverUntilMs = 0L
            _state.value = JamUiState()
            return
        }
        // MİSAFİR AYRILMA NOTU (2-emülatör E2E fix, 2026-10-06 — kullanıcı:
        // "kendim bir jam başlatıyorum, kimseyi çağırmadan devrediyorum, ve ben
        // bir hiçliğin guesti oluyorum"): misafir ayrılırken odaya "leave"
        // komutu yayınlanır — host'un guestConnected'i ANINDA false'a düşer.
        // Kök neden: host guestConnected'i yalnız İLK temasta true yazıyordu,
        // misafir sessizce gidince bayat true kalıyor ve Devret guard'ı
        // geçiyordu (host "hiçliğin guesti" oluyordu). Bekçi (aşağıdaki
        // GUEST_STALE_MS) çökme/uygulama-ölümü gibi notsuz ayrılışları da
        // yakalar. Not eski sürüm host'larında bilinmeyen aksiyon olarak
        // sessizce düşer — geriye uyumlu.
        val link = internetLink
        val leaveNote = JamCommand(
            token = guestToken.ifBlank { token },
            action = "leave",
            requesterName = "Misafir",
            senderClientId = selfClientId,
        )
        // UI hemen sıfırlanır; bağlantı notu broker'a ulaştıktan sonra kapanır
        // (publish → stop sıralı çalışır).
        scope.launch {
            if (link != null) runCatching { link.publishCommand(leaveNote) }
            stop()
        }
        token = ""
        linkToken = ""
        guestToken = ""
        linkTokenPublished = false
        incomingRequestAtMs = 0L
        ignoreTakeoverUntilMs = 0L
        _state.value = JamUiState()
    }

    /**
     * Ev sahipliğini devret. Hedefli (targetGuestName + targetClientId) veya
     * broadcast. Hedef EŞLEŞMESİ clientId ile yapılır (spoof fix); isim yalnız
     * ekranda gösterim / eski sürüm misafir yedeği.
     * 2026-10-03 yarış fix: devir penceresi sırasında periyodik snapshot
     * yayınları DURUR (transferin flag'i) — takeOver paketi ezilmez, oda
     * öksüz kalmaz. Devir paketi retained + QoS 1 + retry'lı: kaybolmaz,
     * yeni abone anında alır.
     */
    fun transferHost(targetGuestName: String? = null, targetClientId: String? = null) {
        if (!JamAvailability.enabled) return
        // MİSAFİRSİZ DEVRET GUARD'I (Görev A2, 2026-10-06 — kullanıcı: "kendim
        // bir jam başlatıyorum, kimseyi çağırmadan devrediyorum, ve ben bir
        // hiçliğin guesti oluyorum"): odada bağlı misafir yokken devir
        // anlamsız ve zararlıdır — hedefsiz takeOver paketi host'u boş odanın
        // misafirine düşürür, oda öksüz kalır. UI'da Devret çipi
        // guestConnected=false iken zaten kapalı; bu SAVUNMA KATMANI'dır
        // (acceptRequest yolu yalnız BAĞLI misafirin isteğiyle gelir: ilk
        // temasta guestConnected=true yazılır).
        if (!_state.value.guestConnected) return
        val room = token
        if (room.isBlank()) return
        // Devir sonrası bu cihaz MISAFİR olacak: odanın yayınlanmış link
        // token'ını misafir kimliğine taşı — aksi halde eski host-as-guest'in
        // komutları, token'ı miras alan yeni host tarafından reddedilir.
        if (guestToken.isBlank() && linkToken.isNotBlank()) guestToken = linkToken
        transferring = true
        ignoreTakeoverUntilMs = System.currentTimeMillis() + 8_000L
        cleanUpJamGateHooks()
        _snapshot.update {
            it.copy(
                takeOver = true,
                takeOverTarget = targetGuestName,
                takeOverTargetClientId = targetClientId,
            )
        }
        publishSnapshot(important = true, qos = 1)
        scope.launch {
            delay(600)
            joinInternet(room)
        }
    }

    private fun stop() {
        importantPublishJob?.cancel()
        importantPublishJob = null
        cleanUpJamGateHooks()
        internetLink?.disconnect()
        internetLink = null
        guestPresence.clear()
        _incomingRequest.value = null
        incomingRequestAtMs = 0L
        bestPingRtt = Long.MAX_VALUE
        clockOffset = 0L
        transferring = false
        targetVideoId = null
        isPreparingMirror = false
    }

    private fun handleHostIncomingCommand(cmd: JamCommand) {
        if (cmd.action == "pong") return
        // TOKEN SIKILAŞTIRMASI (güvenlik fix, 2026-10-05):
        //  - Host bir davet linki ürettiyse (linkTokenPublished=true) komutta
        //    YALNIZ linkToken kabul edilir. Eski kural "linkToken VEYA oda kodu"
        //    fallback'i, linki olmayan (sadece oda kodunu deneme-yanılma/izleyen
        //    broker trafiğinden çözen) herkesin komut göndermesine izin
        //    veriyordu — linkToken'ın amacını çökertiyordu.
        //  - Link üretilmemiş eski akışta (becomeInternetHost fallback'i:
        //    linkToken == oda kodu) elle kod girişiyle katılan misafir kabul edilir.
        if (!JamCommandAuthorization.isAuthorized(
                expectedToken = linkToken,
                roomCode = token,
                linkTokenPublished = linkTokenPublished,
                candidateToken = cmd.token,
            )
        ) {
            android.util.Log.w("Jam", "Jam command REJECTED (bad token, action=${cmd.action})")
            return
        }
        val guestId = cmd.senderClientId
        // MİSAFİR AYRILDI (leave notu — leave()'teki fix'in host karşılığı):
        // isFirstContact'tan ÖNCE işlenir ki leave komutu guestConnected'i
        // tekrar true'a çekmesin.
        if (cmd.action == "leave") {
            guestPresence.markLeft(guestId)
            val hasGuests = guestPresence.isConnected()
            if (_state.value.guestConnected != hasGuests) {
                JamGate.hasGuest = hasGuests
                _state.value = _state.value.copy(
                    guestConnected = hasGuests,
                    status = "Misafir ayrıldı",
                )
            }
            android.util.Log.i("Jam", "Misafir ayrıldı (leave notu)")
            return
        }
        guestPresence.markSeen(guestId, System.currentTimeMillis())
        val isFirstContact = !_state.value.guestConnected
        if (isFirstContact) {
            JamGate.hasGuest = true
            _state.value = _state.value.copy(
                guestConnected = true,
                status = "Misafir bağlandı — birlikte dinliyorsunuz",
            )
            // İLK TEMASTA DERHAL STATE GÖNDERİMİ: Misafir ping atarak bağlandığında
            // son şarkı bilgisini anında alsın (retained state düşmüş/LWT kalmış olsa dahi).
            refreshSnapshot(full = true)
            publishSnapshot(important = true, qos = 1)
        }
        if (cmd.action == "ping") {
            sendCommand(
                JamCommand(
                    token = token,
                    action = "pong",
                    clientEpochMs = cmd.clientEpochMs,
                    hostEpochMs = System.currentTimeMillis(),
                ),
            )
            return
        }
        if (isFirstContact) {
            // Gerçek komutla (REQUEST_*/ADD_QUEUE) ilk temas: TAM kitaplık
            // snapshot'ı gönder (güvence; retained state de ilk bakışta gider).
            refreshSnapshot()
            publishSnapshot(important = true, qos = 1)
        }
        when (cmd.action) {
            "REQUEST_PLAY" -> {
                // Sıkılaştırma (Görev J güvenlik turu, 2026-10-06): videoId'siz
                // istek yok — boş şarkı host kabul ederse oynatıcı hatası
                // üretir. Meşru göndericiler (requestPlay) daima gerçek
                // videoId taşır; davranış daraltıcı, geriye uyumlu.
                if (cmd.videoId.isNullOrBlank()) return
                if (playerConnection.queue.value.size >= 100) {
                    android.util.Log.w("Jam", "ADD_QUEUE reddedildi: Kuyruk tavanına (100) ulaşıldı")
                    return
                }
                val song = Song(
                    videoId = cmd.videoId.orEmpty(),
                    title = cmd.title.orEmpty(),
                    artist = cmd.artist.orEmpty(),
                    thumbnail = cmd.thumbnail.orEmpty(),
                    durationSec = cmd.durationSec,
                )
                postIncomingRequest(
                    JamRequest.PlayRequest(
                        song = song,
                        requesterName = cmd.requesterName?.ifBlank { "Misafir" } ?: "Misafir",
                    ),
                )
            }
            "REQUEST_TAKEOVER" -> {
                // Devir spoof fix: hedef, isim yerine GÖNDERENİN clientId'si
                // ile eşleştirilir; isim yalnız ekranda gösterilir ve eski
                // sürüm misafirler (alan yok → null) için yedek kalır.
                postIncomingRequest(
                    JamRequest.TakeoverRequest(
                        requesterName = cmd.requesterName?.ifBlank { "Misafir" } ?: "Misafir",
                        requesterClientId = cmd.senderClientId,
                    ),
                )
            }
            "ADD_QUEUE" -> {
                // Sıkılaştırma (Görev J güvenlik turu, 2026-10-06): videoId'siz
                // kuyruk ekleme reddedilir (REQUEST_PLAY ile aynı gerekçe).
                if (cmd.videoId.isNullOrBlank()) return
                if (playerConnection.queue.value.size >= 100) {
                    android.util.Log.w("Jam", "ADD_QUEUE reddedildi: Kuyruk tavanına (100) ulaşıldı")
                    return
                }
                val song = Song(
                    videoId = cmd.videoId.orEmpty(),
                    title = cmd.title.orEmpty(),
                    artist = cmd.artist.orEmpty(),
                    thumbnail = cmd.thumbnail.orEmpty(),
                    durationSec = cmd.durationSec,
                )
                playerConnection.addToQueue(song)
            }
            // GÜVENLİK FİX (2026-10-05): "play | pause | seek | next | previous"
            // dalları KALDIRILDI — tokenlı HER istemci host'un oynatıcısını
            // sessizce sürebiliyordu. Hiçbir UI akışı bu komutları göndermiyor
            // (publishCommand çağrı noktaları tarandı: yalnız ping/REQUEST_*/
            // ADD_QUEUE). Misafirin meşru kontrolü istek-temelli akıştan gider:
            // REQUEST_PLAY → host kabul ederse çalar; JamGate.guestLock misafir
            // play kilidini korur.
        }
    }

    private var lastOffsetCalibrationTime = 0L

    private fun handleGuestIncomingPong(cmd: JamCommand) {
        if (cmd.clientEpochMs > 0 && cmd.hostEpochMs > 0) {
            // Paho callback thread'inde çağrılır — best RTT karşılaştırması atomik olsun
            synchronized(this) {
                val now = System.currentTimeMillis()
                val rtt = (now - cmd.clientEpochMs).coerceAtLeast(0)
                val offset = cmd.hostEpochMs + (rtt / 2) - now
                val isStale = (now - lastOffsetCalibrationTime) > 15_000L
                if (rtt < bestPingRtt || isStale) {
                    bestPingRtt = if (isStale && rtt > bestPingRtt) (bestPingRtt * 2).coerceAtMost(rtt) else rtt
                    lastOffsetCalibrationTime = now
                    clockOffset = offset
                    android.util.Log.i("Jam", "Guest clock offset calibrated (RTT: ${rtt}ms): ${offset}ms")
                }
            }
        }
    }

    private fun cleanUpJamGateHooks() {
        JamGate.isHost = false
        JamGate.hasGuest = false
        JamGate.onHostPlay = null
        JamGate.onHostTogglePlayPause = null
        JamGate.onHostSeek = null
        JamGate.onHostNext = null
        JamGate.onHostPrevious = null
        JamGate.onHostAutoTransition = null
    }

    private fun scheduleHostPlay(songs: List<Song>, startIndex: Int): Boolean {
        val song = songs.getOrNull(startIndex) ?: return false
        val leadMs = if (_state.value.guestConnected) LEAD_TIME_NEW_SONG_MS else 400L
        val startEpochMs = System.currentTimeMillis() + leadMs
        pendingStartEpochMs = startEpochMs

        playerConnection.prepareAndSchedulePlay(
            songs = songs,
            startIndex = startIndex,
            startEpochMs = startEpochMs,
            positionMs = 0L,
        )

        refreshSnapshot(forcedStartEpochMs = startEpochMs)
        publishSnapshot(important = true)
        return true
    }

    private fun scheduleHostTogglePlayPause(): Boolean {
        val isCurrentlyPlaying = playerConnection.isPlaying.value
        if (isCurrentlyPlaying) {
            val currentPos = playerConnection.positionMs.value
            pendingStartEpochMs = 0L
            playerConnection.pauseAt(currentPos)
            _snapshot.update { cur ->
                cur.copy(
                    playback = cur.playback.copy(
                        isPlaying = false,
                        positionMs = currentPos,
                        startEpochMs = 0L,
                    ),
                    takeOver = false,
                )
            }
            publishSnapshot(important = true)
        } else {
            val leadMs = if (_state.value.guestConnected) LEAD_TIME_RESUME_MS else 100L
            val startEpochMs = System.currentTimeMillis() + leadMs
            pendingStartEpochMs = startEpochMs
            playerConnection.scheduleResumeAt(startEpochMs)
            _snapshot.update { cur ->
                cur.copy(
                    playback = cur.playback.copy(
                        isPlaying = true,
                        positionMs = playerConnection.positionMs.value,
                        startEpochMs = startEpochMs,
                    ),
                    takeOver = false,
                )
            }
            publishSnapshot(important = true)
        }
        return true
    }

    private fun scheduleHostSeek(positionMs: Long): Boolean {
        val leadMs = if (_state.value.guestConnected) LEAD_TIME_SEEK_MS else 100L
        val startEpochMs = System.currentTimeMillis() + leadMs
        pendingStartEpochMs = startEpochMs
        playerConnection.seekAndSchedulePlay(positionMs, startEpochMs)
        _snapshot.update { cur ->
            cur.copy(
                playback = cur.playback.copy(
                    positionMs = positionMs,
                    isPlaying = true,
                    startEpochMs = startEpochMs,
                ),
                takeOver = false,
            )
        }
        publishSnapshot(important = true)
        return true
    }

    private fun scheduleHostNext(): Boolean {
        val leadMs = if (_state.value.guestConnected) LEAD_TIME_NEW_SONG_MS else 400L
        val startEpochMs = System.currentTimeMillis() + leadMs
        pendingStartEpochMs = startEpochMs
        playerConnection.seekToNextScheduled(startEpochMs)
        return true
    }

    private fun scheduleHostPrevious(force: Boolean): Boolean {
        val leadMs = if (_state.value.guestConnected) LEAD_TIME_NEW_SONG_MS else 400L
        val startEpochMs = System.currentTimeMillis() + leadMs
        pendingStartEpochMs = startEpochMs
        playerConnection.seekToPreviousScheduled(startEpochMs, force)
        return true
    }

    private fun scheduleHostAutoTransition() {
        val leadMs = if (_state.value.guestConnected) LEAD_TIME_NEW_SONG_MS else 0L
        if (leadMs > 0) {
            val startEpochMs = System.currentTimeMillis() + leadMs
            pendingStartEpochMs = startEpochMs
            playerConnection.pauseAt(0L)
            playerConnection.scheduleResumeAt(startEpochMs)
            refreshSnapshot(forcedStartEpochMs = startEpochMs)
            publishSnapshot(important = true)
        }
    }

    /**
     * Snapshot üretici. full=true → queue + kitaplık alanları dahil (bağlantı
     * kurulduğunda ve kitaplık/oynatma DEĞİŞTİĞİNDE). full=false → hafif nabız
     * (yalnız oynatma durumu, ~200 bayt) — saniyelik döngü bunu kullanır
     * (bant genişliği optimizasyonu 2026-10-03).
     */
    private fun refreshSnapshot(forcedStartEpochMs: Long? = null, full: Boolean = true) {
        val np = playerConnection.nowPlaying.value
        val currentQueue = if (full) {
            // MQTT PAYLOAD GÜVENLİK SINIRI (EOFException / 64KB broker limiti fix):
            // 1000+ şarkılık devasa kuyruklar TCP soketini koparıyordu (max 30 şarkı).
            playerConnection.queue.value.take(30).map { q ->
                JamQueueItem(
                    videoId = q.videoId,
                    title = q.title,
                    artist = q.artist,
                    thumbnail = q.thumbnail,
                    durationSec = q.durationSec,
                )
            }
        } else {
            // Nabız paketinde kuyruk/kitaplık değişmedi — alanları boş gönder,
            // misafir tarafında önceki dolu değerler korunur (ifEmpty mantığı).
            emptyList()
        }
        val hostDisplayName = settingsRepository.settings.value.jamDisplayName.ifBlank { Build.MODEL }
        val currentTheme = settingsRepository.settings.value.themeMode
        val epochToSend = forcedStartEpochMs ?: pendingStartEpochMs
        val playback = if (np != null) {
            JamPlayback(
                videoId = np.videoId,
                title = np.title,
                artist = np.artist,
                thumbnail = np.thumbnail,
                durationSec = np.durationSec,
                positionMs = playerConnection.positionMs.value,
                isPlaying = playerConnection.isPlaying.value,
                startEpochMs = epochToSend,
            )
        } else {
            JamPlayback()
        }
        val packet = JamStatePacket(
            hostName = hostDisplayName,
            playback = playback,
            takeOver = false,
            themeMode = currentTheme,
            queue = currentQueue,
            hostPlaylists = if (full) cachedPlaylists.take(15).map { it.copy(songs = it.songs.take(50).map { s -> s.copy(thumbnail = "") }) } else emptyList(),
            hostRecentSongs = if (full) cachedRecentSongs.take(30).map { s -> s.copy(thumbnail = "") } else emptyList(),
            hostLikedSongs = if (full) cachedLikedSongs.take(80).map { s -> s.copy(thumbnail = "") } else emptyList(),
        )
        if (System.currentTimeMillis() > pendingStartEpochMs) {
            pendingStartEpochMs = 0L
        }
        // Tam paket üretimi: StateFlow ataması atomik (THREAD FIX).
        _snapshot.value = packet
    }

    /** Misafir aynalama: host'un oynatıcısını milisaniyelik senkronize biçimde uygula.
     *  2026-10-03 drift fix: karşılaştırma artık EKSTEKRAPOL EDİLMİŞ pozisyonla —
     *  host'un "startEpochMs anında positionMs'deydi" bilgisi, misafir saatindeki
     *  karşılığına çevrilip geçen süre pozisyona eklenir. Eski kod ham (1 sn gecikmeli)
     *  snapshot pozisyonunu kullanıyordu; misafir sürekli geriden geliyordu. */
    private fun mirrorPlayback(pb: JamPlayback) {
        if (pb.videoId.isBlank()) return
        val nowLocal = System.currentTimeMillis()
        val targetEpochMs = JamSyncMath.localTargetEpochMs(pb, clockOffset)
        val expectedPos = JamSyncMath.expectedPositionMs(pb, nowLocal, clockOffset)
        val np = playerConnection.nowPlaying.value

        // Yeni parça tespiti:
        // Eğer istenen videoId hedeflediğimizden farklıysa VEYA oynatıcıda başka parça varken hazırlık modu aktif değilse
        val isNewTrack = pb.videoId != targetVideoId || (np != null && np.videoId != pb.videoId && !isPreparingMirror)

        if (isNewTrack) {
            targetVideoId = pb.videoId
            isPreparingMirror = true

            val song = Song(
                videoId = pb.videoId,
                title = pb.title.ifBlank { pb.videoId },
                artist = pb.artist,
                durationSec = pb.durationSec,
                thumbnail = pb.thumbnail,
            )

            if (JamSyncMath.shouldPreparePaused(pb)) {
                playerConnection.directPause()
                playerConnection.preparePaused(
                    songs = listOf(song),
                    startIndex = 0,
                    positionMs = pb.positionMs,
                )
                isPreparingMirror = false
            } else {
                playerConnection.prepareAndSchedulePlay(
                    songs = listOf(song),
                    startIndex = 0,
                    startEpochMs = targetEpochMs,
                    positionMs = expectedPos,
                )
            }
            return
        }

        // Eğer oynatıcı hâlâ bu şarkıyı hazırlamaktaysa ve nowPlaying henüz güncellenmediyse:
        // Gelen MQTT paketleri şarkıyı baştan yükleyip kısırdöngüye sokmasın (Re-entrant spam guard).
        if (isPreparingMirror) {
            if (np?.videoId == pb.videoId) {
                isPreparingMirror = false
            } else {
                return
            }
        }

        // Aynı şarkı - Host Duraklatıldı (Paused)
        if (!pb.isPlaying) {
            if (playerConnection.isPlaying.value) {
                playerConnection.directPause(pb.positionMs)
            } else {
                val localPos = playerConnection.positionMs.value
                if (kotlin.math.abs(localPos - pb.positionMs) > 400) {
                    playerConnection.directSeekTo(pb.positionMs)
                }
            }
            return
        }

        // Aynı şarkı - Host Çalıyor (Playing)
        if (!playerConnection.isPlaying.value) {
            // Misafir henüz çalmaya başlamamış veya host unpause etmiş:
            if (targetEpochMs > 0) {
                playerConnection.scheduleResumeAt(targetEpochMs)
            } else {
                playerConnection.directSeekTo(expectedPos)
                playerConnection.directPlay()
            }
            return
        }

        // Her ikisi de çalıyor - Senkronizasyon ve Drift Yönetimi:
        if (targetEpochMs > 0) {
            val localPos = playerConnection.positionMs.value
            if (kotlin.math.abs(localPos - expectedPos) > 600) {
                playerConnection.seekAndSchedulePlay(expectedPos, targetEpochMs)
            }
        } else {
            val localPos = playerConnection.positionMs.value
            val drift = localPos - expectedPos
            // Guest Rewind Guard: Misafir host'tan biraz ilerideyse (<1500ms)
            // ağ paketi gecikmesi yüzünden geriye sarıp kekeleme yaratma.
            // Gerçek drift (misafir geride kalmışsa >1200ms veya aşırı ilerideyse >2000ms) düzelt:
            if (drift < -1200 || drift > 2000) {
                playerConnection.directSeekTo(expectedPos)
            }
        }
    }
}
